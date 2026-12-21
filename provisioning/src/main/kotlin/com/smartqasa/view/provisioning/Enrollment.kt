package com.smartqasa.view.provisioning

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.BinaryBitmap
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import javax.imageio.ImageIO

internal const val COMPONENT = "com.smartqasa.view/com.smartqasa.view.mobile.ViewAdmin"
internal const val LAB_URL = "http://127.0.0.1:18481/view.apk"
private const val MAX_APK = 128L * 1024 * 1024
private val viewAsset = Regex(
    """/smartqasa/view-android/releases/download/v[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?/[A-Za-z0-9_.-]+\.apk"""
)

internal fun checksum(input: InputStream): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        size += count
        require(size <= MAX_APK) { "Unexpectedly large APK." }
        hash.update(buffer, 0, count)
    }
    require(size > 0) { "Empty APK." }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(hash.digest())
}

internal fun releaseUri(value: String): URI {
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && value.length <= 512 && uri.scheme == "https" && uri.host != null &&
        uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
        uri.rawPath.matches(Regex("/[A-Za-z0-9._~/-]+")) && uri.normalize() == uri &&
        uri.port in -1..65535 && uri.port != 0) {
        "Use a versioned HTTPS download URL without credentials, query parameters or fragments."
    }
    if (uri.host.equals("github.com", ignoreCase = true)) {
        require(uri.port == -1 && viewAsset.matches(uri.rawPath)) {
            "Use a tagged View Managed APK release URL, never a moving latest link."
        }
    }
    require(!uri.host.equals("release-assets.githubusercontent.com", ignoreCase = true)) {
        "Use the tagged GitHub release URL. Temporary asset URLs expire."
    }
    return uri
}

/** GitHub redirects a public tag to a short-lived download. Only the original URL belongs in the QR. */
internal fun githubDownload(source: URI, location: String): URI {
    val target = runCatching { URI(location) }.getOrNull()
    require(source.host.equals("github.com", ignoreCase = true) && source.port == -1 &&
        viewAsset.matches(source.rawPath) && source.scheme == "https" &&
        source.rawUserInfo == null && source.rawQuery == null && source.rawFragment == null &&
        target != null && target.scheme == "https" && target.port == -1 &&
        target.host == "release-assets.githubusercontent.com" && target.rawUserInfo == null &&
        target.rawFragment == null && target.normalize() == target &&
        target.rawPath.matches(Regex("/github-production-release-asset/[0-9]+/[A-Za-z0-9-]+"))) {
        "Unexpected redirect. Supply a direct HTTPS URL or a tagged View Managed APK on GitHub."
    }
    return target
}

internal fun payload(url: String, digest: String, lab: Boolean): String {
    if (lab) require(url == LAB_URL) else releaseUri(url)
    require(digest.matches(Regex("[A-Za-z0-9_-]{43}")))
    // Keep stock applications (especially the alternate launcher) and all Android disclosures.
    return """{"android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME":"$COMPONENT","android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION":"$url","android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM":"$digest","android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED":true}"""
}

internal fun png(text: String): ByteArray {
    // Some valid QR masks create false finder patterns for camera readers. Try the writer's
    // preferred pattern first, then the eight standard masks. Never skip a full image round trip.
    for (mask in -1..7) {
        val encoded = render(text, mask)
        try {
            if (decode(encoded) == text) return encoded
        } catch (_: ReaderException) {
            continue
        }
    }
    error("QR verification failed for every mask.")
}

private fun render(text: String, mask: Int): ByteArray {
    val hints = mutableMapOf<EncodeHintType, Any>(
        EncodeHintType.MARGIN to 5, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    if (mask >= 0) hints[EncodeHintType.QR_MASK_PATTERN] = mask
    val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 1080, 1080, hints)
    val image = BufferedImage(qr.width, qr.height, BufferedImage.TYPE_BYTE_BINARY)
    for (y in 0 until qr.height) for (x in 0 until qr.width)
        image.setRGB(x, y, if (qr[x, y]) 0xff101010.toInt() else 0xffffffff.toInt())
    val encoded = ByteArrayOutputStream()
    check(ImageIO.write(image, "png", encoded))
    return encoded.toByteArray()
}

internal fun decode(bytes: ByteArray): String {
    val image = ImageIO.read(bytes.inputStream())
    val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
    val source = RGBLuminanceSource(image.width, image.height, pixels)
    return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
}

private fun downloadChecksum(uri: URI): String {
    val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NEVER).build()
    fun fetch(url: URI): HttpResponse<InputStream> {
        val request = HttpRequest.newBuilder(url).GET().timeout(Duration.ofSeconds(60)).build()
        return http.send(request, HttpResponse.BodyHandlers.ofInputStream())
    }
    val first = fetch(uri)
    val result = if (first.statusCode() == 302) {
        first.body().close()
        val target = githubDownload(uri, first.headers().firstValue("Location").orElse(""))
        fetch(target)
    } else first
    return result.body().use {
        require(result.statusCode() == 200) {
            "The APK download returned HTTP ${result.statusCode()}. Check the public asset and its address."
        }
        checksum(it)
    }
}

internal fun requireMatch(local: String, hosted: String) {
    require(local == hosted) { "The hosted APK differs from the selected file. No QR was generated." }
}

fun main(args: Array<String>) {
    val (sdk, path, source, destination, kind) = args
    val lab = kind == "lab"
    val url = if (lab) LAB_URL else releaseUri(source).toASCIIString()
    val apk = File(path)
    require(apk.isFile) { "Select an existing standalone View Managed APK." }
    val digest = apk.inputStream().use(::checksum)
    verifyPackage(File(sdk), apk, lab)
    requireMatch(digest, apk.inputStream().use(::checksum))
    if (!lab) requireMatch(digest, downloadChecksum(URI(url)))
    val qr = png(payload(url, digest, lab))
    val folder = File(destination).apply { mkdirs() }
    val stem = if (lab) "View-Emulator-Only" else "View-Enrollment-${digest.take(12)}"
    val code = folder.resolve("$stem.png")
    val card = folder.resolve("$stem.html")
    code.writeBytes(qr)
    card.writeText(installerCard(lab, URI(url).host, digest, qr))
    println("Verified View QR\n$code\n$card")
}
