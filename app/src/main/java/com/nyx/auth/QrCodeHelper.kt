package com.nyx.auth

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class ParsedPairingQr(
  val pairingId: String?,
  val qrToken: String?,
  val shortCode: String?
)

object QrCodeHelper {

  private val decodeHints: Map<DecodeHintType, Any> = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true
  )

  fun encodeQrBitmap(payload: String, sizePx: Int = 512): Bitmap? {
    if (payload.isBlank() || sizePx <= 0) return null
    return runCatching {
      val matrix = QRCodeWriter().encode(
        payload,
        BarcodeFormat.QR_CODE,
        sizePx,
        sizePx,
        mapOf(EncodeHintType.MARGIN to 1)
      )
      val width = matrix.width
      val height = matrix.height
      val pixels = IntArray(width * height)
      for (y in 0 until height) {
        val rowOffset = y * width
        for (x in 0 until width) {
          pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
        }
      }
      Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, width, 0, 0, width, height)
      }
    }.getOrNull()
  }

  fun decodeQrFromBitmap(bitmap: Bitmap): String? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val source = RGBLuminanceSource(width, height, pixels)
    return decodeSource(source)
  }

  fun decodeQrFromLuminance(
    luminanceData: ByteArray,
    width: Int,
    height: Int,
    rotationDegrees: Int = 0
  ): String? {
    if (width <= 0 || height <= 0 || luminanceData.size < width * height) return null
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    val (rotatedData, rotatedWidth, rotatedHeight) = when (normalizedRotation) {
      90 -> Triple(rotateY90(luminanceData, width, height), height, width)
      180 -> Triple(rotateY180(luminanceData, width, height), width, height)
      270 -> Triple(rotateY270(luminanceData, width, height), height, width)
      else -> Triple(luminanceData, width, height)
    }
    val source = PlanarYUVLuminanceSource(
      rotatedData,
      rotatedWidth,
      rotatedHeight,
      0,
      0,
      rotatedWidth,
      rotatedHeight,
      false
    )
    return decodeSource(source)
  }

  private fun decodeSource(source: com.google.zxing.LuminanceSource): String? {
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    return try {
      QRCodeReader().decode(bitmap, decodeHints).text?.takeIf { it.isNotBlank() }
    } catch (_: ReaderException) {
      null
    }
  }

  fun parsePairingQrPayload(raw: String): ParsedPairingQr? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("nyx://", ignoreCase = true)) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (!uri.scheme.equals("nyx", ignoreCase = true) ||
      !uri.host.equals("pair", ignoreCase = true)
    ) {
      return null
    }
    val params = parseQueryParams(uri.rawQuery.orEmpty())
    val pairingId = params["id"]?.trim()?.takeIf { it.isNotEmpty() }
    val qrToken = params["token"]?.trim()?.takeIf { it.isNotEmpty() }
    val shortCode = params["code"]?.let(::normalizeShortCode)?.takeIf { it.length >= 4 }
    if ((pairingId == null || qrToken == null) && shortCode == null) return null
    return ParsedPairingQr(
      pairingId = pairingId,
      qrToken = qrToken,
      shortCode = shortCode
    )
  }

  fun normalizeShortCode(raw: String): String =
    raw.uppercase().filter { it.isLetterOrDigit() }

  fun formatShortCode(raw: String): String {
    val cleaned = normalizeShortCode(raw)
    return if (cleaned.length == 8) {
      "${cleaned.substring(0, 4)}-${cleaned.substring(4)}"
    } else {
      cleaned
    }
  }

  private fun parseQueryParams(rawQuery: String): Map<String, String> {
    if (rawQuery.isBlank()) return emptyMap()
    return rawQuery.split("&")
      .mapNotNull { part ->
        val idx = part.indexOf('=')
        if (idx <= 0) return@mapNotNull null
        val key = runCatching {
          URLDecoder.decode(part.substring(0, idx), Charsets.UTF_8.name())
        }.getOrNull() ?: return@mapNotNull null
        val value = runCatching {
          URLDecoder.decode(part.substring(idx + 1), Charsets.UTF_8.name())
        }.getOrNull() ?: return@mapNotNull null
        key to value
      }
      .toMap()
  }

  private fun rotateY90(data: ByteArray, width: Int, height: Int): ByteArray {
    val output = ByteArray(width * height)
    var dst = 0
    for (x in 0 until width) {
      for (y in height - 1 downTo 0) {
        output[dst++] = data[y * width + x]
      }
    }
    return output
  }

  private fun rotateY180(data: ByteArray, width: Int, height: Int): ByteArray {
    val total = width * height
    val output = ByteArray(total)
    for (i in 0 until total) {
      output[i] = data[total - 1 - i]
    }
    return output
  }

  private fun rotateY270(data: ByteArray, width: Int, height: Int): ByteArray {
    val output = ByteArray(width * height)
    var dst = 0
    for (x in width - 1 downTo 0) {
      for (y in 0 until height) {
        output[dst++] = data[y * width + x]
      }
    }
    return output
  }
}

