package com.smartqasa.view.apps

import org.json.JSONObject

internal class Refusal(val reason: String) : java.io.IOException(reason)

internal fun requireApk(valid: Boolean, reason: String = "invalid") {
    if (!valid) throw Refusal(reason)
}

internal const val MAX_BYTES = 200L * 1024 * 1024

internal data class Artifact(
    val app: String, val version: String, val code: Long, val signer: String,
    val digest: String, val size: Long,
) {
    init {
        checkIdentity(app, version, code, signer)
        requireApk(size in 1..MAX_BYTES && digest.matches(HEX))
    }

    fun fields() = JSONObject().put("package_name", app).put("version_name", version)
        .put("version_code", code).put("signer_sha256", signer).put("sha256", digest).put("size", size)

    fun checkExisting(existingSigner: String, existingCode: Long) {
        requireApk(signer == existingSigner, "mismatch")
        requireApk(code > existingCode, "downgrade")
    }

    companion object {
        private val HEX = Regex("[0-9a-f]{64}")
        fun checkIdentity(app: String, version: String, code: Long, signer: String) {
            requireApk(app.length <= 255 && app.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")))
            requireApk(app != "android" && !app.startsWith("android.") && !app.startsWith("com.android.") &&
                !app.startsWith("com.google.android.") && app != "com.smartqasa.view" &&
                !app.startsWith("com.smartqasa.view."), "blocked")
            requireApk(code in 1..9007199254740991L && signer.matches(HEX))
            requireApk(version.isNotBlank() && version.length <= 120 && version.none {
                it.isISOControl() || it.category == CharCategory.FORMAT || it == '\u2028' || it == '\u2029'
            })
        }

        fun parse(data: JSONObject): Artifact {
            fun text(key: String) = data.opt(key) as? String ?: throw Refusal("invalid")
            fun number(key: String) = when (val n = data.opt(key)) {
                is Long -> n
                is Int -> n.toLong()
                else -> throw Refusal("invalid")
            }
            requireApk(data.length() == 6)
            return Artifact(text("package_name"), text("version_name"), number("version_code"),
                text("signer_sha256"), text("sha256"), number("size"))
        }
    }
}
