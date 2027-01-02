plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "computer.jakub.hackmera"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    System.getenv("HM_NDK_HOME")?.let { ndkPath = it }
    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }
    defaultConfig {
        applicationId = "computer.jakub.hackmera"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "0.1.0-alpha17"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")
    buildFeatures { compose = true; buildConfig = true }
    // The owner's measured startup experiment is not a shipping firmware.
    // A regular debug build must keep the same refusal as a release.
    buildTypes {
        debug {
            val requested=providers.gradleProperty("hackmeraOwnerRestore").orNull=="true"
            buildConfigField("boolean","OWNER_DIAGNOSTIC_RESTORE",requested.toString())
        }
        release { buildConfigField("boolean","OWNER_DIAGNOSTIC_RESTORE","false") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    val compose = platform("androidx.compose:compose-bom:2025.10.01")
    implementation(compose)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation(compose)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
