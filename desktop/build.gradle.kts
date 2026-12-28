import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins { kotlin("jvm"); kotlin("plugin.compose"); id("org.jetbrains.compose") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }; sourceSets["main"].kotlin.srcDir("../shared/src") }
dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.linux_x64)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.hypfvieh:dbus-java-core:5.1.1")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.1.1")
    // Dekoder obrazu z telefonu; odmiana LGPL, tylko dla Linuxa.
    implementation("org.bytedeco:ffmpeg:8.1.2-1.5.14") { isTransitive = false }
    implementation("org.bytedeco:javacpp:1.5.14")
    runtimeOnly("org.bytedeco:ffmpeg:8.1.2-1.5.14:linux-x86_64") { isTransitive = false }
    runtimeOnly("org.bytedeco:javacpp:1.5.14:linux-x86_64")
    // Wywołania systemowe dla wirtualnej kamery.
    implementation("net.java.dev.jna:jna:5.17.0")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
    testImplementation(kotlin("test"))
}
tasks.test { useJUnitPlatform(); systemProperty("user.language", "pl") }
compose.desktop.application {
    // Do pakietu trafia przenośna Java (Temurin), żeby działał na różnych wersjach Linuxa: -PjdkPakietu=/opt/temurin
    (findProperty("jdkPakietu") as String?)?.let { javaHome = it }
    mainClass = "pl.syncphone.desktop.MainKt"
    jvmArgs += listOf("-Xmx768m", "-XX:+UseSerialGC", "-Dawt.useSystemAAFontSettings=on")
    nativeDistributions {
        targetFormats(TargetFormat.AppImage)
        packageName = "syncphone"; packageVersion = "3.0.0"; description = "Sync folders between your phone and computer"; vendor = "SyncPhone"
        modules("java.naming", "jdk.crypto.ec", "jdk.localedata", "jdk.security.auth", "jdk.unsupported")
        linux { iconFile.set(project.file("icon.png")) }
        buildTypes.release.proguard.isEnabled.set(false)
    }
}
tasks.register("sciezkaKlas") { val cp = sourceSets["test"].runtimeClasspath; inputs.files(cp); doLast { println(cp.asPath) } }
