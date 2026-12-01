plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.ingenierosweb.jumper"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.ingenierosweb.jumper"
        minSdk = 31
        targetSdk = 36
        versionCode = 48
        versionName = "0.37.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    testBuildType = "release"
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    signingConfigs {
        create("persistent") {
            storeFile = System.getenv("ANDROID_UPLOAD_KEYSTORE")?.let { file(it) }
            storePassword = System.getenv("JUMPER_STORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_UPLOAD_ALIAS") ?: "jumper"
            keyPassword = System.getenv("JUMPER_STORE_PASSWORD")
            storeType = "PKCS12"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("persistent") }
    }
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":domain"))
    implementation(project(":application"))
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
