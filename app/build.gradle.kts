plugins {
    id("com.android.application")
}

android {
    namespace = "dev.pixelmotion"
    // Match the API 35 compile stubs used by the original ECJ build.
    // The module still targets Android 17 / API 37 at runtime.
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.pixelmotion.a10.recents"
        minSdk = 37
        targetSdk = 37
        versionCode = 58
        versionName = "2.3.16-dev"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    sourceSets {
        getByName("main") {
            java {
                srcDirs("src/main/java", "../pixel-suite/src", "../pixel-suite/compile-only")
                // Keep the desktop-motion and splash pipeline; remove the old suite entry,
                // settings UI, overview/recents implementation, and all AOD code.
                exclude(
                    "dev/pixelsuite/PixelSuiteModule.java",
                    "dev/pixelsuite/SettingsActivity.java",
                    "dev/pixelsuite/ModulePreferences.java",
                    "dev/pixelsuite/UpgradePreferences.java",
                    "dev/pixelmotion/a10/recents/**",
                    "dev/pixelambient/aod/**"
                )
            }
            res.srcDirs("src/main/res")
            assets.srcDirs("src/main/assets")
        }
    }
}
