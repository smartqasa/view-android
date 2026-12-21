package com.smartqasa.view

import com.smartqasa.view.apps.*
import java.net.InetAddress
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtifactTest {
    private val sample = Artifact("org.example.reader", "1.2.3", 15, "a".repeat(64), "b".repeat(64), 42)
    @Test fun exactMetadataAndInstalledIdentity() {
        assertEquals(sample, Artifact.parse(sample.fields()))
        sample.checkExisting(sample.signer, 14)
        for (name in listOf("com.smartqasa.view", "com.smartqasa.view.kiosk", "android.settings",
            "com.android.camera", "com.google.android.gms", "bad", "a.3", "a.b/other")) {
            assertFailsWith<Refusal> { sample.copy(app = name) }
        }
        for (bad in listOf(sample.fields().put("size", "42"), sample.fields().put("version_code", 15.0),
            sample.fields().put("version_code", 0), sample.fields().put("signer_sha256", "bad"),
            sample.fields().put("debug", true), sample.fields().put("version_name", "\u202Eone"),
            sample.fields().put("size", MAX_BYTES + 1))) {
            assertFailsWith<Refusal> { Artifact.parse(bad) }
        }
        assertFailsWith<Refusal> { sample.checkExisting("c".repeat(64), 14) }
        for (version in listOf(15L, 16L)) assertFailsWith<Refusal> { sample.checkExisting(sample.signer, version) }
    }

    @Test fun publicHttpsLinkOnlyAndSafeReleaseRedirect() {
        val url = Sources.link("https://github.com/project/app/releases/download/v1/reader.apk")
        for (bad in listOf("http://a.b/r.apk", "https://@a.b/r.apk", "https://x:y@a.b/r.apk",
            "file:///tmp/test.apk", "https://127.0.0.1/r.apk", "https://[::1]/r.apk", "https://0x7f000001/r.apk",
            "https://a.b:4333/r.apk", "https://a.b/r.apk?q=x", "https://a.b/r.apk#t",
            "https://a.b/../r.apk", "https://a.b/a/%2e%2e/r.apk", "https://a.b/b.apks", "https://a.local/r.apk")) {
            assertFailsWith<Refusal>(bad) { Sources.link(bad) }
        }
        assertFailsWith<Refusal> { Sources.link("https://github.com/other-path?x=1", url) }
        assertFailsWith<Refusal> { Sources.link("//cdn.example.net/change", url) }
        assertFailsWith<Refusal> { Sources.link("http://github.com/unsafe", url) }
        assertEquals("release-assets.githubusercontent.com",
            Sources.link("https://release-assets.githubusercontent.com/owner/blob?ephemeral=1", url).host)
        assertEquals("github.com", Sources.link("/another.apk", url).host)
    }

    @Test fun neverUseSpecialOrPrivateNetworks() {
        for (ip in listOf("127.1.1.1", "10.0.2.2", "192.168.1.50", "169.254.169.254", "172.31.1.1",
            "192.0.2.1", "198.18.0.1", "100.64.0.1", "224.0.0.1", "::1", "fd00::4", "fe80::1",
            "::ffff:10.0.0.1", "2001:db8::1", "2002:7f00::1", "64:ff9b::a00:202")) {
            assertFalse(Sources.isPublic(InetAddress.getByName(ip)), ip)
        }
        assertTrue(Sources.isPublic(InetAddress.getByName("8.8.4.4")))
        assertTrue(Sources.isPublic(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun streamingBoundAndExactLength() = runBlocking {
        val temp = File.createTempFile("bounded-test-", ".apk")
        try {
            for (length in listOf(MAX_BYTES + 1, 24L, 1L)) {
                assertFailsWith<Refusal> { Sources.copy("abc".byteInputStream(), temp, length) }
            }
            Sources.copy("abc".byteInputStream(), temp, -1)
            assertEquals("abc", temp.readText())
        } finally { temp.delete() }
    }
}
