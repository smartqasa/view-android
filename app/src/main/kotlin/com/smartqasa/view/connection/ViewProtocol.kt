package com.smartqasa.view.connection

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.smartqasa.view.BuildConfig
import com.smartqasa.view.SettingsStore
import com.smartqasa.view.mobile.AlertOptions
import com.smartqasa.view.mobile.AlertService
import com.smartqasa.view.mobile.CameraPopup
import com.smartqasa.view.mobile.DevicePermissions
import com.smartqasa.view.mobile.LocationSharing
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal const val VIEW_API = "smartqasa_view/v1/"
internal class Registration(val installId: String, val remote: String?)
internal enum class ViewError { REVOKED, AUTHORIZATION, MISSING, REPLACED, UNAVAILABLE, INVALID_REPORT, INVALID }
internal class ViewFailure(val reason: ViewError) : java.io.IOException()

internal fun JSONObject.viewResult(id: Int): JSONObject {
    if (opt("type") != "result" || opt("id") != id) throw ViewFailure(ViewError.INVALID)
    if (opt("success") != true) throw ViewFailure(when (optJSONObject("error")?.optString("code")) {
        "revoked", "not_registered" -> ViewError.REVOKED
        "not_authorized", "unauthorized" -> ViewError.AUTHORIZATION
        "unknown_command" -> ViewError.MISSING
        "unavailable" -> ViewError.UNAVAILABLE
        "invalid_report" -> ViewError.INVALID_REPORT
        else -> ViewError.INVALID
    })
    return optJSONObject("result") ?: JSONObject()
}

private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

/** The key remains in Android Keystore. Only an explicit Register action can create one. */
internal class DeviceIdentity(private val pair: KeyPair) {
    val id = fingerprint(pair.public.encoded)

    private fun sign(content: String) = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(content.toByteArray(Charsets.UTF_8))
        Base64.getEncoder().encodeToString(sign())
    }

    fun signAppRequest(nonce: String, body: String): String {
        require(nonce.matches(Regex("[a-f0-9]{64}")))
        return sign("smartqasa_view/v1:apps:request:$nonce:$id:$body")
    }

    fun proof(nonce: String, enroll: Boolean): JSONObject {
        require(nonce.matches(Regex("[a-f0-9]{64}")))
        val purpose = if (enroll) "enroll" else "open"
        return JSONObject().put("public_key", Base64.getEncoder().encodeToString(pair.public.encoded))
            .put("signature", sign("smartqasa_view/v1:$nonce:$purpose")).put("enroll", enroll)
    }

    companion object {
        private const val STORE = "AndroidKeyStore"
        @Synchronized
        fun load(context: Context, home: String, expected: String?): DeviceIdentity {
            val alias = "view.install." + fingerprint(home.toByteArray(Charsets.UTF_8))
            val keys = KeyStore.getInstance(STORE).apply { load(null) }
            val entry = keys.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
            if (entry != null) {
                val identity = DeviceIdentity(KeyPair(entry.certificate.publicKey, entry.privateKey))
                if (!SettingsStore(context).revoked(identity.id)) {
                    if (expected != null && identity.id != expected) throw ViewFailure(ViewError.REVOKED)
                    return identity
                }
            }
            if (expected != null) throw ViewFailure(ViewError.REVOKED)
            // Only replace a revoked identity. A lost enrollment response reuses the existing key.
            if (entry != null) keys.deleteEntry(alias)
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build()
            return DeviceIdentity(KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
                .apply { initialize(spec) }.generateKeyPair())
        }
    }
}

internal class LocalAppChallenge(val device: DeviceIdentity, val nonce: String, val homeKey: String)

/** One authenticated socket, one device, one sequence. Only setup can enroll a device. */
internal class ViewProtocol(val wire: ChannelIO) {
    private var sequence = 0
    var supportsPermissions = false
        private set
    var supportsNotificationCommands = false
        private set
    var supportsCameraPopup = false
        private set
    var supportsBatteryRetention = false
        private set
    var supportsSensorUpdates = false
        private set
    var supportsNfcTags = false
        private set
    var supportsAndroidAuto = false
        private set
    private var canWithdrawOnLocation = false
    var supportsProtection = false
        private set
    private var negotiated: Set<String> = emptySet()
    fun offered(feature: String) = supportsPermissions && subscription > 0 && feature in negotiated
    var localAppChallenge: LocalAppChallenge? = null
        private set

