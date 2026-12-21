plugins {
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation("com.google.zxing:core:3.5.4")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.json:json:20250517")
}

val apkPath = providers.gradleProperty("viewApk")
val download = providers.gradleProperty("viewUrl")
val sdkHome = providers.environmentVariable("ANDROID_HOME").orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
val debugApk = project(":app").layout.buildDirectory.file("outputs/apk/managed/debug/app-managed-debug.apk")
val output = layout.buildDirectory.dir("qr")
val workspace = rootProject.layout.projectDirectory

fun registerQr(name: String, lab: Boolean) = tasks.register<JavaExec>(name) {
    group = "provisioning"
    description = if (lab) "Create a loopback-only emulator QR" else "Verify the hosted release APK and generate a provisioning QR"
    if (lab) dependsOn(":app:assembleManagedDebug")
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.smartqasa.view.provisioning.EnrollmentKt")
    systemProperty("java.awt.headless", "true")
    doFirst {
        val sdk = sdkHome.orNull ?: error("Set ANDROID_HOME to your Android SDK.")
        if (!lab && (!download.isPresent || !apkPath.isPresent)) {
            error("Supply -PviewApk=path/to/signed.apk and -PviewUrl=https://your.host/path/view.apk")
        }
        val apk = if (lab) debugApk.get().asFile else workspace.file(apkPath.get()).asFile
        args(sdk, apk.absolutePath, if (lab) "" else download.get(), output.get().asFile.absolutePath,
            if (lab) "lab" else "release")
    }
}

registerQr("qr", false)
registerQr("labQr", true)
