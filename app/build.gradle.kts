plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.happycoding.termux"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.happycoding.termux"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        jvmToolchain(21)
    }
    sourceSets.getByName("main").assets.srcDir("src/main/assets")

    buildFeatures {
      compose = true
      aidl = false
      buildConfig = true
      shaders = false
    }
}

dependencies {
  // Core Android dependencies
  implementation("androidx.core:core-ktx:1.18.0")
  implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")

  // Compose UI
  implementation("androidx.compose.ui:ui:1.3.0")
  implementation("androidx.compose.ui:ui-tooling-preview:1.3.0")
  implementation("androidx.compose.material3:material3:1.2.0")
  implementation("androidx.compose.material:material-icons-extended:1.2.0")

  // Compose tooling
  debugImplementation("androidx.compose.ui:ui-tooling:1.3.0")

  // Testing
  androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.3.0")
  androidTestImplementation("androidx.compose.ui:ui-test-manifest:1.3.0")

  // Networking
  implementation("com.squareup.okhttp3:okhttp:4.12.0")

  // Image loading
  implementation("io.coil-kt:coil-compose:2.7.0")
  implementation("io.coil-kt:coil-svg:2.7.0")

  // Terminal emulator
  implementation("com.github.termux.termux-app:terminal-emulator:v0.118.1")
  implementation("com.google.guava:listenablefuture:1.0")

  // Local tests
  testImplementation("junit:junit:4.13.2")

  // Instrumented tests
  androidTestImplementation("androidx.test.core:core:1.7.0")
  androidTestImplementation("androidx.test.ext:junit:1.3.0")
  androidTestImplementation("androidx.test.runner:runner:1.7.0")
  androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}