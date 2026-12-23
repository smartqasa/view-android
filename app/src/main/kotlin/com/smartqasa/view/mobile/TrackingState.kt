package com.smartqasa.view.mobile

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import com.smartqasa.view.Configuration
import com.smartqasa.view.Product
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal data class Place(val id: String, val name: String, val lat: Double, val lon: Double, val radius: Double) {
    fun distance(fix: Location): Double {
        val result = FloatArray(1)
        Location.distanceBetween(lat, lon, fix.latitude, fix.longitude, result)
        return result[0].toDouble()
    }
}

/** The membership test and the high-accuracy band are independent decisions. */
internal object Presence {
    fun contains(distance: Double, radius: Double, accuracy: Double, previous: Boolean, improved: Boolean) =
        when {
            distance - accuracy >= radius -> false
            !improved || distance + accuracy <= radius -> true
            else -> previous
        }

    fun inBand(inside: Boolean, expanded: Boolean, range: Int) =
        if (range == 0) inside else expanded && !inside

    fun reasons(automatic: Boolean, zone: Boolean, bluetooth: Boolean, both: Boolean, live: Boolean) =
        buildList {
            if (automatic && (!both || zone && bluetooth)) {
                if (zone) add("Zone")
                if (bluetooth) add("Bluetooth")
            }
            if (live) add("Live Tracking")
        }

    fun duration(minutes: Int) = minutes in 5..360 && minutes % 5 == 0
    fun deadline(now: Long, minutes: Int): Long {
        require(duration(minutes))
        return now + minutes * 60_000L
    }

    fun rejected(age: Long, accuracy: Float, limit: Int, old: Boolean, duplicate: Boolean,
        elapsed: Long, priority: Boolean): String? = when {
        age !in 0..120_000 -> "Stale fix"
        !accuracy.isFinite() || accuracy < 0 || accuracy > limit -> "Insufficient accuracy"
        old -> "Out of order"
        !priority && duplicate && elapsed < 900_000 -> "Duplicate"
        !priority && elapsed < 5000 -> "Too frequent"
        else -> null
    }
}

/** Preferences are scoped to one installation on one home. Never put coordinates in history. */
internal class TrackingState(context: Context, val home: Configuration) {
    val app: Context = context.applicationContext
    val prefs = app.getSharedPreferences("location_settings", Context.MODE_PRIVATE)
    val registration = home.installId.orEmpty() + "@" + home.dashboard.origin
    val current get() = home.registered && prefs.getString("registration", null) == registration
    fun flag(key: String, default: Boolean = false) = if (current) prefs.getBoolean(key, default) else default
    fun number(key: String, default: Int) = if (current) prefs.getInt(key, default) else default
    fun ids(key: String) = if (current) prefs.getStringSet(key, emptySet()).orEmpty().toSet() else emptySet()
    val precise get() = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val owner get() = Product.managed && app.getSystemService(DevicePolicyManager::class.java)
        .isDeviceOwnerApp(app.packageName)
    val recovery get() = owner && flag("recovery") && home.deliveryEnabled
    val regular get() = LocationSharing.enabled(home)
    val authorized get() = (regular || recovery) && LocationSharing.permitted(app)
    val zoneOnly get() = !Product.kiosk && flag("zoneOnly")
    val exact get() = regular && !zoneOnly && LocationSharing.permitted(app)
    val remote get() = home.deliveryEnabled && authorized && (recovery || regular && flag("remote"))
    val zonesEnabled get() = !Product.kiosk && regular && flag("zones", true)
    val interval get() = number("interval", 5).coerceIn(5, 86400)
    val range get() = number("range", 300)
    val minutes get() = number("minutes", 30)
    val improved get() = flag("improved")
    val places: List<Place> get() {
        if (!current) return emptyList()
        val rows = JSONArray(prefs.getString("places", "[]"))
        return (0 until rows.length()).map { i ->
            val r = rows.getJSONObject(i)
            Place(r.getString("id"), r.getString("name"), r.getDouble("latitude"),
                r.getDouble("longitude"), r.getDouble("radius"))
        }
    }

    fun syncZones(result: JSONObject) {
        if (!current || Product.kiosk || !regular) return
        val list = result.optJSONArray("zones")?.toString() ?: return
        val labs = result.optBoolean("improved")
        if (prefs.getString("places", null) == list && improved == labs) return
        prefs.edit {
            putString("places", list)
            putBoolean("improved", labs)
            remove("inside")
            remove("member")
        }
        Tracking.sync(app, home, force = true)
    }

    fun snapshot(): JSONObject {
        val reasons = Tracking.active(this)
        val mode = when {
            !authorized -> "off"
            !regular -> "recovery"
            zoneOnly -> "zones"
            else -> "exact"
        }
        return JSONObject().put("mode", mode).put("remote", remote)
            .put("live", "Live Tracking" in reasons).put("minutes", minutes)
            .put("interval", interval).put("reasons", JSONArray(reasons))
            .put("zones", !Product.kiosk && authorized && (zonesEnabled || zoneOnly || flag("automatic")))
    }

    fun zoneIds(fix: Location): List<String>? {
        if (!current || !prefs.contains("places")) return null
        val old = ids("member")
        val members = places.map { it to it.distance(fix) }.filter { (p, distance) ->
            Presence.contains(distance, p.radius, fix.accuracy.toDouble(), p.id in old, improved)
        }.sortedWith(compareBy({ it.first.radius }, { it.second })).map { it.first.id }
        prefs.edit { putStringSet("member", members.toSet()) }
        return members
    }

    fun limit(source: String) = number(when (source) {
        "zone_entry", "zone_exit" -> "zoneAccuracy"
        "single" -> "singleAccuracy"
        else -> "backgroundAccuracy"
    }, 200)

    fun record(source: String, result: String, accuracy: Float? = null, zone: String? = null) {
        synchronized(TrackingState::class.java) {
            if (!current) return
            val now = System.currentTimeMillis()
            prefs.edit {
                if (result == "Sent") {
                    putLong("sent", now)
                    putString("source", source)
                    if (accuracy != null) putFloat("accuracy", accuracy)
                }
            }
            if (flag("history")) {
                val line = listOfNotNull(Instant.ofEpochMilli(now).toString(), source, zone,
                    accuracy?.let { "${it.toInt()} m" }, result).joinToString(" · ")
                LocationLog(app).use { it.append(now, line) }
            }
        }
    }

    fun history(clear: Boolean = false, page: Int = 0): List<String> {
        if (!current) return emptyList()
        return LocationLog(app).use { it.read(clear, page) }
    }
}

/** Page only visible rows. Never rewrite the entire timeline on each five-second fix. */
internal class LocationLog(app: Context) : SQLiteOpenHelper(app, "location-history.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (at INTEGER NOT NULL, summary TEXT NOT NULL)")
        db.execSQL("CREATE INDEX by_time ON events(at)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    private fun expire() {
        writableDatabase.delete("events", "at < ?", arrayOf((System.currentTimeMillis() - 172800000L).toString()))
    }
    fun append(at: Long, summary: String) {
        expire()
        writableDatabase.execSQL("INSERT INTO events VALUES(?,?)", arrayOf<Any>(at, summary))
    }
    fun read(clear: Boolean, page: Int): List<String> {
        if (clear) { writableDatabase.delete("events", null, null); return emptyList() }
        expire()
        return readableDatabase.rawQuery("SELECT summary FROM events ORDER BY at DESC, rowid DESC LIMIT 51 OFFSET ?",
            arrayOf((page * 50).toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }
}
