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
            java.setSrcDirs(listOf(
                "src/main/java",
                fileTree("../pixel-suite/src") {
                    include(
                        "dev/pixelmotion/a11/motion/**/*.java",
                        "dev/pixelsuite/splash/**/*.java",
                        "dev/pixelsuite/FeatureConfig.java"
                    )
                }
            ))
            res.srcDirs("src/main/res")
            assets.srcDirs("src/main/assets")
        }
    }
}

dependencies {
    // Compile against Xposed signatures, but never package the stub classes in the APK.
    compileOnly(project(":xposed-stubs"))
}
