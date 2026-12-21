package com.smartqasa.view.apps

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.smartqasa.view.Configuration
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.mobile.DeliveryExtension
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** One signed foreground subscription. Invitations and all responses die with this object. */
@RequiresApi(31)
private class AppSession(
    private val scope: CoroutineScope, private val context: Context, private val protocol: ViewProtocol,
    private val session: Session, private val read: () -> Configuration, private val interactive: () -> Boolean,
    private val local: LocalAppChannel?,
) : DeliveryExtension {
    private val requests = Mutex()
    private val pending = mutableMapOf<Int, CompletableDeferred<JSONObject>>()
    private val seen = linkedSetOf<String>()
    private val work = PackageWork(context)
    private var currentJob: Job? = null
    private var requestId: String? = null
    private var closed = false
    private val removal = protocol.offered("managed_app_removal")
    private var selection: AppSelection? = null
    private var expiry: Job? = null
    private fun forget() {
        expiry?.cancel()
        expiry = null
        selection = null
    }
    private var ready = false
    private var renewed = 0L
    private val lease = scope.launch(start = CoroutineStart.LAZY) {
        try {
            while (isActive && allowed()) {
                call("apk_state", JSONObject().put("enabled", true), empty = true)
                if (!ready) local?.pin()
                if (removal) call("apk_removal_state", JSONObject().put("enabled", true), empty = true)
                renewed = SystemClock.elapsedRealtime()
                ready = true
                delay(240_000)
            }
        } catch (e: Exception) {
            // A rejected local extension must not interrupt ordinary controls on the socket.
            if (local == null || e is CancellationException) throw e
        } finally {
            close()
        }
    }

    // A connection change can close the lease synchronously before its first send.
    init { lease.start() }

    private fun allowed() = !closed && scope.isActive && owner(context) &&
        runCatching {
            session.checkRoute()
            val home = read()
            home.manageApps && home.registered && home.sameDelivery(session.config) &&
                (!session.site.usesHttp || local != null && home.localApps)
        }.getOrDefault(false)

    private fun active(id: String) = ready && requestId == id && currentJob?.isActive == true &&
        SystemClock.elapsedRealtime() - renewed < 420_000 && interactive() && allowed()

    private suspend fun call(command: String, fields: JSONObject, empty: Boolean = false): JSONObject =
        requests.withLock { exchange(command, fields, empty) }

    private suspend fun exchange(command: String, fields: JSONObject, empty: Boolean): JSONObject {
        currentCoroutineContext().ensureActive()
        requireApk(allowed(), "denied")
        val signed = local?.let { withContext(Dispatchers.IO) { it.request(command, fields) } }
        requireApk(allowed(), "denied")
        val index = if (signed != null) protocol.send("apk_local", signed.fields) else protocol.send(command, fields)
        val ack = CompletableDeferred<JSONObject>()
        pending[index] = ack
        val response = try { withTimeout(12_000) { ack.await() } } finally { pending.remove(index) }
        requireApk(response.opt("success") == true && allowed(), "denied")
        if (local != null) {
            val envelope = response.optJSONObject("result") ?: throw Refusal("denied")
            val body = local.verify(checkNotNull(signed), envelope)
            if (!empty) return JSONObject(body)
            requireApk(body == "null", "denied")
            return JSONObject()
        }
        if (empty) {
            requireApk(response.isNull("result"))
            return JSONObject()
        }
        return response.optJSONObject("result") ?: throw Refusal("invalid")
    }

    override fun result(id: Int, packet: JSONObject) = pending.remove(id)?.complete(packet) == true

    override fun event(event: JSONObject): Boolean {
        val kind = event.opt("kind")
        val removing = removal && (kind == "managed_app_removal" || kind == "managed_app_removal_cancel")
        if (!removing && kind != "managed_apk" && kind != "managed_apk_cancel") return false
        val channel = if (removing) "apk_removal" else "apk"
        val id = event.opt("request_id") as? String ?: return true
        if (event.length() != 2 || !id.matches(Regex("[0-9a-f]{32}"))) return true
        if (kind == "managed_apk_cancel" || kind == "managed_app_removal_cancel") {
            if (selection?.id == id) forget()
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
                    call(channel + "_claim", request(id))
                }
                if (removing) remove(id, claim) else {
                    forget()
                    execute(id, claim)
                }
            } catch (_: TimeoutCancellationException) {
                fail(channel, id, "timeout")
            } catch (e: CancellationException) { throw e }
            catch (failure: Refusal) { fail(channel, id, failure.reason) }
            catch (_: java.io.IOException) { fail(channel, id, "network") }
            catch (_: Exception) { fail(channel, id, "installer") }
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

    private suspend fun fail(channel: String, id: String, code: String) {
        if (channel == "apk_removal" && id == requestId) forget()
        if (allowed() && id == requestId) runCatching {
            call(channel + "_result", request(id).put("stage", "failed").put("error", code), empty = true)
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

    private suspend fun remove(id: String, claim: JSONObject) {
        val until = SystemClock.elapsedRealtime() + 30_000L
        fun live() = active(id) && SystemClock.elapsedRealtime() < until
        requireApk(removal && live(), "denied")
        when (claim.opt("operation")) {
            "list" -> {
                forget()
                requireApk(claim.length() == 2)
                val handler = claim.opt("handler_id") as? Int ?: throw Refusal("invalid")
                val items = withContext(Dispatchers.IO) { work.list() }
                val list = AppSelection(id, items, SystemClock.elapsedRealtime())
                requireApk(live(), "denied")
                val frame = list.frame(handler)
                val fields = request(id).put("stage", "listed")
                if (local != null) {
                    // The frame begins with a handler byte and a 32-byte request ID.
                    val hash = MessageDigest.getInstance("SHA-256").run {
                        update(frame, 33, frame.size - 33)
                        digest().toHexString()
                    }
                    fields.put("list_sha256", hash)
                }
                protocol.wire.binary(frame)
                selection = list
                expiry = scope.launch { delay(120_000L); if (selection === list) forget() }
                try {
                    call("apk_removal_result", fields, empty = true)
                } catch (error: Exception) {
                    if (selection === list) forget()
                    throw error
                }
            }
            "uninstall" -> {
                requireApk(claim.length() == 3)
                val listId = claim.opt("list_id") as? String ?: throw Refusal("invalid")
                val key = claim.opt("item_id") as? String ?: throw Refusal("invalid")
                val list = selection ?: throw Refusal("denied")
                val item = list.resolve(listId, key, SystemClock.elapsedRealtime())
                fun selected() = live() && selection === list &&
                    list.resolve(listId, key, SystemClock.elapsedRealtime()) == item
                try {
                    work.remove(item, ::selected) {
                        val result = call("apk_removal_commit",
                            request(id).put("list_id", listId).put("item_id", key))
                        requireApk(result.length() == 1 && result.opt("authorized") == true, "denied")
                    }
                } finally { if (selection === list) forget() }
                call("apk_removal_result", request(id).put("stage", "uninstalled"), empty = true)
            }
            else -> throw Refusal("invalid")
        }
    }

    override fun close() {
        if (closed) return
        // Closing the subscription withdraws the LAN lease. Never send a plain command on HTTP.
        if (ready && local == null) runCatching { protocol.send("apk_state", JSONObject().put("enabled", false)) }
        if (ready && local == null && removal) runCatching { protocol.send("apk_removal_state", JSONObject().put("enabled", false)) }
        forget()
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
            !session.config.manageApps || !read().sameDelivery(session.config)) return null
        val local = if (session.site.usesHttp) {
            if (!session.config.localApps) return null
            val challenge = protocol.localAppChallenge ?: return null
            val id = session.config.installId ?: return null
            runCatching {
                LocalAppChannel(context.getSharedPreferences("app_home_keys", Context.MODE_PRIVATE), challenge, id)
            }.getOrNull() ?: return null
        } else null
        return AppSession(scope, context, protocol, session, read, interactive, local)
    }
}
