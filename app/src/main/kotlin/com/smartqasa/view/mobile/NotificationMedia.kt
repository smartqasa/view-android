package com.smartqasa.view.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Network
import com.smartqasa.view.Configuration
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.connection.HomeRoutes
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.Wire
import com.smartqasa.view.connection.openCredential
import com.smartqasa.view.core.Dashboard
import java.net.URI
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.Request

/** A missing, stale or oversized attachment leaves the original text notification intact. */
internal object NotificationMedia {
    private const val MAX_BYTES = 10L * 1024 * 1024
    private val slots = Semaphore(2)
    private val proxy = Regex("/api/(camera_proxy/camera|image_proxy/image)\\.[a-z0-9_]+")
    private val disguisedPath = Regex("%(25|2f|5c)", RegexOption.IGNORE_CASE)
    private val formats = setOf("image/jpeg", "image/png", "image/gif", "image/webp")

    internal fun resolve(site: Dashboard, path: String): Dashboard? {
        if (path.length !in 1..2048 || path != path.trim() || path.startsWith("//")) return null
        val url = Dashboard.parse(if (path.startsWith('/')) site.origin + path else path) ?: return null
        if (url.origin != site.origin) return null
        val uri = URI(url.url)
        val route = uri.path
        if (uri.rawFragment != null || disguisedPath.containsMatchIn(uri.rawPath) ||
            route.any { it.isISOControl() || it == '\\' } ||
            route.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." }) return null
        return url.takeIf { uri.rawPath.startsWith("/local/") || uri.rawPath.startsWith("/media/") ||
            proxy.matches(uri.rawPath) }
    }

    suspend fun image(context: Context, home: Configuration, path: String): Bitmap? {
        if (!home.deliveryEnabled || !slots.tryAcquire()) return null
        try {
            return withContext(Dispatchers.IO) {
                val routes = HomeRoutes(context, backgroundLocation = true)
                val network = routes.activeNetwork ?: return@withContext null
                val site = routes.resolve(home, push = true) ?: return@withContext null
                val options = AlertOptions(context)
                val store = SettingsStore(context)
                val session = Session.guarded(home, site) {
                    ensureActive()
                    check(network == routes.activeNetwork && store.read()?.sameDelivery(home) == true)
                    check(options.enabled(home, "messages") && options.enabled(home, "images") && options.permitted())
                    routes.check(home, site, push = true)
                }
                fetch(session, path, network) {
                    session.api.refresh(home.openCredential()).getString("access_token")
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return null
        } finally {
            slots.release()
        }
    }

    internal fun fetch(session: Session, path: String, network: Network?, token: () -> String): Bitmap? {
        val url = resolve(session.site, path) ?: return null
        session.checkRoute()
        val request = Request.Builder().url(url.url).header("Accept", formats.joinToString(", "))
        // HA serves /local/ without authentication. Never send a bearer token to public files.
        if (!url.path.startsWith("/local/")) request.header("Authorization", "Bearer ${token()}")
        session.checkRoute()
        val client = Wire.client.newBuilder().callTimeout(10, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                session.checkRoute()
                chain.proceed(chain.request())
            }
        if (network != null) {
            client.socketFactory(network.socketFactory).dns(object : Dns {
                override fun lookup(hostname: String) = network.getAllByName(hostname).toList()
            })
        }
        return client.build().newCall(request.build()).execute().use { response ->
            if (response.code != 200 || response.body.contentLength() > MAX_BYTES) return null
            val source = response.body.source()
            if (source.request(MAX_BYTES + 1)) return null
            session.checkRoute()
            val bytes = source.readByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outMimeType !in formats || bounds.outWidth !in 1..16384 ||
                bounds.outHeight !in 1..16384 || bounds.outWidth.toLong() * bounds.outHeight > 64_000_000) return null
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            while (maxOf(bounds.outWidth, bounds.outHeight) > options.inSampleSize * 1024)
                options.inSampleSize *= 2
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            session.checkRoute()
            bitmap
        }
    }
}
