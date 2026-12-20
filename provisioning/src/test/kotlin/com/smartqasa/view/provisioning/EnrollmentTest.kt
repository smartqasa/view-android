package com.smartqasa.view.provisioning

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnrollmentTest {
    private val url = "https://downloads.example.org/view/1.0/view.apk"
    private val hash = checksum("abc".byteInputStream())

    @Test fun androidPackageChecksumIsUnpaddedBase64UrlOfTheCompleteApk() {
        assertEquals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0", hash)
        assertFailsWith<IllegalArgumentException> { checksum("".byteInputStream()) }
        requireMatch(hash, hash)
        assertFailsWith<IllegalArgumentException> { requireMatch(hash, checksum("abd".byteInputStream())) }
    }

    @Test fun bothPngCodesDecodeWithNoImplicitPoliciesOrSecrets() {
        for (lab in listOf(false, true)) {
            val address = if (lab) LAB_URL else url
            val encoded = png(payload(address, hash, lab))
            val qr = JSONObject(decode(encoded))
            val key = "android.app.extra.PROVISIONING_DEVICE_ADMIN_"
            assertEquals(4, qr.length())
            assertEquals(COMPONENT, qr.getString(key + "COMPONENT_NAME"))
            assertEquals(address, qr.getString(key + "PACKAGE_DOWNLOAD_LOCATION"))
            assertEquals(hash, qr.getString(key + "PACKAGE_CHECKSUM"))
            assertTrue(qr.getBoolean("android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED"))
            val card = installerCard(lab, "example.org", hash, encoded)
            assertTrue("data:image/png;base64," in card)
            assertEquals(lab, "Emulator test only" in card)
            assertFalse("<script" in card)
        }
    }

    @Test fun onlyLabMayUseTheFixedLoopbackUrl() {
        assertFailsWith<IllegalArgumentException> { payload(url, hash, true) }
        assertFailsWith<IllegalArgumentException> { payload(url, "bad", false) }
        for (bad in listOf(LAB_URL, "http://example.org/app.apk", "https://user@example.org/app.apk",
                "file:///data/test.apk", "https://example.org/", "$url?key=secret", "$url#fragment",
                "https://example.org/a/../view.apk", "https://example.org/\"malformed", "https:///bad")) {
            assertFailsWith<IllegalArgumentException> { payload(bad, hash, false) }
        }
    }

    @Test fun releaseRequiresSignedStandaloneViewWithBothAdminActions() {
        val signatures = "Signer #1 certificate SHA-256 digest: fixture"
        val info = "package: name='com.smartqasa.view' versionCode='1'"
        val manifest = """com.smartqasa.view.mobile.ViewAdmin android.app.device_admin
            android.permission.BIND_DEVICE_ADMIN android.app.action.GET_PROVISIONING_MODE
            android.app.action.ADMIN_POLICY_COMPLIANCE"""
        requireView(signatures, info, manifest, false)
        requireView(signatures + " Android Debug", info + "\napplication-debuggable", manifest, true)
        assertFailsWith<IllegalArgumentException> { requireView("", info, manifest, false) }
        assertFailsWith<IllegalArgumentException> { requireView(signatures + " Android Debug", info, manifest, false) }
        for (bad in listOf("package: name='com.other.app'", "$info split='abi'", "$info\napplication-debuggable"))
            assertFailsWith<IllegalArgumentException> { requireView(signatures, bad, manifest, false) }
        for (bad in listOf(manifest.substringBefore("ADMIN_POLICY_COMPLIANCE"), "$manifest :testOnly(0x1)=true"))
            assertFailsWith<IllegalArgumentException> { requireView(signatures, info, bad, false) }
    }
}
