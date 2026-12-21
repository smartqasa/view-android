package com.smartqasa.view.apps

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.smartqasa.view.Configuration
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.mobile.DeliveryExtension
import kotlinx.coroutines.*
import org.json.JSONObject

/** One signed foreground subscription. Invitations and all responses die with this object. */
@RequiresApi(31)
private class AppSession(
    private val scope: CoroutineScope, private val context: Context, private val protocol: ViewProtocol,
    private val session: Session, private val read: () -> Configuration, private val interactive: () -> Boolean,
) : DeliveryExtension {
    private val pending = mutableMapOf<Int, CompletableDeferred<JSONObject>>()
    private val seen = linkedSetOf<String>()
    private val work = PackageWork(context)
    private var currentJob: Job? = null
    private var requestId: String? = null
    private var closed = false
    private var ready = false
    private var renewed = 0L
    private val lease = scope.launch {
        while (isActive && allowed()) {
            call("apk_state", JSONObject().put("enabled", true), empty = true)
            renewed = SystemClock.elapsedRealtime()
            ready = true
            delay(240_000)
        }
        close()
    }

    private fun allowed() = !closed && scope.isActive && !session.site.usesHttp && owner(context) &&
        runCatching {
            session.checkRoute()
            val home = read()
            home.manageApps && home.registered && home.sameDelivery(session.config)
        }.getOrDefault(false)

    private fun active(id: String) = ready && requestId == id && currentJob?.isActive == true &&
        SystemClock.elapsedRealtime() - renewed < 420_000 && interactive() && allowed()

    private suspend fun call(command: String, fields: JSONObject, empty: Boolean = false): JSONObject {
        currentCoroutineContext().ensureActive()
        requireApk(allowed(), "denied")
        val index = protocol.send(command, fields)
        val ack = CompletableDeferred<JSONObject>()
        pending[index] = ack
        val response = try { withTimeout(12_000) { ack.await() } } finally { pending.remove(index) }
        requireApk(response.opt("success") == true && allowed(), "denied")
        if (empty) {
            requireApk(response.isNull("result"))
            return JSONObject()
        }
        return response.optJSONObject("result") ?: throw Refusal("invalid")
    }

    override fun result(id: Int, packet: JSONObject) = pending.remove(id)?.complete(packet) == true

    override fun event(event: JSONObject): Boolean {
        val kind = event.opt("kind")
        if (kind != "managed_apk" && kind != "managed_apk_cancel") return false
        val id = event.opt("request_id") as? String ?: return true
        if (event.length() != 2 || !id.matches(Regex("[0-9a-f]{32}"))) return true
        if (kind == "managed_apk_cancel") {
            if (id == requestId) currentJob?.cancel()
            return true
        }
        if (!ready || !allowed() || !interactive() || !seen.add(id)) return true
        if (seen.size > 512) seen.remove(seen.first())
        val received = SystemClock.elapsedRealtime()
        val prior = currentJob
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeout(15_000) {
                    prior?.join()
                    requireApk(active(id), "denied")
                }
                val claim = withTimeout(15_000 - (SystemClock.elapsedRealtime() - received)) {
                    call("apk_claim", request(id))
                }
                execute(id, claim)
            } catch (_: TimeoutCancellationException) {
                fail(id, "timeout")
            } catch (e: CancellationException) { throw e }
            catch (failure: Refusal) { fail(id, failure.reason) }
            catch (_: java.io.IOException) { fail(id, "network") }
            catch (_: Exception) { fail(id, "installer") }
            finally {
                if (requestId == id) {
                    requestId = null
                    currentJob = null
                }
            }
        }
        // Inspection can be followed immediately by a fresh, server-authorized installation.
        prior?.cancel()
        requestId = id
        currentJob = job
        job.start()
        return true
    }

    private fun request(id: String) = JSONObject().put("request_id", id)

    private suspend fun fail(id: String, code: String) {
        if (allowed() && id == requestId) runCatching {
            call("apk_result", request(id).put("stage", "failed").put("error", code), empty = true)
        }
    }

    private suspend fun execute(id: String, claim: JSONObject) {
        val url = claim.opt("url") as? String ?: throw Refusal("invalid")
        val expected = when (claim.opt("operation")) {
            "inspect" -> { requireApk(claim.length() == 2); null }
            "install" -> {
                requireApk(claim.length() == 3)
                Artifact.parse(claim.optJSONObject("expected") ?: throw Refusal("invalid"))
            }
            else -> throw Refusal("invalid")
        }
        val until = SystemClock.elapsedRealtime() + 295_000
        fun live() = active(id) && SystemClock.elapsedRealtime() < until
        suspend fun report(stage: String, percent: Int? = null, artifact: Artifact? = null) {
            val fields = request(id).put("stage", stage)
            if (percent != null) fields.put("progress", percent)
            if (artifact != null) fields.put("metadata", artifact.fields())
            call("apk_result", fields, empty = true)
        }
        temporaryApk(context) { file ->
            val info = withTimeout(290_000) {
                requireApk(live(), "denied")
                report("downloading", 0)
                Sources.download(url, file) { percent ->
                    withContext(Dispatchers.Main.immediate) {
                        requireApk(live(), "denied")
                        report("downloading", percent)
                    }
                }
                requireApk(live(), "denied")
                report("verifying")
                withContext(Dispatchers.IO) { work.inspect(file) }
            }
            requireApk(live(), "denied")
            if (expected == null) {
                report("inspected", artifact = info)
            } else {
                requireApk(expected == info, "mismatch")
                work.install(file, expected, ::live) {
                    val reply = call("apk_commit", request(id).put("metadata", expected.fields()))
                    requireApk(reply.length() == 1 && reply.opt("authorized") == true, "denied")
                }
                report("installed", artifact = info)
            }
        }
    }

    override fun close() {
        if (closed) return
        if (ready) runCatching { protocol.send("apk_state", JSONObject().put("enabled", false)) }
        closed = true
        ready = false
        lease.cancel()
        currentJob?.cancel()
        pending.values.toList().forEach { it.cancel() }
        pending.clear()
    }
}

internal object AppDelivery {
    fun attach(scope: CoroutineScope, context: Context, protocol: ViewProtocol, session: Session,
        read: () -> Configuration, interactive: () -> Boolean): DeliveryExtension? {
        if (Build.VERSION.SDK_INT < 31 || !owner(context) || !protocol.offered("managed_apks") ||
            session.site.usesHttp || !session.config.manageApps || !read().sameDelivery(session.config)) return null
        return AppSession(scope, context, protocol, session, read, interactive)
    }
}
