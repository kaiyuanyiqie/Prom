plugins {
    // AGP 9.x has built-in Kotlin support; the kotlin-android plugin must
    // not be applied anymore.
    alias(libs.plugins.android.application)
}

// Some transitive versions are not fetchable from this VM's network;
// align whole library families to versions fully present in the shared
// Gradle cache (2.11.1 lifecycle / 1.6.0 collection are complete there).
configurations.configureEach {
    resolutionStrategy {
        eachDependency {
            when (requested.group) {
                "androidx.lifecycle" -> useVersion("2.11.1")
                "androidx.collection" -> useVersion("1.6.0")
                "androidx.activity" -> useVersion("1.13.0")
                "androidx.emoji2" -> useVersion("1.7.0")
                "androidx.profileinstaller" -> useVersion("1.4.1")
                "androidx.savedstate" -> useVersion("1.5.0")
                "androidx.navigationevent" -> useVersion("1.1.1")
                "androidx.compose.runtime" -> useVersion("1.13.0")
                "androidx.concurrent" -> useVersion("1.2.0")
            }
        }
    }
}

android {
    namespace = "org.freeway.share"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "org.freeway.share"
        minSdk = 24
        targetSdk = 34
        versionCode = 13
        versionName = "0.2.2"

        // Phase-1 test build ships arm64 only to keep the package lean.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Pinned signing key, stored inside the project on purpose: the
    // machine-default debug.keystore lived outside the workspace and
    // was lost when the VM was replaced (2026-12-11), which silently
    // changed the signing identity and broke in-place upgrades. This
    // keystore travels with the source, so the debug signature is
    // stable from v0.1.7 on.
    signingConfigs {
        create("pinned") {
            // Placeholder signing config for the open-source tree.
            // The maintainer's keystore is NOT included in this repository.
            // To build installable APKs, generate your own keystore, place it
            // at keystore/hotshare-debug.keystore (project root), and set the
            // passwords/alias below to match — or simply delete this signing
            // config and the `signingConfig` line in the debug build type and
            // let Gradle use your default debug key.
            // 生成你自己的 keystore 放到工程根目录 keystore/ 下并改下面的口令，
            // 或删掉本配置与 debug 的 signingConfig 行、用默认调试签名即可。
            storeFile = rootProject.file("keystore/hotshare-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("pinned")
        }
    }

    // Classic extracted native-library packaging: the 79MB Go core is
    // extracted at install time instead of being mmap-loaded straight
    // out of the APK, which is the path every OEM ROM handles best.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.gson)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(files("libs/libbox.aar"))
}
