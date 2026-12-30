package com.nyx.core.network.app

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Streams a release APK to disk.
 *
 * Kept behind an interface so `:app` never has to depend on the HTTP engine, and so the
 * multi-megabyte transfer can use the dedicated long-timeout client rather than the app-wide
 * 30-second one.
 */
interface AppReleaseDownloader {
  /**
   * Downloads [url] into [target], reporting 0..100 progress (null when the size is unknown).
   * Throws on any failure.
   */
  suspend fun download(
    url: String,
    target: File,
    totalBytes: Long?,
    onProgress: (Int?) -> Unit
  )
}

@Singleton
class KtorAppReleaseDownloader @Inject constructor(
  @Named("download") private val client: HttpClient
) : AppReleaseDownloader {

  override suspend fun download(
    url: String,
    target: File,
    totalBytes: Long?,
    onProgress: (Int?) -> Unit
  ) {
    withContext(Dispatchers.IO) {
      target.parentFile?.mkdirs()
      if (target.exists()) target.delete()
      client.prepareGet(url).execute { response ->
        if (!response.status.isSuccess()) {
          error("Download failed (HTTP ${response.status.value}).")
        }
        val total = totalBytes?.takeIf { it > 0 } ?: response.contentLength() ?: -1L
        stream(response.bodyAsChannel(), target, total, onProgress)
      }
    }
  }

  private suspend fun stream(
    channel: ByteReadChannel,
    target: File,
    totalBytes: Long,
    onProgress: (Int?) -> Unit
  ) {
    onProgress(if (totalBytes > 0) 0 else null)
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    target.outputStream().use { out ->
      while (true) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read == -1) break
        if (read > 0) {
          out.write(buffer, 0, read)
          written += read
          if (totalBytes > 0) {
            onProgress(((written * 100) / totalBytes).toInt().coerceIn(0, 100))
          }
        }
      }
    }
  }
}
