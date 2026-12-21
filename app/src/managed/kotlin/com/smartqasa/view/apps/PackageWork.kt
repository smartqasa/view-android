package com.smartqasa.view.apps

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.*
import android.os.Build
import android.os.UserManager
import androidx.annotation.RequiresApi
import com.smartqasa.view.mobile.ManagedDevice
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

internal fun owner(context: Context) = Build.VERSION.SDK_INT >= 31 && ManagedDevice(context).isOwner()

/** No URI grants or package bytes leave the process except through the Android installer. */
@RequiresApi(31)
internal class PackageWork(private val context: Context) {
    private val packages = context.packageManager
    private val policy = context.getSystemService(DevicePolicyManager::class.java)
    private val installer = packages.packageInstaller
    private val user = context.getSystemService(UserManager::class.java)

    companion object {
        private val exclusive = Mutex()
    }

    private fun signingKey(info: SigningInfo?): String {
        val one = info?.apkContentsSigners?.singleOrNull() ?: throw Refusal("invalid")
        return MessageDigest.getInstance("SHA-256").digest(one.toByteArray()).toHexString()
    }

    @Suppress("DEPRECATION")
    fun installed(name: String): PackageInfo? = try {
        packages.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
    } catch (_: PackageManager.NameNotFoundException) { null }

    @Suppress("DEPRECATION")
    private fun ordinary(info: PackageInfo) {
        val app = info.applicationInfo ?: throw Refusal("invalid")
        val forbidden = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP or
            ApplicationInfo.FLAG_PERSISTENT or ApplicationInfo.FLAG_TEST_ONLY or ApplicationInfo.FLAG_DEBUGGABLE
        requireApk(info.sharedUserId == null && app.flags and forbidden == 0 && info.packageName != context.packageName &&
            policy.activeAdmins.orEmpty().none { it.packageName == info.packageName } &&
            !policy.isLockTaskPermitted(info.packageName) && info.packageName != policy.alwaysOnVpnPackage(),
            "blocked")
    }

    private fun DevicePolicyManager.alwaysOnVpnPackage() =
        getAlwaysOnVpnPackage(ComponentName(context, "com.smartqasa.view.mobile.ViewAdmin"))

