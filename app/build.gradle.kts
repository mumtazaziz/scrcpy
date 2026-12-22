plugins {
  alias(libs.plugins.android.application)
}

// Set by GitHub Actions. Without them, the release build is not signed.
val signingKeystore = providers.environmentVariable("SIGNING_KEYSTORE_FILE").orNull
val signingPassword = providers.environmentVariable("SIGNING_PASSWORD").orNull

android {
  namespace = "io.github.mumtazaziz.scrcpy"
  compileSdk {
    version = release(37) { minorApiLevel = 2 }
  }

  defaultConfig {
    applicationId = "io.github.mumtazaziz.scrcpy"
    minSdk = 21
    targetSdk = 37
    versionCode = providers.environmentVariable("VERSION_CODE").orNull?.toInt() ?: 1
    versionName = "1.0"
  }

  signingConfigs {
    if (signingKeystore != null) {
      create("release") {
        storeFile = file(signingKeystore)
        storePassword = signingPassword
        keyAlias = "scrcpy"
        keyPassword = signingPassword // PKCS12 uses the same password for both
      }
    }
  }

  buildTypes {
    release {
      signingConfig = signingConfigs.findByName("release")
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  packaging {
    resources {
      pickFirsts += "META-INF/LICENSE.md"
      excludes += setOf("META-INF/versions/**", "org/bouncycastle/**/*.properties", "org/bouncycastle/**/*.bin*")
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  // Pure-Java TLS 1.3, needed for wireless debugging: pairing requires the TLS keying material exporter, which the
  // Android platform does not expose as a public API.
  implementation(libs.bouncycastle.tls)

  testImplementation(libs.junit)
}
