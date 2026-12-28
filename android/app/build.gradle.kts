import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * The Rust engine (`flint-core`) is compiled to `libflint_core.so` by cargo-ndk and
 * dropped into `src/main/jniLibs/arm64-v8a/` *before* Gradle runs. CI does this in a
 * dedicated step; for local builds run the `rustCore` task below (or the command in
 * the README) once, then build normally. Gradle itself never invokes cargo, which keeps
 * the Android build free of NDK-environment coupling.
 */
val workspaceRoot = rootProject.projectDir.parentFile
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs")

tasks.register<Exec>("rustCore") {
    group = "flint"
    description = "Builds libflint_core.so (arm64-v8a) into src/main/jniLibs via cargo-ndk."
    workingDir = workspaceRoot
    outputs.upToDateWhen { false }
    doFirst {
        val abiDir = jniLibsDir.get().asFile.resolve("arm64-v8a")
        abiDir.mkdirs()
    }
    // Match minSdk so the .so links against the same API floor the app runs on.
    environment("CARGO_NDK_PLATFORM", "34")
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-o", jniLibsDir.get().asFile.absolutePath,
        "build", "--release",
        "--lib", "flint_core",
    )
}

android {
    namespace = "dev.flint.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.flint.browser"
        minSdk = 34          // Android 14 — the floor we care about
        targetSdk = 35       // Android 15
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // Single ABI: every Android 14+ device is arm64.
            abiFilters += setOf("arm64-v8a")
        }
    }

    // Release signing reads from gradle properties or environment variables so CI can
    // inject a keystore without touching the repo. Falls back to debug signing when no
    // keystore is configured (useful for quick sideload testing).
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun prop(key: String): String? =
        (keystoreProps.getProperty(key) ?: System.getenv(key))?.takeIf { it.isNotBlank() }

    signingConfigs {
        create("release") {
            val path = prop("FLINT_KEYSTORE")
            if (path != null) {
                storeFile = file(path)
                storePassword = prop("FLINT_STORE_PASSWORD")
                keyAlias = prop("FLINT_KEY_ALIAS")
                keyPassword = prop("FLINT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 stays off until the app has been smoke-tested on a real device; an
            // oversized-but-predictable APK is the right trade for a first build.
            // Flip these to true once a device install is confirmed, then re-test.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            val rs = signingConfigs.findByName("release")
            signingConfig = if (rs?.storeFile != null) rs else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.version")
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.documentfile:documentfile:1.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
}