    private fun preflight(info: Artifact) {
        requireApk(owner(context) && !user.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS), "denied")
        installed(info.app)?.let {
            ordinary(it)
            requireApk(it.splitNames.isNullOrEmpty(), "blocked")
            info.checkExisting(signingKey(it.signingInfo), it.longVersionCode)
        }
    }

    @Suppress("DEPRECATION")
    fun inspect(file: File): Artifact {
        requireApk(owner(context), "denied")
        requireApk(file.length() in 1..MAX_BYTES, "too_large")
        try {
            ZipFile(file).use { archive ->
                val names = hashSetOf<String>()
                var expanded = 0L
                for (entry in archive.entries()) {
                    requireApk(names.size < 65_536 && names.add(entry.name) && !entry.name.startsWith('/') &&
                        ".." !in entry.name.split('/') && entry.size in 0..MAX_BYTES)
                    expanded += entry.size
                    requireApk(expanded <= MAX_BYTES * 4, "too_large")
                }
                requireApk("AndroidManifest.xml" in names)
            }
            val apk = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: throw Refusal("invalid")
            ordinary(apk)
            requireApk(apk.splitNames.isNullOrEmpty() && apk.applicationInfo!!.minSdkVersion <= Build.VERSION.SDK_INT)
            val signer = signingKey(apk.signingInfo)
            if (Build.VERSION.SDK_INT >= 36) {
                val verified = PackageManager.getVerifiedSigningInfo(file.path, SigningInfo.VERSION_SIGNING_BLOCK_V2)
                requireApk(signingKey(verified) == signer)
            }
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return Artifact(apk.packageName, apk.versionName.orEmpty(), apk.longVersionCode, signer,
                md.digest().toHexString(), file.length()).also(::preflight)
        } catch (e: Refusal) { throw e }
        catch (_: Exception) { throw Refusal("invalid") }
    }


    private val admin get() = ComponentName(context, "com.smartqasa.view.mobile.ViewAdmin")

    @Suppress("DEPRECATION")
    private fun removable(info: PackageInfo): AppSnapshot {
        ordinary(info)
        val name = info.packageName
        val app = info.applicationInfo ?: throw Refusal("invalid")
        val signer = signingKey(info.signingInfo)
        val version = info.versionName.orEmpty()
        Artifact.checkIdentity(name, version, info.longVersionCode, signer)
        val protected = context.getSharedPreferences("tablet", Context.MODE_PRIVATE)
        requireApk(name != protected.getString("guest", null) &&
            name !in protected.getStringSet("lockPackages", emptySet()).orEmpty() &&
            !user.hasUserRestriction(UserManager.DISALLOW_UNINSTALL_APPS) &&
            !policy.isUninstallBlocked(admin, name), "blocked")
        requireApk(app.enabled && !packages.isInstantApp(name) && !packages.isPackageSuspended(name) &&
            info.services.orEmpty().none { it.permission?.startsWith("android.permission.BIND_") == true } &&
            info.receivers.orEmpty().none { it.permission == "android.permission.BIND_DEVICE_ADMIN" } &&
            packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(name), 0).isEmpty() && name != android.provider.Telephony.Sms.getDefaultSmsPackage(context) &&
            name != context.getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage,
            "blocked")
        requireApk(context.getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses.orEmpty().none { it.uid == app.uid &&
                it.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE }, "in_use")
        val label = app.loadLabel(packages).toString().filterNot {
            it.isISOControl() || it.category == CharCategory.FORMAT || it.isWhitespace() && it != ' '
        }.trim().take(120).ifBlank { name.take(120) }
        return AppSnapshot(name, version, info.longVersionCode, signer, label,
            info.firstInstallTime, info.lastUpdateTime, app.uid)
    }

    private val listFlags = PackageManager.GET_SIGNING_CERTIFICATES or
        PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS

    @Suppress("DEPRECATION")
    fun list(): List<AppSnapshot> {
        requireApk(owner(context), "denied")
        return packages.getInstalledPackages(listFlags).mapNotNull { runCatching { removable(it) }.getOrNull() }
            .distinctBy { it.app }.sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    private fun verify(item: AppSnapshot) {
        requireApk(owner(context), "denied")
        val info = try { packages.getPackageInfo(item.app, listFlags) }
        catch (_: PackageManager.NameNotFoundException) { throw Refusal("mismatch") }
        requireApk(removable(info) == item, "mismatch")
    }

    suspend fun remove(item: AppSnapshot, current: () -> Boolean, authorize: suspend () -> Unit) =
        exclusive.withLock {
            requireApk(current(), "denied")
            withContext(Dispatchers.IO) { verify(item) }
            val result = PackageResult.waitFor(context, null) { sender ->
                requireApk(current(), "denied")
                authorize()
                currentCoroutineContext().ensureActive()
                verify(item)
                requireApk(current(), "denied")
                installer.uninstall(VersionedPackage(item.app, item.code), sender)
            }
            requireApk(result == PackageInstaller.STATUS_SUCCESS && installed(item.app) == null, "installer")
            val choices = context.getSharedPreferences("app_choices", Context.MODE_PRIVATE)
            val editor = choices.edit()
            choices.all.keys.filter { it.substringAfterLast('|').startsWith(item.app + "/") }
                .forEach { editor.remove(it) }
            editor.apply()
        }

    /** Stage private bytes first. Receive final authorization only when Android is ready to commit. */
    suspend fun install(file: File, expected: Artifact, current: () -> Boolean,
        authorize: suspend () -> Unit) = exclusive.withLock {
        requireApk(current(), "denied")
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(expected.app)
            setSize(expected.size)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var committed = false
        try {
            val result = PackageResult.waitFor(context, id) { sender ->
                installer.openSession(id).use { session ->
                    withContext(Dispatchers.IO) {
                        requireApk(inspect(file) == expected, "mismatch")
                        session.openWrite("base.apk", 0, expected.size).use { out ->
                            val md = MessageDigest.getInstance("SHA-256")
                            java.security.DigestInputStream(file.inputStream(), md).use { src ->
                                requireApk(src.copyTo(out) == expected.size && md.digest().toHexString() == expected.digest,
                                    "mismatch")
                            }
                            session.fsync(out)
                        }
                    }
                    requireApk(current(), "denied")
                    authorize()
                    currentCoroutineContext().ensureActive()
                    preflight(expected)
                    requireApk(current(), "denied")
                    session.commit(sender)
                    committed = true
                }
            }
            if (result == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                runCatching { installer.abandonSession(id) }
                throw Refusal("denied")
            }
            requireApk(result == PackageInstaller.STATUS_SUCCESS, "installer")
            val actual = installed(expected.app) ?: throw Refusal("installer")
            requireApk(actual.longVersionCode == expected.code && actual.versionName == expected.version &&
                signingKey(actual.signingInfo) == expected.signer, "mismatch")
        } finally {
            if (!committed) runCatching { installer.abandonSession(id) }
        }
    }
}

/** Each explicit OS callback is single use. It can never trigger a launch or an install. */
class PackageResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val (session, result) = pending[action] ?: return
        if (session != null && intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return
        result.complete(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
    }

    internal companion object {
        private val pending = mutableMapOf<String, Pair<Int?, CompletableDeferred<Int>>>()
        suspend fun waitFor(context: Context, session: Int?, submit: suspend (IntentSender) -> Unit): Int {
            val action = context.packageName + ".PACKAGE_RESULT." + UUID.randomUUID()
            val done = CompletableDeferred<Int>()
            val callback = PendingIntent.getBroadcast(context, session ?: 0,
                Intent(context, PackageResult::class.java).setAction(action),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT)
            pending[action] = session to done
            try {
                submit(callback.intentSender)
                return withTimeout(118_000L) { done.await() }
            } finally {
                pending.remove(action)
                callback.cancel()
            }
        }
    }
}

internal suspend fun <T> temporaryApk(context: Context, block: suspend (File) -> T): T {
    val file = File.createTempFile("selected-", ".apk", context.cacheDir)
    return try { block(file) } finally { file.delete() }
}
