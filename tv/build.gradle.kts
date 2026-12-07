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
    namespace = "com.familytv.tv"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.familytv.tv"
        minSdk = 26
        targetSdk = 37
        versionCode = 8
        versionName = "0.8"

        // The shared Drive folder the TV shows: drive.folderId in local.properties.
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

/**
 * Copies the TV service account key (secrets/tv-service-account.json, not in git) into the
 * APK's assets. Without that file the app still builds, and the TV shows a "setup missing" message.
 */
abstract class CopyServiceAccountKey : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val keyFile: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        keyFile.files.firstOrNull { it.isFile }?.copyTo(out.resolve("tv_service_account.json"))
    }
}

val copyServiceAccountKey = tasks.register<CopyServiceAccountKey>("copyServiceAccountKey") {
    keyFile.from(rootProject.file("secrets/tv-service-account.json"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            copyServiceAccountKey,
            CopyServiceAccountKey::outputDir,
        )
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.coroutines.play.services)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.tv.material)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.coil)
    implementation(libs.coil.network.okhttp)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
}
