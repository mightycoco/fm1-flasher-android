plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val keystorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val signingKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val signingKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val signingCredentials = listOf(
    keystorePath,
    keystorePassword,
    signingKeyAlias,
    signingKeyPassword
)
require(signingCredentials.all { it == null } || signingCredentials.all { it != null }) {
    "Set all Android signing environment variables to use the persistent signing key."
}

val workflowVersionCodeValue = providers.environmentVariable("ANDROID_VERSION_CODE").orNull
val workflowVersionCode = workflowVersionCodeValue?.toIntOrNull()
    ?: if (workflowVersionCodeValue == null) 1 else error("ANDROID_VERSION_CODE must be an integer.")
require(workflowVersionCode > 0) { "ANDROID_VERSION_CODE must be positive." }

android {
    namespace = "de.mightycoco.fm1flasher"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.mightycoco.fm1flasher"
        minSdk = 26
        targetSdk = 36
        versionCode = workflowVersionCode
        versionName = "0.1.0"
    }

    signingConfigs {
        if (signingCredentials.all { it != null }) {
            create("persistent") {
                storeFile = file(requireNotNull(keystorePath))
                storePassword = requireNotNull(keystorePassword)
                keyAlias = requireNotNull(signingKeyAlias)
                keyPassword = requireNotNull(signingKeyPassword)
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            signingConfig = signingConfigs.findByName("persistent")
                ?: signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("persistent")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
