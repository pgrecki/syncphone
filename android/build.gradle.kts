import java.util.Properties

plugins { id("com.android.application"); kotlin("android"); kotlin("plugin.compose") }

val signing = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }

android {
    namespace = "pl.syncphone.android"
    compileSdk = 36
    defaultConfig { applicationId = "pl.syncphone.app"; minSdk = 30; targetSdk = 36; versionCode = 14; versionName = "3.0.0" }
    sourceSets["main"].kotlin.srcDir("../shared/src")
    buildFeatures { compose = true; buildConfig = true }
    // Play Protect nie pozwala zainstalować spoza sklepu aplikacji, która ma dostęp do powiadomień albo ułatwień dostępu.
    // Wydanie „zwykla” ich nie zawiera, a „pelna” instaluje się z komputera przez adb. Identyfikator i podpis są te same.
    flavorDimensions += "wydanie"
    productFlavors {
        create("zwykla") { dimension = "wydanie"; buildConfigField("boolean", "FULL", "false") }
        create("pelna") { dimension = "wydanie"; buildConfigField("boolean", "FULL", "true") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    if (signing.isNotEmpty()) signingConfigs.create("release") {
        storeFile = file(signing.getProperty("storeFile")); storePassword = signing.getProperty("storePassword"); keyAlias = signing.getProperty("keyAlias"); keyPassword = signing.getProperty("storePassword")
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.findByName("release") } }
    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**") }
    lint { abortOnError = true; checkReleaseBuilds = false }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    // Filmy w programie; zna więcej formatów niż wbudowany MediaPlayer i sam pilnuje dźwięku innych aplikacji.
    implementation("androidx.media3:media3-exoplayer:1.10.2")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
}
