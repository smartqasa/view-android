package com.smartqasa.view

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Looper
import android.view.ViewGroup
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows.shadowOf
import android.content.pm.PackageManager
import com.smartqasa.view.browser.Problem
import com.smartqasa.view.browser.RetryDelay
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.*
import com.smartqasa.view.mobile.*
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class TabletTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val site = checkNotNull(Dashboard.forSetup("https://home.example.org"))
    private val saved = Configuration(site, DisplayMode(kiosk = true), commands = true)
    private val now = 1_800_000_000L
    private fun packet(command: String, value: Any? = null, channel: String? = null, id: String = "request_001") =
        JSONObject().put("kind", "command").put("message", "view_maintenance").put("data", JSONObject()
            .put("command", command).put("request_id", id).put("issued_at", now)
            .put("value", value).put("channel", channel))

    @Test fun maintenanceDoesNotImplySoundDisplayOrFind() {
        val old = app.getSharedPreferences("view", 0)
        old.edit().putString("address", site.url).putBoolean("kiosk", true).putBoolean("commands", true).apply()
        val original = checkNotNull(SettingsStore(app).read())
        assertFalse(original.commands) // Unpaired grants from a previous version are inert.
        assertFalse(original.remoteDisplay || original.remoteAudio || AlertOptions(app).any(original))
        val gate = Gate(app.getSharedPreferences("gate", 0))
        for (item in listOf(packet("volume", 100, "alarm"), packet("brightness", 80),
                packet("screen_off"), packet("screen_on"), packet("screensaver")))
            assertNull(gate.accept(item, now, saved))
        val display = saved.copy(remoteDisplay = true)
        assertNull(gate.accept(packet("screen_off"), now, display.copy(display = DisplayMode())))
        if (!Product.kiosk) {
            assertNull(gate.accept(packet("screen_off"), now, display))
            return
        }
        assertEquals(Command.SCREEN_OFF, gate.accept(packet("screen_off"), now, display)?.command)
        assertNull(gate.accept(packet("screen_off"), now + 10, display))
        assertFalse(checkNotNull(gate.accept(packet("brightness", 73, id = "request_002"), now + 10, display)).allowed(original))
        SettingsStore(app).save(display.copy(display = DisplayMode(true, true, 73)))
        assertEquals(73, SettingsStore(app).read()?.display?.brightness)
    }

    @Test fun onlySpecificDisplaySettingsAreAcceptedAndOnlyInKiosk() {
        val gate = Gate(app.getSharedPreferences("display-test", 0))
        val config = saved.copy(remoteDisplay = true)
        var sequence = 0
        fun tryLevel(command: String, value: Int): Request? {
            val item = packet(command, value, id = "display_${sequence++}")
            val time = now + sequence * 2L
            assertNull(gate.accept(item, time, config.copy(display = DisplayMode())))
            assertNull(gate.accept(item, time, saved))
            return gate.accept(item, time, config)
        }
        for (command in listOf("keep_awake", "browser_recovery")) {
            assertNull(tryLevel(command, 2))
            for (flag in 0..1) assertEquals(flag.takeIf { Product.kiosk }, tryLevel(command, flag)?.value)
        }
        for (minutes in listOf(0, 1, 2, 5, 10, 15, 30, 60))
            assertEquals(minutes.takeIf { Product.kiosk }, tryLevel("saver_minutes", minutes)?.value)
        for (minutes in listOf(-1, 3, 6, 90)) assertNull(tryLevel("saver_minutes", minutes))
        for (name in listOf("motion", "pin", "ownerRecovery", "lock_task", "home", "camera", "remote_audio"))
            assertNull(tryLevel(name, 1))
    }

    @Test fun statusReadbackRequiresTheCorrespondingPermissionAndMode() {
        val ordinary = Status.read(app, saved, "Dashboard")
        assertNull(ordinary.display)
        assertTrue(ordinary.levels.isEmpty())
        val display = saved.copy(remoteDisplay = true, display = DisplayMode(true, true, 60))
        val sample = Status.read(app, display, "Blank")
            .copy(levels = mapOf(Sound.ALARM to 85, Sound.MEDIA to 40))
        val values = sample.fields()
        if (!Product.kiosk) {
            assertFalse(values.has("screen_content"))
            return
        }
        assertEquals("Blank", values["screen_content"])
        assertEquals(60, values["brightness"])
        assertEquals(true, values["keep_awake"])
        assertEquals(5, values["saver_minutes"])
        assertEquals(false, values["browser_recovery"])
        assertEquals(85, values["volume_alarm"])
        assertEquals(40, values["volume_media"])
        assertNull(Status.read(app, display.copy(display = DisplayMode()), "Dashboard").display)
    }

    @Test fun levelsAreBoundedAndRestrictedChannelsCannotBeSubstituted() {
        val gate = Gate(app.getSharedPreferences("audio", 0))
        val cfg = saved.copy(remoteAudio = true)
        for (input in listOf(-1, 101, -0.2, "1.5", true, "NaN", "0x11", "0;1"))
            assertNull(gate.accept(packet("volume", input, "media"), now, cfg))
        assertNull(gate.accept(packet("volume", 25, "all"), now, cfg))
        assertNull(gate.accept(packet("screen_on", 0), now, cfg))
        Sound.entries.forEachIndexed { i, sound ->
            val command = packet("volume", "75", sound.name.lowercase(), "channel_$i")
            if (!Product.kiosk) {
                assertNull(gate.accept(command, now + i * 3, cfg))
                return@forEachIndexed
            }
            val request = checkNotNull(gate.accept(command, now + i * 3, cfg))
            assertEquals(sound, request.channel)
            assertEquals(75, request.value)
            assertNull(gate.accept(command, now + i * 3 + 2, cfg))
        }
        assertEquals(8, Level(0, 15, 2).index(50))
        assertEquals(1, Level(1, 7, 2).index(0))
        assertEquals(7, Level(1, 7, 2).index(100))
        assertEquals(50, Level(0, 14, 7).percent)
        assertFalse(Sound.ACCESSIBILITY.supported)
        assertEquals(9, Sound.entries.size)
    }

    @Test fun notificationsCannotTriggerFinderOrGeneralCommands() {
        val gate = Gate(app.getSharedPreferences("commands", 0))
        val cfg = saved.copy(remoteAudio = true)
        val volume = packet("volume", 70, "media")
        volume.put("kind", "notification")
        assertNull(gate.accept(volume, now, cfg))
        assertEquals(Notice.MESSAGE, notice(volume, true, true))
        assertNull(notice(volume, false, true))
        for (name in listOf("view_find_phone", "view_stop_ring")) {
            val event = JSONObject().put("message", name)
            assertNull(notice(event, true, true))
            event.put("kind", "command")
            assertNull(notice(event, true, false))
            assertEquals(if (name.endsWith("phone")) Notice.RING else Notice.STOP, notice(event, false, true))
            event.put("kind", "notification")
            assertEquals(Notice.MESSAGE, notice(event, true, true))
        }
    }

    @Test fun simulatedAlertsRequireConsentAndProvideAnAudibleBoundedStopAction() {
        // A Robolectric service without onStartCommand has no network or live Android audio.
        val service = Robolectric.buildService(AlertService::class.java).create()
        val instance = service.get()
        val manager = instance.getSystemService(NotificationManager::class.java)
        val notifications = shadowOf(manager)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        instance.createChannels()
        val cfg = saved.copy(installId = "fixture", credential = "test-session")
        val options = AlertOptions(app)
        val message = JSONObject().put("kind", "notification").put("message", "Delivery").put("title", "Notice")
        val find = JSONObject().put("kind", "command").put("message", "view_find_phone").put("hass_confirm_id", "f".repeat(32))
        instance.receive(cfg, message)
        instance.receive(cfg, find)
        assertEquals(0, notifications.size())
        options.set(cfg, "messages", true)
        instance.receive(cfg, message)
        assertEquals(1, notifications.size())
        assertEquals("messages", notifications.allNotifications.single().channelId)
        instance.receive(cfg, find)
        assertEquals(1, notifications.size())
        options.set(cfg, "find", true)
        instance.receive(cfg, find)
        val alarm = notifications.allNotifications.single { it.channelId == "alarm_stream" }
        assertEquals(Notification.CATEGORY_ALARM, alarm.category)
        assertEquals(30_000L, alarm.timeoutAfter)
        assertTrue(alarm.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals("Stop ringing", alarm.actions.single().title.toString())
        val channel = manager.getNotificationChannel(alarm.channelId)
        assertEquals(AudioAttributes.USAGE_ALARM, channel.audioAttributes.usage)
        assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), channel.sound)
        assertTrue(DevicePermissions.read(app, cfg.copy(reports = false), false, true).finder)
        assertFalse(DevicePermissions.read(app, cfg, true, false).finder)
        options.set(cfg, "find", false)
        assertEquals("messages", notifications.allNotifications.single().channelId)
        assertFalse(DevicePermissions.read(app, cfg, true, true).finder)
        options.set(cfg, "find", true)
        shadowOf(Looper.getMainLooper()).idleFor(36, TimeUnit.SECONDS)
        instance.receive(cfg, JSONObject(find.toString()).put("hass_confirm_id", "b".repeat(32)))
        assertEquals(2, notifications.size())
        instance.receive(cfg, JSONObject().put("kind", "command").put("message", "view_stop_ring"))
        instance.receive(cfg, find)
        assertEquals(1, notifications.size())
        service.destroy()
    }

    @Test fun finderConsentIsBoundToTheCurrentRegistration() {
        val options = AlertOptions(app)
        val first = saved.copy(installId = "synthetic1", credential = "test-session")
        options.set(first, "find", true)
        assertTrue(options.enabled(first, "find"))
        assertFalse(options.enabled(first, "messages"))
        assertFalse(options.any(first.copy(installId = "synthetic2")))
        val other = first.copy(dashboard = checkNotNull(Dashboard.forSetup("https://two.example.org")))
        assertFalse(options.any(other))
        options.offerAfterLoad(other)
        options.retainFor(other)
        assertTrue(options.takeOffer(other))
        options.retainFor(first)
        assertFalse(options.enabled(first, "find"))
        options.set(other, "messages", true)
        assertFalse(options.enabled(other, "find"))
        options.clear()
        assertFalse(options.any(other))
    }

    @Test fun kioskPinAcceptsFourThroughTenDigitsAndPreservesLeadingZeroes() {
        val prefs = app.getSharedPreferences("pin-length", 0)
        val guard = Verifier(prefs) { value, _ -> "test-" + value.reversed() }
        val recovery = "4985721056938012"
        for (length in 4..10) {
            val pin = "0123456789".take(length)
            assertTrue(guard.set(pin, recovery))
            assertFalse(guard.check(pin.drop(1), now))
            assertTrue(guard.check(pin, now))
        }
        for (invalid in listOf("", "123", "123a", "12345678901", recovery)) {
            assertFailsWith<IllegalArgumentException> { guard.set(invalid, recovery) }
        }
        assertTrue(guard.check("0123456789", now))
        assertTrue(guard.check(recovery, now))
    }

    @Test fun offlinePinHasRecoveryAndPersistentBackoff() {
        val prefs = app.getSharedPreferences("fixture", 0)
        fun verifier() = Verifier(prefs) { value, _ -> "test-" + value.reversed() }
        val guard = verifier()
        assertFalse(guard.enabled)
        assertFailsWith<IllegalArgumentException> { guard.set("123", "1111111111111111") }
        assertTrue(guard.set("365723", "7520109893216043"))
        repeat(5) { assertFalse(guard.check("010101", now)) }
        assertEquals(29L, verifier().waiting(now + 1))
        assertFalse(verifier().check("365723", now + 15))
        assertTrue(verifier().check("7520109893216043", now + 31))
        assertTrue(guard.check("365723", now + 32))
        assertTrue(guard.clear())
        assertFalse(guard.enabled)
    }

    @Test fun browserRetriesAreBoundedAndNeverBypassLoginOrTls() {
        val delay = RetryDelay()
        assertEquals(listOf(10,20,40,80,160,300,300), List(7) { (delay.next(Problem.SERVER)!! / 1000).toInt() })
        for (problem in Problem.entries - setOf(Problem.SERVER, Problem.WEBVIEW, Problem.OFFLINE))
            assertNull(delay.next(problem))
        delay.stable()
        assertEquals(10_000L, delay.next(Problem.WEBVIEW))
        assertEquals(20_000L, delay.next(Problem.OFFLINE))
    }

    @Test fun displayAndSoundAreAvailableOfflineAndOpenWithoutChangingPermissionsOrVolume() {
        SettingsStore(app).save(saved)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val screen = controller.get()
        screen.unlockSettings()
        val page = settingsPage()
        chooseSetting(R.id.deviceControls)
        val root = checkNotNull(page.findViewById<android.view.ViewGroup>(R.id.device_settings_page))
        fun labels(view: android.view.View): List<String> = buildList {
            view.contentDescription?.let { add(it.toString()) }
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) addAll(labels(view.getChildAt(i)))
        }
        val rows = labels(root)
        assertTrue(rows.any { it.startsWith("Media") })
        assertTrue(rows.any { it.startsWith("Alarms") })
        assertTrue(rows.indexOfFirst { it.startsWith("Brightness") } > rows.indexOfFirst { it.startsWith("Alarms") })
        assertTrue(rows.any { it.startsWith("Keep screen awake") })
        chooseSetting(R.id.settings_back, R.id.messageSettings)
        assertTrue(labels(root).any { it.startsWith("Find my phone") })
        assertEquals(PackageManager.PERMISSION_DENIED, screen.checkSelfPermission(Manifest.permission.CAMERA))
        assertEquals(ActivityManager.LOCK_TASK_MODE_NONE, screen.getSystemService(ActivityManager::class.java).lockTaskModeState)
        assertFalse(Protection(screen) {}.locked)
        controller.pause().stop().destroy()
    }

    @Test fun ordinaryDevicesCannotSelfEnrollOrLaunchOnBoot() {
        val settings = SettingsStore(app)
        settings.save(saved)
        app.getSharedPreferences("tablet", 0).edit().putBoolean("ownerRecovery", true).apply()
        val component = android.content.ComponentName(app, "com.smartqasa.view.kiosk.RecoveryReceiver")
        val receiver = runCatching { app.packageManager.getReceiverInfo(component, 0) }.getOrNull()
        if (Product.managed) {
            val target = Class.forName(checkNotNull(receiver).name).getDeclaredConstructor()
                .newInstance() as android.content.BroadcastReceiver
            val shadow = shadowOf(app)
            shadow.clearNextStartedActivities()
            for (action in listOf(android.content.Intent.ACTION_BOOT_COMPLETED,
                    android.content.Intent.ACTION_MY_PACKAGE_REPLACED, "com.smartqasa.view.RECOVER")) {
                target.onReceive(app, android.content.Intent(action))
                assertNull(shadow.nextStartedActivity)
            }
        } else assertNull(receiver)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val protection = Protection(activity) {}
        activity.unlockSettings()
        chooseSetting(R.id.kioskMode)
        val views = arrayListOf<android.view.View>()
        val window = checkNotNull(settingsPage().window)
        window.decorView.findViewsWithText(views, activity.getString(R.string.owner_recovery),
            android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(views.isEmpty())
        val toggle = checkNotNull(window.findViewById<android.view.View>(R.id.kioskProtection))
        assertFalse(toggle.isEnabled)
        toggle.performClick()
        assertFalse(protection.locked)
        assertTrue(protection.pin.verifier.enabled)
        assertFalse(ManagedDevice(activity).canReboot())
        controller.pause().stop().destroy()
    }

    @Test fun cameraDenialLeavesTheClockDismissibleAndBackgroundingStopsTheCover() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val display = KioskScreen(activity, KioskController(activity.window))
        display.prefs.edit().putBoolean("motion", true).apply()
        display.configure(DisplayMode(kiosk = true))
        display.resume()
        display.show(false)
        assertEquals("Screensaver", display.state)
        assertEquals(PackageManager.PERMISSION_DENIED, activity.checkSelfPermission(Manifest.permission.CAMERA))
        val root = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
        assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            root.getChildAt(0).importantForAccessibility)
        root.getChildAt(root.childCount - 1).performClick()
        assertFalse(display.covered)
        display.show(false)
        display.pause()
        assertEquals("Dashboard", display.state)
        assertFalse(display.covered)
        display.close()
        controller.pause().stop().destroy()
    }

    @Test fun timerStartsAfterActualInactivityAndOnlyInKiosk() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().windowFocusChanged(true)
        val activity = controller.get()
        val display = KioskScreen(activity, KioskController(activity.window))
        fun waitSeconds(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)
        display.resume()
        assertEquals(5, display.delay)
        assertTrue(display.useMotion)
        assertFalse(display.motionReady)
        waitSeconds(301)
        assertFalse(display.covered)
        display.configure(DisplayMode(kiosk = true))
        waitSeconds(299)
        assertFalse(display.covered)
        display.reset()
        waitSeconds(299)
        assertFalse(display.covered)
        display.touch(true)
        waitSeconds(301)
        assertFalse(display.covered)
        display.touch(false)
        waitSeconds(299)
        assertFalse(display.covered)
        waitSeconds(1)
        assertEquals("Screensaver", display.state)
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root.getChildAt(root.childCount - 1).performClick()
        assertEquals("Dashboard", display.state)
        display.prefs.edit().putInt("minutes", 0).putBoolean("motion", false).apply()
        display.configure(DisplayMode())
        display.configure(DisplayMode(kiosk = true))
        waitSeconds(301)
        assertFalse(display.covered || display.useMotion)
        assertEquals(0.takeIf { Product.kiosk }, Status.read(app, saved.copy(remoteDisplay = true), display.state).display?.minutes)
        display.prefs.edit().putInt("minutes", 2).apply()
        display.reset()
        waitSeconds(119)
        assertFalse(display.covered)
        waitSeconds(1)
        assertTrue(display.covered)
        display.configure(DisplayMode())
        assertFalse(display.covered)
        assertEquals(2, display.delay)
        display.close()
        controller.pause().stop().destroy()
    }

    @Test fun motionNeedsBothAppConsentAndAndroidAccessAndIsUnavailableWithoutAFrontCamera() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val display = KioskScreen(activity, KioskController(activity.window))
        val features = shadowOf(app.packageManager)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
        assertFalse(display.hasCamera)
        app.addFrontCamera()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertTrue(display.useMotion)
        assertFalse(display.motionReady)
        display.prefs.edit().putBoolean("motion", true).apply()
        assertEquals(Product.kiosk, display.motionReady)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, false)
        assertFalse(display.motionReady)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        assertFalse(display.motionReady)
        display.prefs.edit().putBoolean("motion", false).apply()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertFalse(display.useMotion || display.motionReady)
        display.close()
        controller.pause().stop().destroy()
    }

    @Test fun simulatedMediaAndAlarmChangesUseTheRequestedStreamOnly() {
        val device = Levels(app)
        val media = checkNotNull(device.read(Sound.MEDIA))
        val alarm = checkNotNull(device.read(Sound.ALARM))
        assertEquals(Outcome.APPLIED, device.apply(Sound.MEDIA, 40))
        assertEquals(media.index(40), device.read(Sound.MEDIA)?.current)
        assertEquals(alarm, device.read(Sound.ALARM))
        assertEquals(Outcome.APPLIED, device.apply(Sound.ALARM, 80))
        assertEquals(alarm.index(80), device.read(Sound.ALARM)?.current)
        assertEquals(media.index(40), device.read(Sound.MEDIA)?.current)
        assertEquals(Outcome.DENIED, device.apply(Sound.ALARM, 101))
        assertEquals(Outcome.UNSUPPORTED, device.apply(Sound.ACCESSIBILITY, 80))
    }

    @Test fun blankScreenWakesLocallyAndResetsWindowBrightnessWithoutADeviceLock() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val cover = KioskScreen(activity, KioskController(activity.window))
        cover.resume()
        cover.show(true)
        assertFalse(cover.covered)
        cover.configure(DisplayMode(true, true, 67))
        cover.show(true)
        assertTrue(cover.covered)
        assertEquals(0.01f, activity.window.attributes.screenBrightness)
        cover.configure(DisplayMode(true, false, 50))
        assertTrue(cover.covered)
        assertEquals(0.01f, activity.window.attributes.screenBrightness)
        cover.wake()
        assertFalse(cover.covered)
        assertEquals(0.50f, activity.window.attributes.screenBrightness)
        cover.close()
        controller.pause().stop().destroy()
    }
}
