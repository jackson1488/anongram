import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The optional Firebase client config is injected by CI or found in the project root.
val firebaseConfig = providers.environmentVariable("FCM_ANDROID_CONFIG").orNull?.takeIf { it.isNotBlank() }
    ?: rootProject.file("../../google-services.json").takeIf { it.isFile }?.readText()
val firebaseResources = firebaseConfig?.let { raw ->
    val config = JsonSlurper().parseText(raw) as Map<*, *>
    val project = config["project_info"] as Map<*, *>
    val client = (config["client"] as List<*>).filterIsInstance<Map<*, *>>().single { entry ->
        val info = entry["client_info"] as Map<*, *>
        (info["android_client_info"] as Map<*, *>)["package_name"] == "com.anongram.app"
    }
    val info = client["client_info"] as Map<*, *>
    val api = (client["api_key"] as List<*>).first() as Map<*, *>
    mapOf(
        "google_app_id" to info["mobilesdk_app_id"],
        "gcm_defaultSenderId" to project["project_number"],
        "project_id" to project["project_id"],
        "google_api_key" to api["current_key"]
    ).mapValues { (_, value) -> requireNotNull(value).toString() }
}

android {
    namespace = "com.anongram.app"
    androidResources { ignoreAssetsPattern = "index.html" }
    compileSdk = 35

    defaultConfig {
        applicationId = "com.anongram.app"
        firebaseResources?.forEach { (name, value) -> resValue("string", name, value) }
        minSdk = 28
        targetSdk = 35
        // Растёт с каждой сборкой CI: нужно для установки поверх старой версии.
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(60) ?: 1
        versionCode = runNumber
        versionName = "1.0.$runNumber"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val mapboxToken = (System.getenv("MAPBOX_ACCESS_TOKEN") ?: "").replace("\"", "\\\"")
        buildConfigField("String", "MAPBOX_ACCESS_TOKEN", "\"$mapboxToken\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Ключ и пароли приходят только из секретов CI (env). В репозитории их нет.
    val ksPath: String? = System.getenv("KEYSTORE_PATH")
    val hasSigning = ksPath != null && System.getenv("KEYSTORE_PASSWORD") != null

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        if (hasSigning) {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "jackson-storm"
                keyPassword = System.getenv("KEY_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions {
        jvmTarget = "21"
    }
    buildFeatures {
        resValues = true
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
            pickFirsts += listOf("**/libsqlcipher.so")
            excludes += listOf(
                "**/libanongram_llama.so",
                "**/libanongram_whisper.so",
                "**/libvosk.so",
                "**/libtranslate-kit.so"
            )
        }
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "META-INF/*.kotlin_module",
                "META-INF/LGPL2.1",
                "META-INF/AL2.0",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

dependencies {
    implementation("com.google.firebase:firebase-messaging:25.0.1")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.fragment:fragment:1.8.5")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media:media:1.7.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation(files("libs/translate-kit-release.aar"))
    implementation(project(":llama-jni"))
    implementation("dev.chrisbanes.haze:haze:1.3.1")
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
