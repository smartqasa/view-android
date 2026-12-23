package com.smartqasa.view

import android.Manifest
import android.content.Context
import android.location.Location
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.mobile.Presence
import com.smartqasa.view.mobile.TrackingState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LocationTrackingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home = Configuration(checkNotNull(Dashboard.forSetup("https://demo.ui.nabu.casa")),
        DisplayMode(Product.kiosk), "sealed", installId = "registration", shareLocation = true)
    private fun state(): TrackingState {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val state = TrackingState(app, home)
        app.getSharedPreferences("location_settings", Context.MODE_PRIVATE)
            .edit().clear().putString("registration", state.registration).commit()
        return state
    }

    @Test fun defaultsAndLimits() {
        val s = state()
        assertFalse(s.flag("automatic"))
        assertFalse(s.remote)
        assertTrue(s.exact)
        assertEquals(!Product.kiosk, s.zonesEnabled)
        assertEquals(5, s.interval)
        assertEquals(300, s.range)
        assertEquals(30, s.minutes)
        assertEquals(200, s.limit("zone_exit"))
        assertEquals(1_800_200L, Presence.deadline(200L, 30))
        assertEquals(21_600_000L, Presence.deadline(0, 360))
        listOf(-5, 0, 1, 29, 361, 365).forEach { assertFails { Presence.deadline(0, it) } }
    }

    @Test fun normalAndImprovedBoundaries() {
        assertTrue(Presence.contains(110.0, 100.0, 20.0, false, false))
        var inside = false
        val states = listOf(150, 110, 90, 75, 110, 125).map {
            inside = Presence.contains(it.toDouble(), 100.0, 20.0, inside, true)
            inside
        }
        assertEquals(listOf(false, false, false, true, true, false), states)
        assertFalse(Presence.inBand(true, true, 300))
        assertTrue(Presence.inBand(false, true, 300))
        assertTrue(Presence.inBand(true, false, 0))
        assertFalse(Presence.inBand(false, false, 0))
    }

    @Test fun timeoutOnlyRemovesManualReason() {
        assertEquals(listOf("Bluetooth", "Live Tracking"), Presence.reasons(true, false, true, false, true))
        assertEquals(listOf("Bluetooth"), Presence.reasons(true, false, true, false, false))
        assertEquals(emptyList(), Presence.reasons(true, false, true, true, false))
        assertEquals(emptyList(), Presence.reasons(true, false, false, false, false))
        assertEquals(listOf("Zone", "Bluetooth"), Presence.reasons(true, true, true, true, false))
    }

    @Test fun filtering() {
        assertEquals("Stale fix", Presence.rejected(121000, 1f, 200, false, false, 6000, true))
        assertEquals("Insufficient accuracy", Presence.rejected(0, 201f, 200, false, false, 6000, true))
        assertEquals("Duplicate", Presence.rejected(0, 20f, 200, false, true, 6000, false))
        assertEquals("Out of order", Presence.rejected(0, 20f, 200, true, false, 6000, true))
        assertNull(Presence.rejected(100, 20f, 200, false, false, 100, true))
    }

    @Test fun optionalHistoryAndRegistrationIsolation() {
        val s = state()
        s.record("background", "Offline")
        assertTrue(s.history().isEmpty())
        s.prefs.edit().putBoolean("history", true).putBoolean("remote", true).commit()
        s.record("zone_entry", "Sent", 15f, "zone.home")
        val row = s.history().single()
        assertTrue(row.contains("zone.home") && row.contains("15 m"))
        assertTrue(s.remote)
        val other = TrackingState(app, home.copy(installId = "other"))
        assertFalse(other.remote)
        assertTrue(other.history().isEmpty())
        s.history(clear = true)
        assertTrue(s.history().isEmpty())
    }

    @Test fun privacyIncludesEveryMatchingZoneAndProtectsAddresses() {
        if (Product.kiosk) return
        val s = state()
        val zones = JSONArray()
        for (r in listOf(200, 100)) zones.put(JSONObject().put("id", "zone.z$r").put("name", "Test")
            .put("latitude", 5).put("longitude", 6).put("radius", r))
        s.prefs.edit().putString("places", zones.toString()).putBoolean("zoneOnly", true).commit()
        assertFalse(s.exact)
        assertEquals("zones", s.snapshot().getString("mode"))
        assertEquals(listOf("zone.z100", "zone.z200"), s.zoneIds(Location("test").apply {
            latitude = 5.0
            longitude = 6.0
            accuracy = 10f
        }))
        assertEquals(emptyList(), s.zoneIds(Location("test").apply { accuracy = 10f }))
        assertFalse(TrackingState(app, home.copy(shareLocation = false)).authorized)
    }
}
