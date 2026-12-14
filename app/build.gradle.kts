import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing: put your own key in keystore.properties (not in git):
//   storeFile=/path/to/gravity.jks
//   storePassword=...
//   keyAlias=gravity
//   keyPassword=...
// Without it the release APK is signed with the debug key, so it still installs.
val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "pl.gravity.launcher"
    compileSdk = 37

    defaultConfig {
        applicationId = "pl.gravity.launcher"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
}
