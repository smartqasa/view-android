package com.smartqasa.view.mobile

import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.PowerManager
import android.view.View
import android.webkit.WebView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import com.smartqasa.view.R
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Render only the dashboard WebView into memory. Never capture a window or Android's display. */
internal class DashboardCapture(
    private val activity: AppCompatActivity,
    private val current: () -> WebView?,
) {
    private var generation = 0L
    fun invalidate() { generation++ }

    data class Target(val view: WebView, val url: String, val width: Int, val height: Int, val generation: Long)

    fun visible(): Target? {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed ||
            activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !activity.getSystemService(PowerManager::class.java).isInteractive) return null
        val web = current() ?: return null
        val address = web.url ?: return null
        if (!web.isAttachedToWindow || !web.isShown || web.windowVisibility != View.VISIBLE ||
            !web.hasWindowFocus() || web.width <= 0 || web.height <= 0 || web.progress != 100 ||
            web.onCheckIsTextEditor()) return null
        val area = Rect()
        if (!web.getLocalVisibleRect(area) || area != Rect(0, 0, web.width, web.height)) return null
        return Target(web, address, web.width, web.height, generation)
    }

    // Only a boolean leaves the renderer. Require an authenticated, connected HA dashboard.
    // Walk visible light/open shadow DOM, declining other panels, dialogs and sensitive inputs.
    private suspend fun WebView.dashboardReady(): Boolean = suspendCancellableCoroutine { result ->
        evaluateJavascript(CHECK) { if (result.isActive) result.resume(it == "true") }
    }

    suspend fun render(target: Target, allowed: () -> Boolean): ByteArray? {
        fun ready() = allowed() && target == visible()
        val web = target.view
        if (!ready() || !web.dashboardReady() || !ready()) return null
        val scale = (CaptureRequest.MAX_EDGE.toFloat() / maxOf(target.width, target.height)).coerceAtMost(1f)
        val frame = createBitmap((target.width * scale).roundToInt().coerceAtLeast(1),
            (target.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            canvas.scale(scale, scale)
            web.draw(canvas)
            if (!ready()) return null
            val jpeg = withContext(Dispatchers.Default) {
                val stream = ByteArrayOutputStream()
                for (quality in intArrayOf(85, 68, 48)) {
                    stream.reset()
                    if (frame.compress(Bitmap.CompressFormat.JPEG, quality, stream) &&
                        stream.size() in 1..CaptureRequest.MAX_BYTES) return@withContext stream.toByteArray()
                }
                null
            } ?: return null
            return jpeg.takeIf { ready() && web.dashboardReady() && ready() }
        } finally {
            frame.recycle()
        }
    }

    fun sent() = Toast.makeText(activity, R.string.capture_sent, Toast.LENGTH_SHORT).show()

    private companion object {
        const val CHECK = """(() => {
          const hass = document.querySelector('home-assistant')?.hass;
          if (window !== window.top || document.visibilityState !== 'visible' ||
              !hass?.connected || !hass.user || hass.connection?.connected === false ||
              /^\/(auth|api|config|onboarding|profile|admin|developer-tools)(\/|$)/i.test(location.pathname))
            return false;
          // Portal runs in a standalone HA panel. Verify its active
          // session again before and after rendering, including in Community.
          const portal = location.pathname.split('/')[1] === 'smartqasa-portal';
          if (portal) {
            const app = hass.auth?.external?.config;
            if (app?.smartqasaView !== true || app.smartqasaViewKiosk !== true ||
                !hass.user.id || !hass.connection) return false;
            try {
              const state = window.smartqasaPortalSaverV1?.status?.();
              if (state?.version !== 1 || state.connected !== true || state.active !== false) return false;
            } catch (_) { return false; }
          }
          const panel = portal ? 'smartqasa-portal' : 'hui-root, hui-view, ha-panel-home, ha-panel-lovelace';
          const inspect = panel + ', ha-dialog, ha-more-info-dialog, ha-drawer[open], dialog[open], [role=dialog], [aria-modal=true], [role=menu], input, textarea, iframe, [contenteditable=true]';
          const trees = [document];
          let dashboard = false, count = 0;
          while (trees.length) {
            const tree = trees.pop();
            if (tree.activeElement?.isContentEditable) return false;
            for (const el of tree.querySelectorAll('*')) {
              if (++count > 20000) return false;
              if (el.shadowRoot) trees.push(el.shadowRoot);
              if (!el.matches(inspect)) continue;
              const r = el.getBoundingClientRect();
              if (!r.width || !r.height || r.bottom <= 0 || r.right <= 0 ||
                  r.x >= innerWidth || r.y >= innerHeight || getComputedStyle(el).visibility === 'hidden') continue;
              if (el.matches(panel)) {
                if (portal && (el.panel?.url_path !== 'smartqasa-portal' || el.hass?.connection !== hass.connection ||
                    el.hass.user?.id !== hass.user.id)) return false;
                dashboard = true;
              }
              else if (!el.matches('input[type=range], input[type=checkbox], input[type=radio]')) return false;
            }
          }
          return dashboard;
        })()"""
    }
}
