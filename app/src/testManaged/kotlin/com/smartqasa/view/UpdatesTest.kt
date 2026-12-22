package com.smartqasa.view

import android.app.admin.DevicePolicyManager
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import com.smartqasa.view.core.HomeNetwork
import com.smartqasa.view.core.linkOrigin
import com.smartqasa.view.connection.internalCandidate
import com.smartqasa.view.mobile.Command
import com.smartqasa.view.mobile.Gate
import com.smartqasa.view.mobile.Outcome
import com.smartqasa.view.mobile.Status
import com.smartqasa.view.mobile.ViewAdmin
import com.smartqasa.view.updates.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class UpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val kiosk = Configuration(checkNotNull(Dashboard.forSetup("https://example.org")),
        DisplayMode(kiosk = true), credential = "session", installId = "fixture", commands = true, remoteDisplay = true)
    private val allowed = kiosk.copy(remoteUpdates = true)
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = Release("7.0.0-beta.3", BuildConfig.VERSION_CODE + 1, 3, digest)
    private val log get() = UpdateLog(app)
    private val at = ZonedDateTime.parse("2026-08-07T02:00:00-04:00")
    private val time = at.toInstant().toEpochMilli()

    private fun owner() {
        val admin = ComponentName(app, ViewAdmin::class.java)
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).apply {
            setActiveAdmin(admin)
            setDeviceOwner(admin)
        }
    }

    private fun record(name: String, code: Int) = JSONObject().put("name", name)
        .put("code", code).put("sha256", digest).put("bytes", 3)
    private fun index(stable: Any?, beta: Any?) = JSONObject().put("schema", 1)
        .put("stable", stable ?: JSONObject.NULL).put("beta", beta ?: JSONObject.NULL).toString()

    @Test fun signedInHttpsKeepsItsOwnExternalUrlWithoutCloudOrInstallationAliases() {
        val wifi = HomeNetwork.wifi("test")
        val original = checkNotNull(Dashboard.forSetup("https://example.org/dash/main"))
        val saved = Configuration(original, kiosk.display, "sealed", wifi, installId = "hook")
        val local = checkNotNull(saved.internalCandidate("http://homeassistant.local:8123/"))
        assertEquals("http://homeassistant.local:8123/dash/main", local.url)
        assertNull(saved.copy(network = null).internalCandidate(local.origin))
        assertNull(saved.copy(network = HomeNetwork.LESS_SECURE).internalCandidate(local.origin))
        assertNull(saved.copy(credential = "").internalCandidate(local.origin))
        assertNull(saved.copy(installId = null).internalCandidate(local.origin))
        for (rule in listOf(wifi, HomeNetwork.ETHERNET, HomeNetwork.VPN)) {
            val dual = saved.copy(network = rule, internalOrigin = local.origin)
            assertEquals(local.url, dual.route(rule)?.url)
            assertEquals(original.url, dual.route(null)?.url)
            assertEquals(original.url, dual.route("wifi:Other")?.url)
            assertEquals(original.origin, dual.controlRoute(rule)?.origin)
            assertEquals(original.origin, dual.controlRoute(null)?.origin)
            val store = SettingsStore(app)
            store.save(dual)
            val restored = checkNotNull(store.read())
            assertEquals(saved.installId, restored.installId)
            assertEquals(local.url, restored.route(rule)?.url)
            assertEquals("http://homeassistant.local:8123/new", restored.copy(
                dashboard = checkNotNull(original.withPath("/new"))).route(rule)?.url)
        }
        assertEquals("https://ha.example.org/dash/main", saved.internalCandidate("https://ha.example.org")?.url)
        for (bad in listOf("http://localhost", "http://127.0.0.1", "http://external.example",
            "http://10.3.0.5/path", "http://guest@10.3.0.5", "https://elsewhere.example/?code=bad",
            original.origin, "https://[::1]", "homeassistant.local", "http://10.0.0.3#fragment")) {
            assertNull(saved.internalCandidate(bad), bad)
        }
    }

    @Test fun dashboardRemainsLocalWhileControlsUseTheApprovedExternalAddress() {
        val http = checkNotNull(Dashboard.forSetup("http://192.168.4.100:8123/dash/kitchen"))
        val link = "https://fixture.ui.nabu.casa"
        val network = HomeNetwork.wifi("Home")
        fun paired(remote: String?) = Configuration(http, kiosk.display, "sealed", network, remote)
        val saved = paired(link)
        assertEquals(http.url, saved.route(network)?.url)
        assertEquals(link, saved.controlRoute(network)?.origin)
        assertEquals(http.url, saved.route(network)?.url)
        assertEquals(link + "/dash/kitchen", saved.route(null)?.url)
        assertEquals(link, saved.controlRoute("wifi:Other")?.origin)
        assertNull(paired(null).controlRoute(network))
        assertNull(paired("http://fixture.ui.nabu.casa").controlRoute(network))
        // Discovery accepts only a Cloud link. A manually supplied HTTPS base is also valid.
        assertNull(linkOrigin("https://fixture.ui.nabu.casa.invalid"))
        val custom = "https://remote.example:8443"
        assertNull(linkOrigin(custom))
        assertEquals(custom, paired(custom).controlRoute(network)?.origin)
        assertEquals(custom + http.path, paired(custom).route(null)?.url)
        assertNull(paired("$custom/auth/authorize").controlRoute(network))
        val tls = Configuration(checkNotNull(Dashboard.forSetup("https://example.org")),
            kiosk.display, "sealed", network, link)
        assertEquals(link, tls.controlRoute(network)?.origin)
        assertEquals(link, tls.controlRoute(null)?.origin)
    }

    @Test fun stableNeverSelectsPreviewsAndBetaAlsoSeesNewStableReleases() {
        val preview = record("0.1.0-beta.2", 3)
        val stable = record("0.1.0", 4)
        assertNull(Channels.select(index(null, preview), false))
        assertEquals(3, Channels.select(index(null, preview), true)?.code)
        assertEquals(4, Channels.select(index(stable, preview), true)?.code)
        assertEquals(4, Channels.select(index(stable, null), false)?.code)
        assertEquals(4, Channels.select(index(stable, record("0.2.0-beta.1", 5)), false)?.code)
        assertEquals(5, Channels.select(index(stable, record("0.2.0-beta.1", 5)), true)?.code)
        assertFails { Channels.select(index(preview, null), false) }
        assertFails { Channels.select(index(stable, record("0.2.0-beta.1", 4)), true) }
        assertFails { Channels.select("{}", true) }
    }

    @Test fun feedCannotSelectThirdPartyInstallersOrMalformedReleases() {
        val invalid = listOf(record("../other", 3), record("0.1.0", -1),
            record("0.1.0", 3).put("bytes", 200_000_000),
            record("0.1.0", 3).put("code", 3.1), record("0.1.0", 3).put("sha256", "none"),
            record("0.1.0", 3).put("url", "https://invalid.example"))
        invalid.forEach { assertFails { Channels.select(index(it, null), false) } }
        val url = "https://release-assets.githubusercontent.com/github-production-release-asset/1504599577/a-b?token=fixture"
        assertTrue(Channels.permittedAsset(url))
        assertFalse(Channels.permittedAsset(url.replace("1504599577", "42")))
        assertFalse(Channels.permittedAsset(url.replace("https", "http")))
        assertFalse(Channels.permittedAsset(url.replace(".com/", ".com.invalid/")))
        assertFalse(Channels.permittedAsset(url.replace("//", "//test@")))
        assertTrue(release.url.endsWith("/v7.0.0-beta.3/View-Android-7.0.0-beta.3.apk"))
    }

    @Test fun rejectsDamagedShortOrOversizedDownloads() {
        val written = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        copyVerified("abc".byteInputStream(), written, release, progress::add)
        assertEquals("abc", written.toString())
        assertEquals(100, progress.last())
        for (bad in listOf("abd", "ab", "abcd")) {
            assertFails { copyVerified(bad.byteInputStream(), ByteArrayOutputStream(), release) {} }
        }
    }

    @Test fun onlyOurNewerApkWithIdenticalSigningIdentityAndDeclaredVersionCanInstall() {
        val sig = byteArrayOf(1, 2, 3)
        fun valid(pkg: String = BuildConfig.APPLICATION_ID, candidate: ByteArray? = sig,
            code: Int = release.code, name: String = release.name, r: Release = release) =
            matchesInstalled(r, pkg, name, code.toLong(), sig, candidate)
        assertTrue(valid())
        assertFalse(valid(pkg = "com.example"))
        assertFalse(valid(candidate = null))
        assertFalse(valid(candidate = byteArrayOf(1, 3, 2)))
        assertFalse(valid(name = "0.2.0"))
        assertFalse(valid(code = release.code + 1))
        for (code in listOf(BuildConfig.VERSION_CODE, BuildConfig.VERSION_CODE - 1))
            assertFalse(valid(code = code, r = release.copy(code = code)))
    }

    @Test fun remoteUpdatesNeedIndependentConsentAndRejectReplayAndInputUrls() {
        val gate = Gate(app.getSharedPreferences("test-gate", 0))
        val now = at.toEpochSecond()
        val names = listOf("check_update", "update_view", "channel_stable", "channel_beta", "overnight_on", "overnight_off")
        names.forEachIndexed { i, name ->
            val data = JSONObject().put("request_id", "fixture_$i").put("command", name).put("issued_at", now)
            val event = JSONObject().put("kind", "command").put("message", "view_maintenance").put("data", data)
            assertNull(gate.accept(event, now, kiosk))
            assertNull(gate.accept(event, now, allowed.copy(display = DisplayMode(kiosk = false))))
            assertNull(gate.accept(event, now + 61, allowed))
            data.put("url", "https://example.invalid")
            assertNull(gate.accept(event, now, allowed))
            data.remove("url")
            assertEquals(Command.valueOf(name.uppercase()), gate.accept(event, now, allowed)?.command)
            assertNull(gate.accept(event, now + 31, allowed))
        }
        assertEquals(Outcome.UNSUPPORTED, Updates.request(app, allowed, Trigger.INSTALL, true))
        owner()
        assertEquals(Outcome.DENIED, Updates.request(app, kiosk, Trigger.INSTALL, true))
    }

    @Test @Config(sdk = [31, 37])
    fun rapidAutomaticUpdatesChangesReportTheLastSettingAndScheduleOnlyWhenEnabled() {
        owner()
        val store = SettingsStore(app)
        var saved = allowed.copy(reports = true, overnight = true)
        store.save(saved)
        val gate = Gate(app.getSharedPreferences("automatic-updates", 0))
        val now = at.toEpochSecond()
        val jobs = app.getSystemService(JobScheduler::class.java)
        val target = ComponentName(app, OvernightJob::class.java)
        for ((i, enabled) in listOf(false, true, false, true).withIndex()) {
            val packet = JSONObject().put("kind", "command").put("message", "view_maintenance")
                .put("data", JSONObject().put("request_id", "schedule_$i").put("issued_at", now)
                    .put("command", if (enabled) "overnight_on" else "overnight_off"))
            assertNull(gate.accept(packet, now, saved.copy(remoteUpdates = false)))
            val request = assertNotNull(gate.accept(packet, now, saved), "Dropped toggle $i")
            assertEquals(Outcome.APPLIED, Distribution.command(app, saved, request.command) { next ->
                store.save(next)
                Distribution.schedule(app, next)
            })
            assertNull(gate.accept(packet, now, saved))
            saved = assertNotNull(store.read())
            assertEquals(enabled, saved.overnight)
            assertEquals(enabled, jobs.allPendingJobs.any { it.service == target })
            assertEquals(enabled, Status.read(app, saved, "Dashboard").fields().getBoolean("view_overnight"))
            assertTrue(saved.remoteUpdates && !saved.beta)
        }
    }

    @Test @Config(sdk = [31, 37])
    fun channelSelectionPersistsWithoutChangingTheAutomaticSchedule() {
        owner()
        val store = SettingsStore(app)
        store.save(allowed.copy(reports = true, overnight = true))
        for (beta in listOf(true, false)) {
            val action = if (beta) Command.CHANNEL_BETA else Command.CHANNEL_STABLE
            val saved = assertNotNull(store.read())
            assertEquals(Outcome.APPLIED, Distribution.command(app, saved, action) { store.save(it) })
            val after = assertNotNull(SettingsStore(app).read())
            assertEquals(beta, after.beta)
            assertTrue(after.overnight && after.remoteUpdates)
            assertEquals(if (beta) "Beta" else "Stable",
                Status.read(app, after, "Dashboard").fields().getString("view_channel"))
        }
    }

    @Test fun nightlyWindowUsesTabletLocalTimeAndCannotReinstallOnRepeatedHour() {
        val automatic = kiosk.copy(overnight = true)
        assertNull(planned(kiosk, log, at))
        assertEquals(Trigger.CHECK, planned(allowed, log, at))
        assertEquals(Trigger.CHECK, planned(automatic, log, at.minusSeconds(1)))
        assertEquals(Trigger.INSTALL, planned(automatic, log, at))
        assertEquals(Trigger.INSTALL, planned(automatic, log, at.plusHours(3).minusSeconds(1)))
        assertEquals(Trigger.CHECK, planned(automatic, log, at.plusHours(3)))
        log.attempt(time, null)
        assertNull(planned(automatic, log, at.plusMinutes(10)))
        assertEquals(Trigger.INSTALL, planned(automatic, log, at.plusMinutes(31)))
        log.attempt(time, at.toLocalDate().toString())
        log.found(release, false, time)
        assertNull(planned(automatic, log, at.plusHours(1)))
        assertEquals(Trigger.INSTALL, planned(automatic, log, at.plusDays(1)))
    }

    @Test fun schedulingAndPermissionFollowKioskSettings() {
        val service = app.getSystemService(JobScheduler::class.java)
        val automatic = allowed.copy(overnight = true, beta = true)
        val store = SettingsStore(app)
        store.save(automatic)
        val saved = checkNotNull(store.read())
        assertTrue(saved.beta && saved.overnight && saved.remoteUpdates)
        Updates.schedule(app, saved)
        assertTrue(service.allPendingJobs.isEmpty())
        owner()
        Updates.schedule(app, saved)
        assertTrue(service.allPendingJobs.single().isPersisted)
        val phone = saved.copy(display = DisplayMode(kiosk = false))
        assertFalse(phone.remoteUpdates || phone.overnight)
        Updates.schedule(app, phone)
        assertTrue(service.allPendingJobs.isEmpty())
    }

    @Test fun installedStatusRequiresRunningTheExpectedPackageAndIsConsumedJustOnce() {
        log.commit(27, release)
        val receiver = InstallResult()
        fun result(id: Int, status: Int) = Intent(InstallResult.action(id))
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, id).putExtra(PackageInstaller.EXTRA_STATUS, status)
        receiver.onReceive(app, result(26, PackageInstaller.STATUS_FAILURE))
        receiver.onReceive(app, result(27, PackageInstaller.STATUS_SUCCESS))
        assertEquals(27, log.pending)
        assertFalse(log.reconcile(System.currentTimeMillis(), release.code, "other"))
        assertTrue(log.reconcile(System.currentTimeMillis(), release.code, release.name))
        assertFalse(log.reconcile(System.currentTimeMillis(), release.code, release.name))
        assertEquals("Installed " + release.name, log.report(allowed).status)
    }

    @Test fun pendingApprovalAndMissingResultAreFailuresNeverAnInteractivePrompt() {
        log.commit(13, release)
        InstallResult().onReceive(app, Intent(InstallResult.action(13))
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, 13)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION))
        assertEquals(-1, log.pending)
        assertEquals("Android requires approval", log.report(allowed).status)
        assertNull(shadowOf(app).nextStartedActivity)
        log.commit(14, release)
        assertFalse(log.reconcile(System.currentTimeMillis() + 1_000_000L))
        assertEquals("Installation not confirmed", log.report(allowed).status)
    }

    @Test fun acceptedWorkReservesBeforeDispatchAndKeepsItsStatusOnTheOriginatingChannel() = runBlocking {
        owner()
        val storage = SettingsStore(app)
        storage.save(allowed)
        var checks = 0
        val source = object : ReleaseSource {
            override fun latest(beta: Boolean): Release? { checks++; return null }
            override fun download(release: Release, file: File, progress: (Int) -> Unit) = error("unexpected")
        }
        fun request(trigger: Trigger) = Updates.request(app, allowed, trigger, true, this, source)
        assertEquals(Outcome.REQUESTED, request(Trigger.CHECK))
        assertEquals(Outcome.BUSY, request(Trigger.INSTALL))
        assertEquals(0, checks)
        val beta = allowed.copy(beta = true)
        storage.save(beta)
        kotlinx.coroutines.yield()
        assertEquals(0, checks)
        assertTrue(log.report(allowed).status.contains("superseded"))
        assertEquals("Not checked", log.report(beta).status)
        storage.save(allowed)
        assertEquals(Outcome.REQUESTED, request(Trigger.INSTALL))
        assertEquals(Outcome.BUSY, request(Trigger.PERIODIC))
        kotlinx.coroutines.yield()
        assertEquals(1, checks)
        assertEquals("No release on this channel", log.report(allowed).status)
        assertEquals("Not checked", log.report(beta).status)
        val job = kotlinx.coroutines.Job()
        val queued = kotlinx.coroutines.CoroutineScope(coroutineContext + job)
        assertEquals(Outcome.REQUESTED, Updates.request(app, allowed, Trigger.CHECK, true, queued, source))
        job.cancel()
        job.join()
        assertEquals("Update cancelled", log.report(allowed).status)
        assertEquals(Outcome.REQUESTED, request(Trigger.CHECK))
    }

    @Test fun reportsOwnerVersionsAvailabilityAndFailureWithoutLeakingDownloadDetails() = runBlocking {
        owner()
        val config = allowed.copy(beta = true)
        SettingsStore(app).save(config)
        var downloads = 0
        val mock = object : ReleaseSource {
            override fun latest(beta: Boolean) = release
            override fun download(release: Release, file: File, progress: (Int) -> Unit) {
                downloads++
                throw java.io.IOException("private-query")
            }
        }
        Updates.run(app, config, Trigger.CHECK, true, mock)
        assertEquals(0, downloads)
        val sensors = Status.read(app, config, "Dashboard").fields()
        assertEquals(BuildConfig.VERSION_NAME, sensors.getString("view_installed"))
        assertTrue(sensors.getBoolean("view_available"))
        assertEquals("Beta", sensors.getString("view_channel"))
        assertEquals("Update available", sensors.getString("view_update_status"))
        assertEquals(release.name, sensors.getString("view_latest"))
        assertFalse(log.report(allowed).available)
        Updates.run(app, config, Trigger.INSTALL, true, mock)
        assertEquals(1, downloads)
        assertTrue(log.report(config).status.startsWith("Download failed"))
        assertFalse(log.report(config).status.contains("private"))
        SettingsStore(app).save(kiosk)
        Updates.run(app, config, Trigger.INSTALL, true, mock)
        assertEquals(1, downloads)
    }
}