    var subscription = 0
        private set
    var deviceId: String? = null
        private set

    fun send(command: String, fields: JSONObject = JSONObject()): Int {
        val id = ++sequence
        wire.send(fields.put("id", id).put("type", VIEW_API + command))
        return id
    }

    private suspend fun request(command: String, fields: JSONObject = JSONObject()): JSONObject {
        val id = send(command, fields)
        return withTimeoutOrNull(12_000) { wire.read().viewResult(id) } ?: throw ViewFailure(ViewError.UNAVAILABLE)
    }

    private fun JSONObject.advertises(feature: String): Boolean {
        val list = optJSONArray("features") ?: return false
        return (0 until list.length()).any { list.opt(it) == feature }
    }

    suspend fun open(identity: DeviceIdentity, subscribe: Boolean, name: String? = null,
        cameraPopup: Boolean = false, notificationCommands: Boolean = true,
        permissions: (() -> DevicePermissions)? = null) {
        check(sequence == 0)
        val challenge = request("challenge")
        val nonce = challenge.opt("nonce") as? String ?: throw ViewFailure(ViewError.INVALID)
        val fields = withContext(Dispatchers.IO) { identity.proof(nonce, name != null) }
            .put("subscribe", subscribe)
        val negotiate = subscribe && challenge.advertises("device_permissions")
        if (negotiate && name == null && cameraPopup && com.smartqasa.view.Product.kiosk &&
            challenge.advertises(CameraPopup.FEATURE)) fields.put(CameraPopup.FEATURE, true)
        if (negotiate && name == null && challenge.advertises("notifications_v1")) {
            fields.put("notifications_v1", true)
            if (challenge.advertises("notifications_v2")) {
                fields.put("notifications_v2", true)
                if (notificationCommands && challenge.advertises("notification_commands_v1"))
                    fields.put("notification_commands_v1", true)
            }
        }
        if (subscribe && name == null && !com.smartqasa.view.Product.kiosk && challenge.advertises("phone_sensors_v2"))
            fields.put("phone_sensors_v2", true)
        if (negotiate) fields.put("permissions", (permissions?.invoke() ?: DevicePermissions()).fields())
        if (name != null) {
            require(name.isNotBlank() && name.length <= 80)
            fun String?.deviceField() = this?.trim()?.take(80).orEmpty().ifBlank { "Unknown" }
            fields.put("name", name).put("manufacturer", Build.MANUFACTURER.deviceField())
                .put("model", Build.MODEL.deviceField()).put("platform", "Android")
                .put("os_version", Build.VERSION.RELEASE.deviceField())
        }
        // Older homes accept app_version only during enrollment. Check each socket's challenge.
        if (name != null || challenge.advertises("installed_app_version")) {
            fields.put("app_version", BuildConfig.VERSION_NAME)
        }
        val result = request("open", fields)
        if (result.opt("install_id") != identity.id) throw ViewFailure(ViewError.AUTHORIZATION)
        // Only the authenticated response for this registration can provide room context.
        deviceId = (result.opt("device_id") as? String)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        supportsBatteryRetention = challenge.advertises("retain_battery")
        supportsSensorUpdates = name == null && challenge.advertises("sensor_updates_v1")
        supportsNfcTags = name == null && !subscribe && challenge.advertises("nfc_tags_v1")
        supportsAndroidAuto = name == null && !subscribe && !com.smartqasa.view.Product.kiosk &&
            challenge.advertises("android_auto_v1")
        canWithdrawOnLocation = !subscribe && name == null &&
            (supportsBatteryRetention || challenge.advertises("device_permissions"))
        if (subscribe) {
            subscription = sequence
            challenge.optJSONArray("features")?.let { array ->
                negotiated = (0 until minOf(array.length(), 64)).mapNotNull { array.opt(it) as? String }.toSet()
            }
            supportsProtection = result.advertises("kiosk_protection")
            supportsPermissions = negotiate && result.advertises("device_permissions")
            if (negotiate && !supportsPermissions) throw ViewFailure(ViewError.INVALID)
            supportsNotificationCommands = supportsPermissions && fields.has("notification_commands_v1")
            supportsCameraPopup = supportsPermissions && fields.has(CameraPopup.FEATURE)
            if (offered("managed_apps_lan_v1")) {
                (challenge.opt("apps_key") as? String)?.let {
                    localAppChallenge = LocalAppChallenge(identity, nonce, it)
                }
            }
        }
    }

