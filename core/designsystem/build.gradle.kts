plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "com.nyx.core.designsystem"
  compileSdk { version = release(37) }

  defaultConfig {
    minSdk = 24
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
  }
}

dependencies {
  implementation(project(":core:domain"))

  implementation(platform(libs.androidx.compose.bom))
  api(libs.androidx.compose.material3)
  // AnimatedVisibility / AnimatedContent live in :animation, not :animation-core.
  // Published as api so every feature module can use them without declaring the dependency.
  api(libs.androidx.compose.animation)
  api(libs.androidx.compose.material.icons.core)
  api(libs.androidx.compose.material.icons.extended)
  api(libs.androidx.compose.ui)
  api(libs.androidx.compose.ui.graphics)
  api(libs.androidx.compose.ui.tooling.preview)
  // RoundedPolygon / CornerRounding / Morph for the smoothed hero-surface shapes.
  implementation(libs.androidx.graphics.shapes)
  implementation(libs.androidx.core.ktx)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