@Composable
fun QrCodeScannerView(
  onQrDetected: (String) -> Unit,
  modifier: Modifier = Modifier,
  scanEnabled: Boolean = true,
  onCameraError: (String) -> Unit = {}
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val latestOnQrDetected by rememberUpdatedState(onQrDetected)
  val latestOnCameraError by rememberUpdatedState(onCameraError)
  val latestScanEnabled by rememberUpdatedState(scanEnabled)
  val previewView = remember(context) { PreviewView(context) }
  val mainHandler = remember { Handler(Looper.getMainLooper()) }
  val detectedGate = remember { AtomicBoolean(false) }

  // Re-arming the gate is a side effect, not composition work: mutating it inline wrote shared
  // state during composition, so a recomposition could reset the gate in the middle of a frame
  // that had just reported a scan.
  LaunchedEffect(scanEnabled) {
    if (!scanEnabled) detectedGate.set(false)
  }

  DisposableEffect(lifecycleOwner, previewView) {
    val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
    // The analyzer is bound to this executor, so the two must share a lifetime. Held in a
    // `remember`, the executor outlived a re-run of this effect while `onDispose` shut it down:
    // the next analyzer then submitted into an already-terminated executor.
    val analysisExecutor = Executors.newSingleThreadExecutor()
    var boundProvider: ProcessCameraProvider? = null
    var disposed = false
    val listener = Runnable {
      // The provider callback is posted asynchronously, so it can still arrive after disposal.
      if (disposed) return@Runnable
      runCatching {
        val provider = cameraProviderFuture.get()
        boundProvider = provider
        val preview = Preview.Builder().build().apply {
          surfaceProvider = previewView.surfaceProvider
        }
        val imageAnalysis = ImageAnalysis.Builder()
          .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
          .build()
          .apply {
            setAnalyzer(analysisExecutor) { imageProxy ->
              try {
                if (!latestScanEnabled || detectedGate.get()) return@setAnalyzer
                val decoded = decodeImageProxyQr(imageProxy)
                if (decoded != null && detectedGate.compareAndSet(false, true)) {
                  mainHandler.post { latestOnQrDetected(decoded) }
                }
              } finally {
                imageProxy.close()
              }
            }
          }

        provider.unbindAll()
        provider.bindToLifecycle(
          lifecycleOwner,
          CameraSelector.DEFAULT_BACK_CAMERA,
          preview,
          imageAnalysis
        )
      }.onFailure { error ->
        latestOnCameraError(
          error.message?.takeIf { it.isNotBlank() }
            ?: "Camera preview unavailable. Enter the short code manually."
        )
      }
    }

    cameraProviderFuture.addListener(listener, ContextCompat.getMainExecutor(context))

    onDispose {
      disposed = true
      runCatching { boundProvider?.unbindAll() }
      analysisExecutor.shutdown()
    }
  }

  // The preview is an AndroidView: a live camera image with no text and no semantics of its own,
  // so TalkBack skipped straight past it. Say what it is and whether it is currently scanning.
  val scannerDescription = if (scanEnabled) {
    "Live camera preview, scanning for a pairing QR code"
  } else {
    "Live camera preview, scanning paused"
  }
  AndroidView(
    factory = { previewView },
    modifier = modifier.semantics { contentDescription = scannerDescription }
  )
}

private fun decodeImageProxyQr(imageProxy: ImageProxy): String? {
  val yPlane = imageProxy.planes.firstOrNull() ?: return null
  val width = imageProxy.width
  val height = imageProxy.height
  if (width <= 0 || height <= 0) return null
  val luminance = extractYPlane(
    buffer = yPlane.buffer,
    width = width,
    height = height,
    rowStride = yPlane.rowStride,
    pixelStride = yPlane.pixelStride
  )
  return QrCodeHelper.decodeQrFromLuminance(
    luminanceData = luminance,
    width = width,
    height = height,
    rotationDegrees = imageProxy.imageInfo.rotationDegrees
  )
}

private fun extractYPlane(
  buffer: ByteBuffer,
  width: Int,
  height: Int,
  rowStride: Int,
  pixelStride: Int
): ByteArray {
  val duplicate = buffer.duplicate()
  duplicate.rewind()
  val output = ByteArray(width * height)
  if (pixelStride == 1 && rowStride == width && duplicate.remaining() >= output.size) {
    duplicate.get(output)
    return output
  }
  val rowBytes = ByteArray(rowStride)
  for (row in 0 until height) {
    val rowStart = row * rowStride
    if (rowStart >= duplicate.limit()) break
    duplicate.position(rowStart)
    val toRead = minOf(rowStride, duplicate.remaining())
    duplicate.get(rowBytes, 0, toRead)
    val outOffset = row * width
    if (pixelStride == 1) {
      val copyLen = minOf(width, toRead)
      System.arraycopy(rowBytes, 0, output, outOffset, copyLen)
    } else {
      for (col in 0 until width) {
        val srcIdx = col * pixelStride
        if (srcIdx < toRead) {
          output[outOffset + col] = rowBytes[srcIdx]
        }
      }
    }
  }
  return output
}
