package com.smartqasa.view.updates

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

internal data class Release(val name: String, val code: Int, val bytes: Long, val sha256: String) {
    val url get() = "https://github.com/smartqasa/view-android/releases/download/v$name/View-Android-$name.apk"
}

/** A channel points to an immutable version, never to an arbitrary download URL. */
internal object Channels {
    const val INDEX = "https://raw.githubusercontent.com/smartqasa/view-android/main/updates/channels.json"
    private val version = Regex("""(0|[1-9]\d{0,5})\.(0|[1-9]\d{0,5})\.(0|[1-9]\d{0,5})""")
    private val preview = Regex(version.pattern + """-beta\.[1-9]\d{0,5}""")
    private val digest = Regex("[a-f0-9]{64}")
    private val asset = Regex("/github-production-release-asset/1504599577/[a-zA-Z0-9-]+")

    fun select(body: String, beta: Boolean): Release? {
        val index = JSONObject(body)
        require(index.get("schema") == 1 && index.has("stable") && index.has("beta"))
        fun entry(key: String, pattern: Regex): Release? {
            if (index.isNull(key)) return null
            val item = index.getJSONObject(key)
            require(item.keys().asSequence().toSet() == setOf("name", "code", "bytes", "sha256"))
            val release = Release(item.getString("name"), item.get("code") as Int,
                (item.get("bytes") as Int).toLong(), item.getString("sha256"))
            require(pattern.matches(release.name) && release.code in 1..2_100_000_000 &&
                release.bytes in 1..104_857_600 && digest.matches(release.sha256))
            return release
        }
        val stable = entry("stable", version)
        if (!beta) return stable
        val next = entry("beta", preview)
        require(next == null || next.code != stable?.code)
        return listOfNotNull(stable, next).maxByOrNull { it.code }
    }

    fun permittedAsset(url: String): Boolean {
        val location = url.toHttpUrl()
        return location.isHttps && location.host == "release-assets.githubusercontent.com" &&
            location.port == 443 && location.username.isEmpty() && location.password.isEmpty() &&
            location.fragment == null && asset.matches(location.encodedPath)
    }
}

internal fun copyVerified(input: InputStream, output: OutputStream, release: Release, progress: (Int) -> Unit) {
    val buffer = ByteArray(65536)
    val hash = MessageDigest.getInstance("SHA-256")
    var count = 0L
    var last = -1
    while (true) {
        val n = input.read(buffer)
        if (n == -1) break
        count += n
        require(count <= release.bytes)
        hash.update(buffer, 0, n)
        output.write(buffer, 0, n)
        val step = (count * 10 / release.bytes).toInt()
        if (step != last) {
            progress(step * 10)
            last = step
        }
    }
    require(count == release.bytes && hash.digest().joinToString("") { "%02x".format(it) } == release.sha256)
}

internal interface ReleaseSource {
    fun latest(beta: Boolean): Release?
    fun download(release: Release, file: File, progress: (Int) -> Unit)
}

/** No HA credentials, WebView cookies, insecure fallback or automatic redirection. */
internal object GitHub : ReleaseSource {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(120, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    private fun get(url: String): Response =
        http.newCall(Request.Builder().url(url).header("Accept-Encoding", "identity").build()).execute()

    override fun latest(beta: Boolean) = get(Channels.INDEX).use { response ->
        if (response.code != 200) throw IOException()
        val input = response.body.source()
        require(!input.request(16385))
        Channels.select(input.readUtf8(), beta)
    }

    override fun download(release: Release, file: File, progress: (Int) -> Unit) {
        val location = get(release.url).use { redirect ->
            if (redirect.code != 302) throw IOException()
            requireNotNull(redirect.header("Location")).also { require(Channels.permittedAsset(it)) }
        }
        get(location).use { response ->
            if (response.code != 200) throw IOException()
            require(response.body.contentLength() in listOf(-1L, release.bytes))
            file.outputStream().use { copyVerified(response.body.byteStream(), it, release, progress) }
        }
    }
}
