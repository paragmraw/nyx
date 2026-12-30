package com.nyx.core.network.app

/**
 * Update metadata and remote config.
 *
 * Both endpoints are public, so this deliberately does not go through the bearer-token
 * coordinator: the app has to be able to ask "is there a newer build?" before anyone signs in.
 */
interface AppReleaseApi {
  /** The published rollout manifest, or a `versionCode`-0 placeholder when none is published. */
  suspend fun latestRelease(): AppReleaseInfo

  /** Remote app configuration (flags and values) committed in the backend. */
  suspend fun appConfig(): RemoteAppConfig
}
