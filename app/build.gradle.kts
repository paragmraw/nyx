import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt.android)
}

val cloudLocalProperties = Properties()
val cloudLocalPropertiesFile = rootProject.file("local.properties")
if (cloudLocalPropertiesFile.exists()) {
  cloudLocalPropertiesFile.inputStream().use(cloudLocalProperties::load)
}

fun cloudValue(propertyName: String): String {
  return (project.findProperty(propertyName) as? String)?.takeUnless { it.isBlank() }
    ?: System.getenv(propertyName)?.takeUnless { it.isBlank() }
    ?: cloudLocalProperties.getProperty(propertyName)?.takeUnless { it.isBlank() }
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

val cloudApiBaseUrl = cloudValue("API_BASE_URL").ifBlank {
  "https://daycraft-production-9067a4c5.up.railway.app"
}
val cloudGoogleWebClientId = cloudValue("GOOGLE_WEB_CLIENT_ID")

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.meridian.vktrnx"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("String", "API_BASE_URL", buildConfigString(cloudApiBaseUrl))
    buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", buildConfigString(cloudGoogleWebClientId))
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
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
      isMinifyEnabled = false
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
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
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
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.biometric)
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
