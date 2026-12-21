package com.smartqasa.view

import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.smartqasa.view.kiosk.DeviceSettings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class DeviceIpTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(ConnectivityManager::class.java)

    private fun links(vararg values: String) = LinkProperties().apply {
        // Android exposes assigned addresses for reading but hides the constructor in the SDK.
        val constructor = LinkAddress::class.java.getConstructor(String::class.java)
        setLinkAddresses(values.map { constructor.newInstance(it) })
    }

    private fun drawer(activity: MainActivity) = DeviceSettings(activity, Product.kiosk) {
        category(R.string.dashboard_settings, R.string.dashboard_summary, R.drawable.ic_server, R.id.dashboardSettings) {}
    }.also {
        it.show()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun footerPrefersIpv4AndTracksChangesWithoutKeepingAnOfflineAddress() {
        val network = checkNotNull(manager.activeNetwork)
        val ipv6 = "2001:db8::7"
        shadowOf(manager).setLinkProperties(network, links("fe80::2/64", "$ipv6/64", "192.168.42.7/24"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val before = shadowOf(manager).networkCallbacks.toSet()
        val dialog = drawer(controller.get())
        val callback = (shadowOf(manager).networkCallbacks - before).single()
        val ip = checkNotNull(dialog.findViewById<TextView>(R.id.device_ip))
        val list = ip.parent as ViewGroup
        val version = list.getChildAt(list.indexOfChild(ip) - 1) as TextView
        assertTrue(version.text.endsWith(BuildConfig.VERSION_NAME))
        assertEquals(version.textSize, ip.textSize)
        assertEquals(version.currentTextColor, ip.currentTextColor)
        assertEquals(Gravity.CENTER, ip.gravity)
        assertEquals(View.VISIBLE, ip.visibility)
        assertEquals("Device IP   192.168.42.7", ip.text.toString())

        callback.onLinkPropertiesChanged(network, links("fe80::2/64", "$ipv6/64"))
        assertEquals(app.getString(R.string.device_ip, InetAddress.getByName(ipv6).hostAddress), ip.text.toString())
        callback.onLinkPropertiesChanged(network, links("127.0.0.1/8", "169.254.1.2/16", "fe80::2/64"))
        assertEquals(View.GONE, ip.visibility)
        assertTrue(ip.text.isEmpty())
        callback.onLinkPropertiesChanged(network, links("192.168.42.8/24"))
        assertTrue(ip.text.endsWith("192.168.42.8"))
        callback.onLost(network)
        callback.onLinkPropertiesChanged(network, links("192.168.42.8/24"))
        assertEquals(View.GONE, ip.visibility)
        assertTrue(ip.text.isEmpty())
        dialog.dismiss()
        assertFalse(callback in shadowOf(manager).networkCallbacks)
        controller.pause().stop().destroy()
    }

    @Test fun offlineDrawerListensOnlyOnTheDrawerAndRereadsOnReturn() {
        val network = checkNotNull(manager.activeNetwork)
        val original = manager.activeNetworkInfo
        shadowOf(manager).setActiveNetworkInfo(null)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val before = shadowOf(manager).networkCallbacks.toSet()
        val dialog = drawer(controller.get())
        val ip = checkNotNull(dialog.findViewById<TextView>(R.id.device_ip))
        assertEquals(View.GONE, ip.visibility)
        val callback = (shadowOf(manager).networkCallbacks - before).single()
        callback.onAvailable(network)
        callback.onLinkPropertiesChanged(network, links("10.1.2.3/24"))
        assertEquals(View.VISIBLE, ip.visibility)
        assertTrue(ip.text.endsWith("10.1.2.3"))

        checkNotNull(dialog.findViewById<View>(R.id.openSettings)).performClick()
        assertNull(dialog.findViewById<View>(R.id.device_ip))
        assertEquals(before, shadowOf(manager).networkCallbacks.toSet())
        checkNotNull(dialog.findViewById<View>(R.id.dashboardSettings)).performClick()
        assertNull(dialog.findViewById<View>(R.id.device_ip))
        checkNotNull(dialog.findViewById<View>(R.id.settings_back)).performClick()
        assertEquals(before, shadowOf(manager).networkCallbacks.toSet())
        shadowOf(manager).setActiveNetworkInfo(original)
        shadowOf(manager).setLinkProperties(network, links("10.1.2.4/24"))
        checkNotNull(dialog.findViewById<View>(R.id.settings_back)).performClick()
        val updated = checkNotNull(dialog.findViewById<TextView>(R.id.device_ip))
        assertTrue(updated.text.endsWith("10.1.2.4"))
        dialog.dismiss()
        assertEquals(before, shadowOf(manager).networkCallbacks.toSet())
        controller.pause().stop().destroy()
    }
}
