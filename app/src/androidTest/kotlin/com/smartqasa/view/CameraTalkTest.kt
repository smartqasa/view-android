package com.smartqasa.view

import android.Manifest
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.lifecycle.lifecycleScope
import androidx.test.platform.app.InstrumentationRegistry
import com.smartqasa.view.browser.CameraTalk
import com.smartqasa.view.browser.CameraChime
import com.smartqasa.view.connection.FrontendAuth
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.kiosk.AndroidTabletPolicy
import com.smartqasa.view.mobile.CameraPopup
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Disposable emulator with host audio disabled. No registration, devices, network or physical microphone. */
class CameraTalkTest {
    @Test fun tabletTapProducesLocalWebRtcTrackOnIsolatedHttpPanel() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val locked = InstrumentationRegistry.getArguments().getString("testProtection") == "true"
        val prompt = InstrumentationRegistry.getArguments().getString("testPrompt") == "true"
        assumeTrue(Product.kiosk && Build.HARDWARE in setOf("ranchu", "goldfish") &&
            InstrumentationRegistry.getArguments().getString("isolatedAudio") == "true" &&
            SettingsStore(context).unconfigured && (granted || locked || prompt))
        val activity = runner.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val home = checkNotNull(Dashboard.forSetup("http://192.168.1.8:8123/smartqasa-portal"))
        val talk = MainActivity::class.java.getDeclaredField("cameraTalk").apply { isAccessible = true }
            .get(activity) as CameraTalk
        val policy = AndroidTabletPolicy(activity)
        val chime = CameraChime(activity)
        var rang = false
        if (locked) assumeTrue(policy.owner && Build.VERSION.SDK_INT >= 30 &&
            policy.mode == ActivityManager.LOCK_TASK_MODE_NONE && policy.packages.isEmpty())
        val features = if (locked) policy.features else 0
        val request = checkNotNull(CameraPopup.parse(JSONObject().put("kind", "command")
            .put("message", "view_camera").put("hass_confirm_id", "b".repeat(32))
            .put("data", JSONObject().put("request_id", "a".repeat(32)).put("issued_at", Instant.now().epochSecond)
                .put("camera", "camera.test").put("duration", 60).put("fullscreen", false).put("wake", true))))
        lateinit var browser: WebView
        val origin = IntArray(2)
        var width = 0
        var height = 0
        fun await(expected: String) {
            val deadline = SystemClock.uptimeMillis() + (if (prompt) 40_000 else 12_000)
            var title: String? = null
            while (title != expected && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(100)
                runner.runOnMainSync {
                    browser.getLocationOnScreen(origin)
                    width = browser.width
                    height = browser.height
                    title = browser.title
                }
            }
            assertEquals(expected, title)
        }
        try {
            runner.runOnMainSync {
                browser = WebView(activity)
                activity.setContentView(browser)
                browser.settings.blockNetworkLoads = true
                @Suppress("SetJavaScriptEnabled")
                browser.settings.javaScriptEnabled = true
                val saved = Configuration(home, DisplayMode(true), "fixture", installId = "fixture")
                FrontendAuth.install(browser, activity.lifecycleScope, saved, home, activity.routes,
                    current = { true }, problem = { error("No network") }, signedOut = {},
                    showAssist = {}, showSettings = {}, authenticated = {},
                    voice = { _, _, _ -> error("No Assist") }, volume = { _, _ -> }, clock = { _, _ -> },
                    camera = { command, dispatch ->
                        talk.request(command, browser, home, { browser.hasWindowFocus() }, dispatch)
                    })
                browser.loadDataWithBaseURL(home.url, """
                    <meta name="viewport" content="width=device-width,initial-scale=1">
                    <home-assistant></home-assistant>
                    <script>
                      const host=document.querySelector('home-assistant');
                      const panel=document.createElement('smartqasa-portal');
                      panel.style.cssText='position:fixed;inset:0';
                      host.attachShadow({mode:'open'}).append(panel);
                      const button=document.createElement('button');
                      button.style.cssText='height:100%;width:100%';
                      button.textContent='Talk';
                      const dialog=document.createElement('dialog');
                      dialog.style.cssText='height:70%;width:70%';
                      const saver=document.createElement('dialog');
                      panel.attachShadow({mode:'open'}).append(saver,dialog);
                      dialog.append(button);
                      saver.showModal();
                      panel.panel={url_path:'smartqasa-portal'};
                      host.hass=panel.hass={connected:true,user:{id:'test'},connection:{connected:true},
                        auth:{external:{config:{smartqasaView:true,smartqasaViewKiosk:true,
                          smartqasaViewCamera:true,smartqasaViewCameraTalk:true}}}};
                      window.smartqasaPortalSaverV1={status:()=>({version:1,connected:true,active:saver.open})};
                      addEventListener('smartqasa-view-camera-v1', e=>{
                        e.preventDefault();
                        saver.close();
                        dialog.showModal();
                        addEventListener('blur', () => {
                          document.documentElement.dataset.blurred='true';
                          smartqasaViewCameraTalkV1.stop(e.detail.request_id);
                        });
                        document.addEventListener('visibilitychange', () => {
                          if(document.hidden) document.documentElement.dataset.hidden='true';
                        });
                        button.dataset.portalCameraTalk=e.detail.request_id;
                        button.onclick=async ()=>{
                          try {
                            const track=await smartqasaViewCameraTalkV1.start(e.detail.request_id,e.detail.camera);
                            track.onended=()=>{document.title='ended'};
                            const peer=new RTCPeerConnection({iceServers:[]});
                            peer.addTrack(track);
                            const offer=await peer.createOffer();
                            if(track.readyState==='live' && offer.sdp.includes('m=audio')) document.title='live';
                            peer.close();
                          } catch(error){document.title='error '+error.message;}
                        };
                        document.title='ready';
                      });
                      document.title='loaded';
                    </script>
                """.trimIndent(), "text/html", "UTF-8", home.url)
            }
            await("loaded")
            if (locked) {
                runner.runOnMainSync {
                    policy.features = DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK
                    policy.packages = setOf(context.packageName)
                    policy.start()
                }
                SystemClock.sleep(800)
                assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, policy.mode)
            }
            runner.runOnMainSync {
                assertEquals(home.url, browser.url)
                talk.displayed(request)
                browser.evaluateJavascript("window.__viewPortalCameraPopup(" + request.detail() + "," + request.issued + ")") {
                    rang = it == "\"opened\"" && chime.play()
                }
            }
            await("ready")
            SystemClock.sleep(500)
            runner.runOnMainSync { assertTrue("The first alert must chime before any gesture", rang) }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, origin[0] + width / 2f,
                    origin[1] + height / 2f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(runner.uiAutomation.injectInputEvent(event, true)) }
                finally { event.recycle() }
                SystemClock.sleep(80)
            }
            if (granted) {
                await("live")
                runner.runOnMainSync { browser.evaluateJavascript("button.remove()", null) }
                await("ended")
            } else {
                await("error Talk unavailable")
                if (prompt) {
                    SystemClock.sleep(1800)
                    runner.runOnMainSync {
                        browser.evaluateJavascript("document.title=JSON.stringify(document.documentElement.dataset)", null)
                    }
                    SystemClock.sleep(200)
                    runner.runOnMainSync { android.util.Log.i("CameraLab", "Prompt events " + browser.title) }
                }
            }
            if (locked) {
                assertEquals(ActivityManager.LOCK_TASK_MODE_LOCKED, policy.mode)
                assertEquals(setOf(context.packageName), policy.packages)
            }
        } finally {
            if (locked) {
                runner.runOnMainSync { if (policy.mode == ActivityManager.LOCK_TASK_MODE_LOCKED) policy.stop() }
                SystemClock.sleep(500)
                policy.packages = emptySet()
                policy.features = features
            }
            runner.runOnMainSync {
                chime.stop()
                talk.close()
                activity.finishAndRemoveTask()
            }
        }
    }
}
