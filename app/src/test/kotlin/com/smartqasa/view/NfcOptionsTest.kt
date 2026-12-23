package com.smartqasa.view

import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcManager
import android.os.Looper
import android.view.View
import android.widget.EditText
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.HomeTag
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNfcAdapter
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class NfcOptionsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun standardMessageRoundTripsAndRespectsCapacity() {
        for (id in listOf("front-door", "Kitchen 2", "金色", UUID.randomUUID().toString())) {
            val message = HomeTag.message(id)
            assertEquals(id, HomeTag.read(NdefMessage(message.toByteArray())))
            assertTrue(HomeTag.canWrite(message, true, message.byteArrayLength))
            assertFalse(HomeTag.canWrite(message, true, message.byteArrayLength - 1))
            assertFalse(HomeTag.canWrite(message, false, message.byteArrayLength))
        }
        assertEquals("https://www.home-assistant.io/tag/abc", HomeTag.message("abc").records.single().toUri().toString())
    }

    @Test fun rejectForeignAmbiguousAndMalformedNdefMessages() {
        val base = "https://www.home-assistant.io/tag/"
        for (url in listOf("https://www.home-assistant.io.example.org/tag/id", "http://www.home-assistant.io/tag/id",
            "https://www.home-assistant.io@other.example/tag/id", base, base + "a%2Fb", base + "a%252Fb",
            base + "..", base + "id?query", base + "id#fragment", base + "a/b", base + "bad%00")) {
            assertNull(HomeTag.read(NdefMessage(NdefRecord.createUri(url))))
        }
        val valid = NdefRecord.createUri(base + "id")
        assertNull(HomeTag.read(NdefMessage(valid, valid)))
        assertNull(HomeTag.read(NdefMessage(NdefRecord.createTextRecord("en", base + "id"))))
        assertNull(HomeTag.read(null))
    }

    @Test fun foregroundReaderStartsOnlyOnRequestAndStopsOnPause() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_NFC, true)
        ShadowNfcAdapter.setNfcHardwareExists(true)
        val adapter = checkNotNull(app.getSystemService(NfcManager::class.java).defaultAdapter)
        val reader = shadowOf(adapter)
        reader.setEnabled(true)
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        SettingsStore(app).save(Configuration(checkNotNull(Dashboard.forSetup("https://example.org/dashboard")),
            DisplayMode(Product.kiosk), "sealed", installId = "fixture"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val host = controller.get()
        if (Product.kiosk) host.unlockSettings() else host.openPhoneDrawer()
        chooseSetting(R.id.openSettings, R.id.nfcSettings, R.id.nfcWrite)
        val prompt = ShadowDialog.getLatestDialog()
        val input = prompt.findViewById<EditText>(R.id.nfcTagId)!!
        UUID.fromString(input.text.toString())
        val button = prompt.findViewById<View>(android.R.id.button1)!!
        input.setText("some/path")
        button.performClick()
        assertTrue(prompt.isShowing)
        assertFalse(reader.isInReaderMode)
        input.setText("entry")
        button.performClick()
        assertTrue(reader.isInReaderMode)
        controller.pause()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(reader.isInReaderMode)
        controller.stop().destroy()
    }
}
