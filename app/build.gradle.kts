import java.net.URI
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt.android)
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
  localPropertiesFile.inputStream().use(localProperties::load)
}

/** Resolves a configuration value from Gradle properties, the environment, or local.properties. */
fun configuredValue(propertyName: String): String {
  return (project.findProperty(propertyName) as? String)?.takeUnless { it.isBlank() }
    ?: System.getenv(propertyName)?.takeUnless { it.isBlank() }
    ?: localProperties.getProperty(propertyName)?.takeUnless { it.isBlank() }
    .orEmpty()
}

fun buildConfigString(value: String): String = buildString {
  append('"')
  value.forEach { character ->
    when (character) {
      '\\' -> append("\\\\")
      '"' -> append("\\\"")
      '\n' -> append("\\n")
      '\r' -> append("\\r")
      else -> append(character)
    }
  }
  append('"')
}

val cloudApiBaseUrl = configuredValue("API_BASE_URL")
val assetStatementsOrigin = runCatching {
  val uri = URI(cloudApiBaseUrl.trim())
  if (uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
    buildString {
      append("https://")
      append(uri.host)
      if (uri.port != -1 && uri.port != 443) {
        append(':')
        append(uri.port)
      }
    }
  } else {
    "https://nyx.parag.tech"
  }
}.getOrDefault("https://nyx.parag.tech")
val assetStatementsJson =
  """[{"relation":["delegate_permission/common.handle_all_urls","delegate_permission/common.get_login_creds"],"target":{"namespace":"web","site":"$assetStatementsOrigin"}}]"""

// Release signing material is never committed: *.jks and local.properties are both gitignored.
// Values resolve from Gradle properties, the environment, then local.properties, matching the
// cloud settings above so there is one configuration convention in this build.
val releaseKeystorePath = configuredValue("KEYSTORE_PATH").ifBlank { "$rootDir/my-upload-key.jks" }
val releaseStorePassword = configuredValue("STORE_PASSWORD")
val releaseKeyAlias = configuredValue("KEY_ALIAS").ifBlank { "upload" }
val releaseKeyPassword = configuredValue("KEY_PASSWORD")
val releaseKeystoreFile = file(releaseKeystorePath)
val releaseSigningProblems = buildList {
  if (!releaseKeystoreFile.isFile) add("no keystore at ${releaseKeystoreFile.path}")
  if (releaseStorePassword.isEmpty()) add("STORE_PASSWORD is not set")
  if (releaseKeyPassword.isEmpty()) add("KEY_PASSWORD is not set")
}

// Versioning comes from git so every build is monotonically installable: the in-app updater only
// offers an update when the release's versionCode is strictly greater than the installed one, and
// PackageInstaller rejects anything lower. The rolling release workflow exports these same two
// values into version.json, so the manifest the phone reads and the APK it downloads can never
// disagree. NYX_VERSION_CODE / NYX_VERSION_NAME win when present (property, env, local.properties).
val gitCommitCount: Int = runCatching {
  providers.exec {
    commandLine("git", "rev-list", "--count", "HEAD")
    workingDir = rootDir
    isIgnoreExitValue = true
  }.standardOutput.asText.get().trim().toIntOrNull() ?: 0
}.getOrDefault(0)

val appVersionCode: Int =
  configuredValue("NYX_VERSION_CODE").toIntOrNull()?.takeIf { it > 0 }
    ?: gitCommitCount.takeIf { it > 0 }
    ?: 1
val appVersionName: String =
  configuredValue("NYX_VERSION_NAME").ifBlank { "1.0.$appVersionCode" }

android {
  namespace = "com.nyx"
  compileSdk { version = release(37) }

  defaultConfig {
    applicationId = "tech.parag.nyx"
    minSdk = 24
    targetSdk = 36
    versionCode = appVersionCode
    versionName = appVersionName

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("String", "API_BASE_URL", buildConfigString(cloudApiBaseUrl))
    resValue("string", "asset_statements", assetStatementsJson.replace("\"", "\\\""))
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      // Left empty when credentials are absent so configuration still succeeds; release tasks then
      // fail below with an actionable message instead of AGP's bare "Keystore file not set".
      if (releaseSigningProblems.isEmpty()) {
        storeFile = releaseKeystoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
    create("debugConfig") {
      // .gitignore excludes *.keystore, so a fresh clone has no rootDir/debug.keystore and used to
      // fail the build outright. Fall back to the standard per-machine debug keystore.
      val localDebugKeystore = file("${rootDir}/debug.keystore")
      val perMachineDebugKeystore = file("${System.getProperty("user.home")}/.android/debug.keystore")
      storeFile = if (localDebugKeystore.exists()) localDebugKeystore else perMachineDebugKeystore
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      // R8 shrinking + obfuscation + resource shrinking: without it the shipped APK carried every
      // class/method name, unused code and unused resources. Keep rules live in proguard-rules.pro.
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
    resValues = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Release packaging must not fail with an opaque Gradle message when the upload key is absent.
// Debug builds are unaffected because these tasks never run for them.
if (releaseSigningProblems.isNotEmpty()) {
  val signingHelp = buildString {
    append("Release signing is not configured: ")
    append(releaseSigningProblems.joinToString("; "))
    append(". Place my-upload-key.jks in the repository root and set STORE_PASSWORD and ")
    append("KEY_PASSWORD in local.properties, as Gradle properties, or as environment variables. ")
    append("Debug builds do not need them.")
  }
  tasks.matching { task ->
    task.name.startsWith("assembleRelease") ||
      task.name.startsWith("bundleRelease") ||
      task.name.startsWith("installRelease") ||
      task.name.startsWith("packageRelease") ||
      task.name.startsWith("validateSigningRelease")
  }.configureEach {
    doFirst { throw GradleException(signingHelp) }
  }
}

dependencies {
  implementation(project(":core:domain"))
  implementation(project(":core:database"))
  implementation(project(":core:network"))
  implementation(project(":core:sync"))
  implementation(project(":core:designsystem"))
  implementation(project(":core:platform"))
  implementation(project(":feature:tasks"))
  implementation(project(":feature:calendar"))
  implementation(project(":feature:focus"))
  implementation(project(":feature:habits"))
  implementation(project(":feature:matrix"))
  implementation(project(":feature:countdown"))
  implementation(project(":feature:widgets"))

  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // The 17 widget receivers are declared in this module's manifest, so lint needs Glance on the
  // app's own classpath to resolve their superclass chain.
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.zxing.core)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.coil.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)

  implementation(libs.hilt.android)
  implementation(libs.androidx.hilt.navigation.compose)
  implementation(libs.androidx.hilt.work)
  ksp(libs.hilt.compiler)
  ksp(libs.androidx.hilt.compiler)

  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.room.ktx)
  testImplementation(libs.androidx.room.runtime)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