    suspend fun report(fields: JSONObject) {
        check(sequence >= 2 && subscription == 0)
        request("report", fields)
    }

    // An already-authorized location update may be the first contact after an offline opt-out.
    // Never retain battery or advertise permissions from this independent socket.
    suspend fun reportLocation(location: JSONObject, sharingStatus: Boolean) {
        val fields = JSONObject().put("location", location)
        if (!sharingStatus && canWithdrawOnLocation) fields.put("status", JSONObject.NULL)
        report(fields)
    }

    suspend fun suggestedLink(): String? {
        check(subscription == 0)
        val id = ++sequence
        wire.send(JSONObject().put("id", id).put("type", "network/url"))
        val packet = withTimeoutOrNull(4_000) { wire.read() } ?: return null
        if (packet.opt("type") != "result" || packet.opt("id") != id || packet.opt("success") != true) return null
        return serverCloudOrigin(packet.optJSONObject("result")?.opt("cloud") as? String)
    }
}

internal suspend fun Session.enroll(context: Context, origin: String, name: String, access: String? = null): Registration {
    checkRoute()
    val key = DeviceIdentity.load(context, origin, expected = null)
    try {
        return connected(access) { wire ->
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe = false, name = name)
            val link = if (site.local) protocol.suggestedLink() else null
            checkRoute()
            Registration(key.id, link)
        }
    } catch (e: ViewFailure) {
        if (e.reason == ViewError.REVOKED) SettingsStore(context).revoke(key.id)
        throw e
    }
}

/** Verify the registered device and its HA account without enrolling or starting delivery. */
internal suspend fun Session.verifySignIn(context: Context, access: String) {
    if (config.installId == null) return
    withDevice(context, access = access) { checkRoute() }
}

internal suspend fun <T> Session.withDevice(
    context: Context, subscribe: Boolean = false, permissions: (() -> DevicePermissions)? = null,
    access: String? = null,
    cameraPopup: Boolean = false, notificationCommands: Boolean = true,
    action: suspend (ViewProtocol) -> T,
): T {
    val store = SettingsStore(context)
    val id = config.installId ?: throw ViewFailure(ViewError.REVOKED)
    checkRoute()
    try {
        val key = withContext(Dispatchers.IO) { DeviceIdentity.load(context, config.dashboard.origin, id) }
        return connected(access) { wire ->
            val protocol = ViewProtocol(wire)
            protocol.open(key, subscribe, cameraPopup = cameraPopup,
                notificationCommands = notificationCommands, permissions = permissions)
            store.issue(id, null)
            action(protocol)
        }
    } catch (e: ViewFailure) {
        when (e.reason) {
            ViewError.REVOKED -> {
                val active = store.read()?.installId == id
                store.revoke(id)
                // Revocation notifies the Activity, which may cancel this worker immediately.
                if (active) withContext(NonCancellable + Dispatchers.Main.immediate) {
                    store.read()?.takeIf { it.installId == null && it.dashboard.origin == config.dashboard.origin }?.let {
                        AlertOptions(context).clear()
                        AlertService.sync(context, it)
                        LocationSharing.schedule(context, it)
                    }
                }
            }
            ViewError.MISSING, ViewError.AUTHORIZATION -> store.issue(id, e.reason)
            else -> Unit
        }
        throw e
    }
}
