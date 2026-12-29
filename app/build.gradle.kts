import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

fun parseDotEnvValue(content: String?, key: String): String? {
  if (content.isNullOrBlank()) return null
  return content.lineSequence()
    .map { it.trim() }
    .firstOrNull { !it.startsWith("#") && it.startsWith("$key=") }
    ?.substringAfter("=")
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
}

fun isPlaceholderMapsKey(value: String?): Boolean {
  val clean = value?.trim().orEmpty()
  if (clean.isEmpty()) return true
  val upper = clean.uppercase()
  val placeholderPrefixes = listOf("YOUR_", "MY_", "REPLACE_", "CHANGE_ME", "PLACEHOLDER")
  return upper in setOf("NULL", "UNDEFINED", "NONE") || placeholderPrefixes.any { upper.startsWith(it) }
}

val dotEnvContent = providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull
val dotEnvExampleContent = providers.fileContents(rootProject.layout.projectDirectory.file(".env.example")).asText.orNull
val envMapsApiKey = providers.environmentVariable("MAPS_API_KEY").orNull?.trim()
val propMapsApiKey = providers.gradleProperty("MAPS_API_KEY").orNull?.trim()
val fileMapsApiKey = parseDotEnvValue(dotEnvContent, "MAPS_API_KEY")
val exampleMapsApiKey = parseDotEnvValue(dotEnvExampleContent, "MAPS_API_KEY")

val realMapsApiKey = listOf(envMapsApiKey, propMapsApiKey, fileMapsApiKey)
  .firstOrNull { !isPlaceholderMapsKey(it) }

val requireMapsApiKey = providers.environmentVariable("REQUIRE_MAPS_API_KEY").orNull?.equals("true", ignoreCase = true) == true
if (requireMapsApiKey && realMapsApiKey.isNullOrBlank()) {
  throw GradleException(
    "ERROR: MAPS_API_KEY is missing, empty, or still a placeholder. " +
      "Set MAPS_API_KEY via environment variable or .env before building."
  )
}

val resolvedMapsApiKey = realMapsApiKey ?: exampleMapsApiKey ?: ""
val escapedMapsApiKey = resolvedMapsApiKey.replace("\\", "\\\\").replace("\"", "\\\"")

android {
  namespace = "com.example"
  compileSdk { version = release(37) { minorApiLevel = 0 } }

  defaultConfig {
    applicationId = "com.aistudio.project.life"
    minSdk = 24
    targetSdk = 37
    versionCode = 1
    versionName = "1.0"

    manifestPlaceholders["MAPS_API_KEY"] = resolvedMapsApiKey
    buildConfigField("String", "MAPS_API_KEY", "\"$escapedMapsApiKey\"")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
      storeFile = file("${rootDir}/debug.keystore")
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

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
// MAPS_API_KEY is explicitly resolved above so env vars and .env always take precedence safely.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  ignoreList.add("MAPS_API_KEY")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  // implementation(libs.androidx.room.ktx)
  // implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.auth)
  implementation(libs.firebase.messaging)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  implementation(libs.play.services.location)
  implementation(libs.play.services.maps)
  implementation(libs.places)
  implementation(libs.maps.compose)
  implementation(libs.maps.compose.utils)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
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
  // "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
