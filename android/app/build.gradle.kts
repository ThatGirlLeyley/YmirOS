plugins {
    id("com.android.application")
}

android {
    namespace = "org.ymiros.thor"
    compileSdk = 34

    defaultConfig {
        applicationId = "org.ymiros.thor"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
