import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // Reads google-services.json (Firebase settings, not in git) from this folder.
    alias(libs.plugins.google.services)
}

// Machine-specific settings that stay out of git (local.properties).
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

android {
    namespace = "com.familytv.phone"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.familytv.phone"
        minSdk = 26
        targetSdk = 37
        versionCode = 14
        versionName = "0.10.1"

        // The family folder in Drive. The app reads it from Firestore (family/config);
        // drive.folderId in local.properties is the fallback until that has been read once.
        buildConfigField(
            "String",
            "DRIVE_FOLDER_ID",
            "\"${localProperties.getProperty("drive.folderId", "")}\"",
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.play.services.auth)
    implementation(libs.work.runtime)
    implementation(libs.exifinterface)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.code.scanner)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.coroutines.play.services)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
