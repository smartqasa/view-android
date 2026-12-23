package com.smartqasa.view.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.smartqasa.view.BuildConfig
import java.io.File

internal fun matchesInstalled(release: Release, packageName: String?, version: String?, code: Long,
    installedSigner: ByteArray?, candidateSigner: ByteArray?): Boolean =
    packageName == BuildConfig.APPLICATION_ID && code == release.code.toLong() &&
        code > BuildConfig.VERSION_CODE && version == release.name &&
        installedSigner != null && installedSigner.isNotEmpty() && installedSigner.contentEquals(candidateSigner)

@Suppress("DEPRECATION")
@RequiresApi(Build.VERSION_CODES.Q)
internal fun PackageManager.updateArchive(file: File): PackageInfo {
    // Android 10 only collects archive certificates when GET_SIGNATURES is set.
    // Always compare the current signer from SigningInfo, never the legacy history.
    val collect = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) PackageManager.GET_SIGNATURES else 0
    return requireNotNull(getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES or collect))
}

@RequiresApi(Build.VERSION_CODES.Q)
internal class Installer(private val app: Context, private val log: UpdateLog) {
    @Suppress("DEPRECATION")
    private fun verify(release: Release, file: File) {
        val packages = app.packageManager
        val installed = packages.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val apk = packages.updateArchive(file)
        fun PackageInfo.signer() = signingInfo?.apkContentsSigners?.singleOrNull()?.toByteArray()
        require(matchesInstalled(release, apk.packageName, apk.versionName, apk.longVersionCode,
            installed.signer(), apk.signer()))
    }

    fun install(release: Release, file: File, authorized: () -> Boolean) {
        verify(release, file)
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(release.bytes)
            // Android 10 and 11 use Device Owner authority directly.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, release.bytes).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // The system fills the result extras. Pin the receiver and the session before commit.
                val result = Intent(app, InstallResult::class.java).setAction(InstallResult.action(id))
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(app, id, result,
                    mutable or PendingIntent.FLAG_UPDATE_CURRENT)
                check(authorized())
                log.commit(id, release)
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            log.failSession(id, "Installation failed")
            throw e
        }
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val log = UpdateLog(context)
        if (id < 0 || intent.action != action(id) || log.pending != id) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        // Only MY_PACKAGE_REPLACED or the next startup with the expected build confirms success.
        if (status == PackageInstaller.STATUS_SUCCESS) return
        val message = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> "Android requires approval"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Blocked by Android"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Free up storage and try again"
            else -> "Installation failed"
        }
        log.failSession(id, message)
        // Never launch an approval intent over a locked display.
        runCatching { context.packageManager.packageInstaller.abandonSession(id) }
    }

    internal companion object {
        fun action(id: Int) = "com.smartqasa.view.UPDATE_RESULT.$id"
    }
}
