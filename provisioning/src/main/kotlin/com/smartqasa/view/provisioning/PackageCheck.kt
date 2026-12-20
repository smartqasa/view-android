package com.smartqasa.view.provisioning

import java.io.File

/** Use the same Android SDK tools as the build. Never execute the input APK. */
internal fun verifyPackage(sdk: File, apk: File, lab: Boolean) {
    val tools = sdk.resolve("build-tools/36.0.0")
    val suffix = if (File.separatorChar == '\\') ".exe" else ""
    val java = File(System.getProperty("java.home"), "bin/java$suffix")
    val aapt = tools.resolve("aapt2$suffix")
    val signer = tools.resolve("lib/apksigner.jar")
    require(aapt.isFile && signer.isFile) { "Install Android SDK Build-Tools 36.0.0." }
    fun inspect(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val result = process.inputStream.bufferedReader().use { it.readText() }
        require(process.waitFor() == 0) { "Verify the APK signing and format with Android Build-Tools." }
        return result
    }
    val signatures = inspect(java.path, "-jar", signer.path, "verify", "--print-certs", apk.absolutePath)
    val packageInfo = inspect(aapt.path, "dump", "badging", apk.absolutePath)
    val manifest = inspect(aapt.path, "dump", "xmltree", "--file", "AndroidManifest.xml", apk.absolutePath)
    requireView(signatures, packageInfo, manifest, lab)
}

internal fun requireView(signatures: String, packageInfo: String, manifest: String, lab: Boolean) {
    val info = packageInfo.lineSequence().firstOrNull { it.startsWith("package: ") }.orEmpty()
    require("name='com.smartqasa.view'" in info && "split=" !in info &&
        listOf("com.smartqasa.view.mobile.ViewAdmin", "android.app.device_admin",
            "android.permission.BIND_DEVICE_ADMIN", "android.app.action.GET_PROVISIONING_MODE",
            "android.app.action.ADMIN_POLICY_COMPLIANCE").all { it in manifest }) {
        "Use the standalone SmartQasa View APK with Device Owner support."
    }
    require("certificate SHA-256 digest:" in signatures) { "No verified signing certificate found." }
    if (!lab) {
        require("Android Debug" !in signatures && "application-debuggable" !in packageInfo &&
            !Regex(":(debuggable|testOnly)\\([^)]*\\)=true").containsMatchIn(manifest)) {
            "A signed non-debug release is required. Use the labQr task for emulator testing."
        }
    }
}
