plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.diffplug.spotless")
}

android {
    namespace = "com.mattar.app"
    compileSdk { version = release(36) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.mattar.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.9.0-beta"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    val customDebugKeystore = file("${rootDir}/debug.keystore")
    val releaseStoreFilePath = providers.environmentVariable("MATTAR_RELEASE_STORE_FILE").orNull?.takeIf { it.isNotBlank() }
    val releaseStorePassword = providers.environmentVariable("MATTAR_RELEASE_STORE_PASSWORD").orNull?.takeIf { it.isNotBlank() }
    val releaseKeyAlias = providers.environmentVariable("MATTAR_RELEASE_KEY_ALIAS").orNull?.takeIf { it.isNotBlank() }
    val releaseKeyPassword = providers.environmentVariable("MATTAR_RELEASE_KEY_PASSWORD").orNull?.takeIf { it.isNotBlank() }
    val configuredReleaseVars = listOf(
        releaseStoreFilePath,
        releaseStorePassword,
        releaseKeyAlias,
        releaseKeyPassword
    )
    val hasReleaseSigning = configuredReleaseVars.all { it != null }
    if (configuredReleaseVars.any { it != null } && !hasReleaseSigning) {
        error("Partial release signing configuration: set all 4 MATTAR_RELEASE_* environment variables or none.")
    }

    signingConfigs {
        if (customDebugKeystore.exists()) {
            create("debugConfig") {
                storeFile = customDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = if (customDebugKeystore.exists()) {
                signingConfigs.getByName("debugConfig")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkDependencies = true
        lintConfig = file("lint.xml")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += "tflite"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/INDEX.LIST"
        }
    }

    sourceSets.getByName("main").assets.directories.add(rootProject.file("assets").absolutePath)

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2048m"
                // Robolectric runs Android's SystemCleaner (used by UniFFI on API 33+) on the host JDK.
                it.jvmArgs("--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED")
                val requireNative = providers.environmentVariable("MATTAR_REQUIRE_NATIVE_E2E").orNull == "1"
                it.inputs.property("requireNativeE2e", requireNative)
                if (requireNative) {
                    // Recreate Robolectric sandboxes and JNA state between batches. We observed
                    // invalid by-value RustBuffers in the bridge tests after a full worker run.
                    it.forkEvery = 24
                    val cargoTargetDir = providers.environmentVariable("CARGO_TARGET_DIR").orNull
                        ?.takeIf { it.isNotBlank() }
                        ?.let { rootProject.file(it) }
                        ?: rootProject.file("rust/target")
                    val hostLibraryDir = cargoTargetDir.resolve("debug")
                    val hostLibrary = hostLibraryDir.resolve(System.mapLibraryName("mattar_ffi"))
                    it.inputs.file(hostLibrary).withPathSensitivity(PathSensitivity.NAME_ONLY)
                    // Gradle forks the test JVM. Configure both System.loadLibrary and UniFFI's JNA lookup.
                    it.systemProperty("java.library.path", hostLibraryDir.absolutePath)
                    it.systemProperty("jna.library.path", hostLibraryDir.absolutePath)
                }
                if (System.getProperty("robolectric.dependency.repo.url").isNullOrBlank()) {
                    it.systemProperty(
                        "robolectric.dependency.repo.url",
                        "https://maven-central.storage-download.googleapis.com/maven2/"
                    )
                }
            }
        }
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

spotless {
    kotlin {
        target("src/**/*.kt")
        targetExclude("src/main/java/uniffi/**/*.kt", "build/**/*.kt")
        ktlint("1.7.1").setEditorConfigPath(rootProject.file(".editorconfig"))
    }
}

dependencies {
    val jnaVersion = "5.17.0"
    val composeBom = "2026.06.01"
    implementation(platform("androidx.compose:compose-bom:$composeBom"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3:1.5.0-alpha18")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.legere:pdfiumandroid:1.0.35")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.78.1")
    implementation("net.java.dev.jna:jna:$jnaVersion@aar")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("net.java.dev.jna:jna:$jnaVersion@jar")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:$composeBom"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    androidTestImplementation(platform("androidx.compose:compose-bom:$composeBom"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
