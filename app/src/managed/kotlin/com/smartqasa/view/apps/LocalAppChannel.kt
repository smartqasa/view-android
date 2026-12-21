package com.smartqasa.view.apps

import android.annotation.SuppressLint
import android.content.SharedPreferences
import com.smartqasa.view.connection.LocalAppChallenge
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject

/**
 * Signed app requests on one approved LAN subscription. Events are invitations only.
 * Sign the actual UTF-8 body, never a reserialized JSON object. The fresh request nonce
 * prevents reuse of a reply even if an intermediary repeats the server challenge.
 */
internal class LocalAppChannel(
    private val keys: SharedPreferences,
    private val challenge: LocalAppChallenge,
    installId: String,
) {
    private val random = SecureRandom()
    private val server = publicKey(challenge.homeKey)
    private val prefix = "smartqasa_view/v1:apps:reply:${challenge.nonce}:$installId:"
    private var sequence = 0L

    init {
        requireApk(installId == challenge.device.id && challenge.nonce.matches(Regex("[0-9a-f]{64}")), "denied")
        requireApk(matchesPin(), "denied")
    }

    private fun matchesPin() = keys.getString(challenge.device.id, challenge.homeKey) == challenge.homeKey

    /** A verified first response establishes trust only for this registered installation. */
    @SuppressLint("UseKtx") // Require commit() success before accepting an install or a list.
    fun pin() = synchronized(pinLock) {
        requireApk(matchesPin(), "denied")
        if (!keys.contains(challenge.device.id)) {
            requireApk(keys.edit().putString(challenge.device.id, challenge.homeKey).commit(), "denied")
        }
    }

    class Request(val fields: JSONObject, val digest: String)

    fun request(command: String, fields: JSONObject): Request {
        val body = JSONObject().put("seq", ++sequence)
            .put("nonce", ByteArray(16).also(random::nextBytes).toHexString())
            .put("command", command).put("fields", fields).toString()
        val signature = challenge.device.signAppRequest(challenge.nonce, body)
        return Request(JSONObject().put("body", body).put("signature", signature),
            MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).toHexString())
    }

    /** Check the signed reply before using any URL, inventory request, or OS authorization. */
    fun verify(request: Request, envelope: JSONObject): String {
        val body = envelope.opt("body") as? String ?: throw Refusal("denied")
        val signature = envelope.opt("signature") as? String ?: throw Refusal("denied")
        requireApk(envelope.length() == 2 && body.length <= 16_384 && signature.length <= 100, "denied")
        val valid = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(server)
                update((prefix + request.digest + ":" + body).toByteArray())
                verify(Base64.getDecoder().decode(signature))
            }
        }.getOrDefault(false)
        requireApk(valid && matchesPin(), "denied")
        return body
    }

    companion object {
        private val pinLock = Any()

        private fun publicKey(encoded: String): ECPublicKey {
            requireApk(encoded.length in 1..256, "denied")
            val bytes = Base64.getDecoder().decode(encoded)
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as ECPublicKey
            val expected = AlgorithmParameters.getInstance("EC").apply {
                init(ECGenParameterSpec("secp256r1"))
            }.getParameterSpec(ECParameterSpec::class.java)
            val params = key.params
            requireApk(params.curve == expected.curve && params.generator == expected.generator &&
                params.order == expected.order && params.cofactor == expected.cofactor &&
                Base64.getEncoder().encodeToString(key.encoded) == encoded, "denied")
            return key
        }
    }
}
