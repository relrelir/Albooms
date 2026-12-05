plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.familytv.shared"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // The Drive client talks to the Drive REST API with OkHttp; both apps use it.
    api(libs.okhttp)
}
