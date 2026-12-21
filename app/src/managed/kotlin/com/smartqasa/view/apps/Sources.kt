package com.smartqasa.view.apps

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

internal object Sources {
    private const val CDN = "release-assets.githubusercontent.com"
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

    fun link(text: String, previous: HttpUrl? = null): HttpUrl {
        requireApk(text.length in 1..(if (previous == null) 2048 else 8192) &&
            text.all { it in '!'..'~' && it != '\\' }, "blocked")
        val uri = runCatching { URI(text) }.getOrNull() ?: throw Refusal("blocked")
        requireApk(uri.rawUserInfo == null && uri.rawFragment == null &&
            !uri.rawPath.orEmpty().contains(Regex("%(?:25|2[ef]|5c)", RegexOption.IGNORE_CASE)) &&
            uri.rawPath.orEmpty().split('/').none { it == "." || it == ".." }, "blocked")
        val url = if (previous == null) text.toHttpUrlOrNull() else previous.resolve(text)
        if (url == null) throw Refusal("blocked")
        val host = url.host
        val names = host.split('.')
        val release = previous != null && previous.host in setOf("github.com", CDN) && host == CDN
        requireApk(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            host.length <= 253 && names.size >= 2 && names.all { it.matches(label) } &&
            names.last().any { it in 'a'..'z' } && names.last() !in setOf("local", "internal", "localhost", "lan") &&
            (url.query == null || release) && url.fragment == null &&
            if (previous == null) uri.host?.equals(host, true) == true && url.encodedPath.endsWith(".apk", true)
            else host == previous.host || release, "blocked")
        return url
    }

    /** Reject nonpublic routes both at DNS selection and at the connected socket. */
    fun isPublic(address: InetAddress): Boolean {
        val octets = address.address.map { it.toInt() and 255 }
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        if (octets.size == 16) return a in 0x20..0x3f &&
            !(a == 32 && (b == 2 || b == 1 && (c < 2 || c == 13 && octets[3] == 184))) &&
            !(a == 63 && b == 255 && c < 16)
        return a in 1..223 && a !in setOf(10, 127) && !(a == 100 && b in 64..127) &&
            !(a == 169 && b == 254) && !(a == 172 && b in 16..31) &&
            !(a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) && !(a == 203 && b == 0 && c == 113)
    }

    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(240, TimeUnit.SECONDS).connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { addresses ->
                requireApk(addresses.isNotEmpty() && addresses.all(::isPublic), "blocked")
            }
        }).addNetworkInterceptor { chain ->
            val actual = chain.connection()?.socket()?.inetAddress
            requireApk(actual != null && isPublic(actual), "blocked")
            chain.proceed(chain.request())
        }.build()

    suspend fun copy(input: InputStream, file: File, length: Long = -1, progress: suspend (Int) -> Unit = {}) {
        requireApk(length <= MAX_BYTES, "too_large")
        file.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            var last = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                requireApk(total <= MAX_BYTES, "too_large")
                output.write(buffer, 0, n)
                if (length > 0) {
                    val value = (total * 100 / length).toInt().coerceAtMost(100)
                    if (value >= last + 10) {
                        progress(value)
                        last = value
                    }
                }
            }
            requireApk(total > 0 && (length < 0 || length == total))
        }
    }

    suspend fun download(text: String, file: File, progress: suspend (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        var url = link(text)
        for (hop in 0..3) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    requireApk(hop < 3 && response.headers("Location").size == 1, "blocked")
                    url = link(response.header("Location").orEmpty(), url)
                } else {
                    requireApk(response.code == 200, "network")
                    requireApk(response.headers("Content-Encoding").all { it.equals("identity", true) }, "blocked")
                    copy(response.body.byteStream(), file, response.body.contentLength(), progress)
                    return@withContext
                }
            }
        }
        throw Refusal("blocked")
    }
}
