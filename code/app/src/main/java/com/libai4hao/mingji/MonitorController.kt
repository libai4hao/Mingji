// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingInput
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.adb.AirPairingFailure
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.access.AccessMethod
import kotlinx.coroutines.CancellationException
import androidx.core.graphics.drawable.toBitmap
import com.libai4hao.mingji.access.RootShell
import com.libai4hao.mingji.access.ShizukuFailure
import com.libai4hao.mingji.access.ShizukuShell
import com.libai4hao.mingji.access.unavailable
import com.libai4hao.mingji.data.AppBackups
import com.libai4hao.mingji.data.BackupApks
import com.libai4hao.mingji.data.AppProfile
import com.libai4hao.mingji.data.AppSource
import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.ManageRules
import com.libai4hao.mingji.data.Management
import com.libai4hao.mingji.data.MonitoringPreferences
import com.libai4hao.mingji.data.NetworkManagement
import com.libai4hao.mingji.data.PackageFacts
import com.libai4hao.mingji.data.PackageFactsSource
import com.libai4hao.mingji.data.Refusal
import com.libai4hao.mingji.data.Risk
import com.libai4hao.mingji.data.SessionBook
import com.libai4hao.mingji.data.ShellPackage
import com.libai4hao.mingji.data.ShellCatalog
import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.MingjiSync
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.ReportBuilder
import com.libai4hao.mingji.data.AppDetail
import com.libai4hao.mingji.data.Coverage
import com.libai4hao.mingji.data.Activity
import com.libai4hao.mingji.data.LogExport
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.AppKinds
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.AttentionAlerts
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.Freezes
import com.libai4hao.mingji.data.FreezeWatch
import com.libai4hao.mingji.data.recordedAppChangeTime
import com.libai4hao.mingji.probe.PackageChangeFailure
import com.libai4hao.mingji.probe.ProbeClient
import com.libai4hao.mingji.dns.DomainVpnService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Starts the monitor through a short-lived ADB session and talks to it afterwards.
 * ADB is opened only for starting the monitor and closed as soon as it is running.
 */
class MonitorController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val pairing: AirModePairingManager,
    private val networkAdb: NetworkAdb,
    private val probe: ProbeClient,
    private val rules: AccessRules,
    private val store: MingjiStore,
    val access: com.libai4hao.mingji.access.Access,
    private val monitoring: MonitoringPreferences,
    /** The live monitor handle; tests hand in a fake service without a probe process. */
    private val probeService: () -> com.libai4hao.mingji.probe.IProbeService? = { probe.service.value }
) {
    enum class Busy { STARTING, STOPPING }
    /**
     * SESSION: the chosen monitoring session (the latest unless one was picked); the others reach back
     * from now, TODAY to local midnight. Half a year is the longest the report looks back.
     */
    /** A session, or a run of whole local days ending today: one, seven or thirty, as Screen Time counts them. */
    enum class Range { SESSION, TODAY, WEEK, MONTH }

    /** A monitoring session with how much of it the monitor covered. */
    data class SessionView(
        val session: MingjiStore.Session,
        val coverage: Coverage.Result,
        val measuredAt: Long,
        val latest: Boolean
    ) {
        val running: Boolean get() = session.end == null
    }
    enum class Problem(val isShizuku: Boolean = false, val isShizukuReadiness: Boolean = false) {
        CONNECT, START, START_COMMAND, START_NO_REPLY, STOP, STOP_PARTIAL, ENDED_UNCONFIRMED,
        SHIZUKU_CONNECTION(isShizuku = true, isShizukuReadiness = true),
        SHIZUKU_AUTHORIZATION(isShizuku = true, isShizukuReadiness = true),
        SHIZUKU_UNSUPPORTED(isShizuku = true, isShizukuReadiness = true),
        SHIZUKU_SERVICE(isShizuku = true), SHIZUKU_SHELL(isShizuku = true),
        NETWORK_UNAVAILABLE, NETWORK_AUTHORIZATION, NETWORK_IDENTITY, NETWORK_KEY
    }

    data class UiState(
        val pairingState: PairingState = PairingState.IDLE,
        val trust: PairingTrustState = PairingTrustState.UNPAIRED,
        val pairingFailure: AirPairingFailure? = null,
        val running: Boolean = false,
        val busy: Busy? = null,
        /** An open session's monitor is being looked for: it may still run and offer itself again. */
        val awaitingMonitor: Boolean = false,
        val problem: Problem? = null,
        val footprint: Footprint? = null,
        val range: Range = Range.SESSION,
        val ledger: Report? = null,
        val callTracing: Boolean = true,
        /** The session the report covers, or the latest one when the report covers all of them. */
        val session: SessionView? = null,
        val spoolLimitMb: Int = DEFAULT_SPOOL_MB,
        /** The time the report covers. */
        val window: Pair<Long, Long> = 0L to 0L,
        /** The stretches of [window] the monitor ran, over every session in it. */
        val spans: List<LongRange> = emptyList(),
        /** The open session slot by slot, whatever range is picked: the running monitor's card draws it. */
        val live: Activity? = null,
        /** How many apps the open session's records came from, the system's own counts included. */
        val liveApps: Int = 0,
        /** [ledger] slot by slot, for the overview's curve. */
        val activity: Activity? = null,
        /** The range [ledger] and [activity] were built for; [range] runs ahead of it while a rebuild is under way. */
        val shownRange: Range = Range.SESSION,
        /** Preinstalled apps may be removed for this user, not only disabled. */
        val allowRemovePreinstalled: Boolean = false,
        /** Expert mode: most core system components may be changed too, each after a warning. */
        val expertMode: Boolean = false,
        /** An app frozen from here that is found turned on again is frozen again. */
        val autoRefreeze: Boolean = false,
        /** The notification settings: a persistent notification while monitoring, its summary, attention alerts. */
        val notices: Notices = Notices(),
        /** How the monitor is started, and whether that way is ready (paired, root granted, Shizuku allowed). */
        val method: com.libai4hao.mingji.access.AccessMethod = com.libai4hao.mingji.access.AccessMethod.WIRELESS,
        val ready: Boolean = false,
        val shizuku: com.libai4hao.mingji.access.ShizukuState = com.libai4hao.mingji.access.ShizukuState(),
        val root: RootShell.State = RootShell.State.UNCHECKED
    ) {
        /** Freezing, removing and restoring apps run as root: the Root way, or Shizuku started with root, once ready. */
        val manageAsRoot: Boolean get() = ready && (method == com.libai4hao.mingji.access.AccessMethod.ROOT ||
            (method == com.libai4hao.mingji.access.AccessMethod.SHIZUKU && shizuku.root))

        /** The user started monitoring and has not stopped it, whether or not the monitor runs now. */
        val sessionOpen: Boolean get() = session?.latest == true && session.running
    }

    /**
     * The notification settings. [summary] and [alerts] keep the record in step in the background while
     * the screen is on, so they need the persistent notification, which keeps the app running.
     */
    data class Notices(val persistent: Boolean = true, val summary: Boolean = false, val alerts: Boolean = false) {
        /** Whether the record is pulled in the background for the notifications. */
        val live: Boolean get() = persistent && (summary || alerts)
    }

    private data class Local(
        val busy: Busy? = null,
        /** Resumes waiting for the monitor to offer itself; several triggers may arrive together. */
        val awaiting: Int = 0,
        val problem: Problem? = null,
        val footprint: Footprint? = null,
        val range: Range = Range.SESSION,
        val ledger: Report? = null,
        val callTracing: Boolean = true,
        val selected: Long? = null,
        val session: SessionView? = null,
        val spoolLimitMb: Int = DEFAULT_SPOOL_MB,
        val window: Pair<Long, Long> = 0L to 0L,
        val spans: List<LongRange> = emptyList(),
        val live: Activity? = null,
        val liveApps: Int = 0,
        val activity: Activity? = null,
        /** The range [ledger] and [activity] were built for; [range] runs ahead while a rebuild is under way. */
        val shownRange: Range = Range.SESSION,
        val allowRemovePreinstalled: Boolean = false,
        val expertMode: Boolean = false,
        val autoRefreeze: Boolean = false,
        val notices: Notices = Notices()
    )

    private val settings = context.getSharedPreferences("mingji_settings", Context.MODE_PRIVATE)
    @Volatile private var inventoryByUid: Map<Int, List<String>> = emptyMap()
    private val owners = PackageOwners(context.packageManager, catalogPackages = { inventoryByUid[it].orEmpty() })
    private val sync = MingjiSync(store, rules) { what, error -> note(what, error) }
    val monitoringExclusions = monitoring.exclusions
    internal val networkManagement = NetworkManagement(context) { probe.service.value }
    private val usage = NetworkUsage(context)
    private val appKinds = AppKinds(context.packageManager)

    /** The apps the system has bound as its location providers, as the monitor last read them; kept across restarts. */
    @Volatile private var locationProviders: Set<String> = emptySet()
    @Volatile private var providersReadAt = 0L

    /** Reads the location providers again when the last read is old; a read that fails leaves them as they were. */
    private fun refreshLocationProviders(service: com.libai4hao.mingji.probe.IProbeService) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (providersReadAt != 0L && now - providersReadAt < PROVIDERS_MAX_AGE_MS) return
        // A failed read is not an empty answer: it is tried again at the next refresh, not waited out.
        val json = runCatching { service.locationProviders() }.getOrNull() ?: return
        providersReadAt = now
        locationProviders = readLocationProviders(json)
        runCatching { java.io.File(context.filesDir, LOCATION_PROVIDERS_FILE).writeText(json) }
    }
    private val attentionRules = AttentionRules.load(context)
    private val builder = ReportBuilder(
        store, rules, Process.myUid(), owners::ownerOf,
        traffic = { from, to ->
            val exclusions = monitoringExclusions.value
            usage.byUid(from, to) { uid -> !exclusions.hides(uid) && !exclusions.blocks(uid, null, from, to) }
        },
        kindOf = appKinds::kindOf,
        attentionRules = attentionRules,
        packagesOfUid = { uid -> owners.packagesOf(uid).filterNot { monitoringExclusions.value.hides(uid, it) } },
        persistentOf = appKinds::persistent,
        locationProviderOf = { pkg -> pkg != null && pkg in locationProviders }
    )
    private val syncLock = Mutex()
    /** What went wrong in reaching the monitor, for a problem report; exported with the record. */
    private val monitorLog = com.libai4hao.mingji.adb.PairingLog(java.io.File(context.filesDir, "logs/$MONITOR_LOG"))
    @Volatile private var lastNote: String? = null

    /** Notes a failure once while it repeats: a sync that keeps failing fails every few seconds. */
    private fun note(what: String, error: Throwable? = null) {
        val text = what + (error?.let { e ->
            ": " + generateSequence(e) { it.cause }.take(3).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
        } ?: "")
        if (text == lastNote) return
        lastNote = text
        monitorLog.event(text)
    }
    private var configuredService: com.libai4hao.mingji.probe.IProbeService? = null
    private var sentConfig: String? = null

    private val local = MutableStateFlow(Local(
        // Call tracing is always on: most kinds of data (device IDs, clipboard, the app list) are seen only by it.
        callTracing = true,
        spoolLimitMb = settings.getInt(KEY_SPOOL_MB, DEFAULT_SPOOL_MB),
        allowRemovePreinstalled = settings.getBoolean(KEY_ALLOW_REMOVE, false),
        expertMode = settings.getBoolean(KEY_EXPERT, false),
        autoRefreeze = settings.getBoolean(KEY_AUTO_REFREEZE, false),
        notices = Notices(settings.getBoolean(KEY_NOTICE_PERSISTENT, true), settings.getBoolean(KEY_NOTICE_SUMMARY, false),
            settings.getBoolean(KEY_NOTICE_ALERTS, false))
    ))

    private val packageFacts = PackageFactsSource(context)
    // Read when a change is first considered, which is off the main thread, rather than at startup.
    private val manageRules by lazy { ManageRules.load(context) }
    private val backups = AppBackups(context)

    /**
     * One app as management sees it: its facts (null once deleted), why it is left alone if it is,
     * what may be done, and its backup when it was deleted from here.
     */
    data class Managed(val pkg: String, val facts: PackageFacts?, val refusal: Refusal?, val actions: List<ManageAction>,
                       val backup: AppBackups.Backup? = null, val risk: Risk? = null,
                       /** A preinstalled app that could be removed once the setting allows it. */
                       val removable: Boolean = false,
                       /** A core component left alone now that expert mode would let through. */
                       val expertUnlocks: Boolean = false,
                       /** Frozen from here, then found turned on again at this time, and not dealt with since. */
                       val lapsedAt: Long? = null,
                       /** Taken off the whole phone from here: no factory copy is left to restore. */
                       val removedEverywhere: Boolean = false)

    /** Where an app stands in the Apps tab. */
    enum class AppState { ACTIVE, DISABLED, SUSPENDED, DELETED, HISTORICAL }

    /** An app as the Apps tab lists it; [backup] for an app deleted from here, which is listed by it. */
    data class ListedApp(val pkg: String, val uid: Int, val state: AppState?,
                         val backup: AppBackups.Backup? = null,
                         /** Where it came from; an app deleted from here was one the user added. */
                         val source: AppSource = AppSource.SIDELOADED,
                         /** Part of the phone rather than an app one opens: no launcher icon, or the platform itself. */
                         val component: Boolean = false,
                         /** Frozen from here, then found turned on again (see [Managed.lapsedAt]). */
                         val lapsed: Boolean = false,
                         val module: Boolean = false,
                         val installedAt: Long? = null,
                         val stateChangedAt: Long? = null)

    suspend fun managed(pkg: String): Managed? = withContext(Dispatchers.IO) { managedNow(pkg) }

    /** What the phone itself says about an installed app: versions, signing, libraries, components. */
    suspend fun profile(pkg: String): AppProfile? = withContext(Dispatchers.IO) {
        AppProfile.read(context.packageManager, pkg)
    }

    private fun managedNow(pkg: String): Managed? {
        val backup = backups.get(pkg)
        val facts = packageFacts.facts(pkg, keptShellPackages())
        if (facts == null) return backup?.let { Managed(pkg, null, null, listOf(ManageAction.REINSTALL), it) }
        val expert = local.value.expertMode
        val refusal = Management.refusal(facts, manageRules, context.packageName, expert)
        // Taken off the whole phone, there is no factory copy left to bring back: no Restore to offer.
        val removedEverywhere = !facts.installed && facts.preinstalled &&
            store.userActions(0, Long.MAX_VALUE, pkg).lastOrNull()?.action == ManageAction.REMOVE_SYSTEM.id
        val actions = Management.actions(facts, local.value.allowRemovePreinstalled)
            .takeUnless { refusal?.reason == Refusal.Reason.SELF }.orEmpty()
            .filter { refusal == null || Management.isUndo(it) }
            .takeUnless { removedEverywhere }.orEmpty()
        val risk = if (refusal == null) Management.risk(facts, manageRules) else null
        val removable = refusal == null && facts.hasCode == true && facts.uid >= 0 && Management.isPackageName(facts.pkg) &&
            facts.preinstalled && facts.installed && !local.value.allowRemovePreinstalled
        val unlocks = facts.hasCode == true && !expert && Management.expertUnlocks(facts, manageRules, context.packageName)
        val lapsedAt = if (facts.installed && !facts.disabled && !facts.suspendedByShell)
            Freezes.lapsedSince(store.userActions(0, Long.MAX_VALUE, pkg))[pkg] else null
        return Managed(pkg, facts, refusal, actions, backup, risk, removable, unlocks, lapsedAt, removedEverywhere)
    }

    /** The current user's packages and backups, along with the device's system modules. */
    suspend fun listedApps(fresh: Boolean = false): List<ListedApp> = withContext(Dispatchers.IO) {
        val revision = _appListRevision.value
        if (!fresh) listedCache?.let { (at, list) -> if (at == revision) return@withContext list }
        val saved = backups.list().associateBy { it.pkg }
        val catalog = if (fresh) shellCatalog() else keptShellCatalog()
        if (fresh) scope.launch(Dispatchers.IO) { checkFreezes() }
        val changes = Freezes.standings(store.userActions(0, Long.MAX_VALUE))
        val present = packageFacts.all(catalog.packages).mapNotNull { listedApp(it, changes[it.pkg]) }
        val known = present.map { it.pkg }.toSet()
        val deleted = saved.values.filter { it.pkg !in known }.map {
            ListedApp(it.pkg, it.uid, AppState.DELETED, it,
                stateChangedAt = recordedAppChangeTime(AppState.DELETED, it.uid, it.t, changes[it.pkg]?.second))
        }
        val list = present + deleted +
            catalog.modules.orEmpty().map { ListedApp(it.pkg, -1, null, module = true) }
        listedCache = revision to list
        list
    }

    private fun listedApp(f: PackageFacts, change: Pair<Freezes.Standing, MingjiStore.UserAction>? = null): ListedApp? {
        val state = when {
            !f.installed -> if (f.preinstalled) AppState.DELETED else return null
            f.suspendedByShell -> AppState.SUSPENDED
            f.disabled -> AppState.DISABLED
            else -> AppState.ACTIVE
        }
        val component = f.hasCode != true || Management.isCore(f, manageRules) || (f.preinstalled && !f.launchable)
        return ListedApp(f.pkg, f.uid, state, source = Management.source(f), component = component,
            lapsed = state == AppState.ACTIVE && change?.first == Freezes.Standing.LAPSED,
            installedAt = f.installedAt.takeIf { f.installed },
            stateChangedAt = recordedAppChangeTime(state, f.uid, f.installedAt, change?.second))
    }

    suspend fun appsForMonitoring(fresh: Boolean = false): List<ListedApp> = withContext(Dispatchers.IO) {
        val packages = if (fresh) shellPackages() else keptShellPackages()
        packageFacts.all(packages).asSequence()
            .filter { it.installed && it.hasCode == true && it.uid >= 0 && it.pkg != context.packageName }
            .mapNotNull { listedApp(it) }.toList()
    }

    suspend fun setMonitoringExcluded(key: AppKey, excluded: Boolean): Boolean = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext false
        if (!Management.isCatalogPackage(pkg) || key.uid < 0 || pkg == context.packageName) return@withContext false
        syncLock.withLock {
            val uid = installedUid(pkg) ?: key.uid
            saveMonitoringExclusions(monitoringExclusions.value.set(pkg, uid, excluded, System.currentTimeMillis()))
        }
    }

    fun refreshMonitoringPackages() {
        if (monitoringExclusions.value.active.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            syncLock.withLock {
                val current = monitoringExclusions.value
                val now = System.currentTimeMillis()
                val updated = current.active.values.fold(current) { rules, app ->
                    installedUid(app.pkg)?.let { rules.set(app.pkg, it, excluded = true, now) } ?: rules
                }
                saveMonitoringExclusions(updated)
            }
        }
    }

    private fun installedUid(pkg: String): Int? = runCatching { context.packageManager.getPackageUid(pkg, 0) }.getOrNull()

    /** Called under syncLock, so an import cannot commit against an older policy. */
    private fun saveMonitoringExclusions(next: com.libai4hao.mingji.probe.MonitoringExclusions): Boolean {
        if (next === monitoringExclusions.value) return true
        if (!monitoring.save(next)) return false
        builder.clearGroupCache()
        local.update { it.copy(ledger = null) }
        MonitorNotice.cancelAlerts(context)
        probe.service.value?.let(::configure)
        DomainVpnService.refresh(context)
        rebuild()
        shownSince?.let { since ->
            val summary = noticeSummary(since)
            MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
        }
        return true
    }

    suspend fun historicalApps(query: String): List<ListedApp> = withContext(Dispatchers.IO) {
        store.recordedPackages(query, Process.myUid() / PER_USER_RANGE).map {
            ListedApp(requireNotNull(it.pkg), it.uid, AppState.HISTORICAL)
        }
    }

    suspend fun systemModule(pkg: String) = withContext(Dispatchers.IO) {
        val catalog = keptShellCatalog()
        catalog.modules?.firstOrNull { it.pkg == pkg }?.let { module ->
            val apps = catalog.packages.filter {
                val path = it.codePath.orEmpty()
                it.installed && path.startsWith("/apex/") && path.removePrefix("/apex/").substringBefore('/').substringBefore('@') == pkg
            }.map { AppKey(it.uid, it.pkg) }.sortedBy { it.pkg }
            module to apps
        }
    }

    /**
     * The package list as the monitor sees it: read fresh while it runs and kept, so the Apps tab
     * stays complete on phones that hide apps from one another after the monitor stops.
     */
    private val shellCatalogFile = AtomicFile(java.io.File(context.filesDir, SHELL_PACKAGES_FILE))
    private val shellCatalogRefresh = Any()

    private fun shellPackages(): List<ShellPackage> = shellCatalog().packages

    private fun shellCatalog(): ShellCatalog = synchronized(shellCatalogRefresh) {
        val cached = shellCatalogJson()
        probe.service.value?.let { service ->
            runCatching {
                val json = ShellCatalog.retainCompleteSections(JSONObject(service.listPackages()), cached)
                val parsed = ShellCatalog.parse(json)
                if (parsed.packages.isNotEmpty() || parsed.modules.orEmpty().isNotEmpty()) {
                    synchronized(shellCatalogFile) {
                        val out = shellCatalogFile.startWrite()
                        try {
                            out.write(json.toString().encodeToByteArray())
                            shellCatalogFile.finishWrite(out)
                        } catch (error: Exception) {
                            shellCatalogFile.failWrite(out)
                            throw error
                        }
                    }
                    if (json.optBoolean("packagesComplete")) indexPackages(parsed)
                    shellReadAt = android.os.SystemClock.elapsedRealtime()
                    return@synchronized parsed
                }
            }
        }
        cached?.let { runCatching { ShellCatalog.parse(it) }.getOrNull() } ?: ShellCatalog()
    }

    private fun indexPackages(catalog: ShellCatalog) {
        inventoryByUid = catalog.packages.filter { it.installed && it.uid >= 0 }.groupBy({ it.uid }, { it.pkg })
    }

    /** When the monitor last listed the packages; cleared by each change, so the next list asks again. */
    @Volatile private var shellReadAt = 0L

    /**
     * Whether the Apps tab should ask the running monitor again. Its list costs a few shell commands,
     * so it is read once a minute at most, and after every change made here.
     */
    fun shellListStale(): Boolean = probe.service.value != null &&
        (shellReadAt == 0L || android.os.SystemClock.elapsedRealtime() - shellReadAt > SHELL_LIST_MAX_AGE_MS)

    /**
     * How often an action here changed the listed apps, so a screen that keeps its own copy can read
     * it again only after a change instead of on every visit.
     */
    private val _appListRevision = MutableStateFlow(0)
    val appListRevision: StateFlow<Int> = _appListRevision.asStateFlow()

    /** The last list and the revision it belongs to, so a repeated read does not list the device again. */
    @Volatile private var listedCache: Pair<Int, List<ListedApp>>? = null

    private fun appsChanged() {
        listedCache = null
        _appListRevision.update { it + 1 }
    }

    private fun shellCatalogJson(): JSONObject? = synchronized(shellCatalogFile) {
        runCatching { JSONObject(shellCatalogFile.readFully().decodeToString()) }.getOrNull()
    }

    private fun keptShellCatalog(): ShellCatalog =
        runCatching { shellCatalogJson()?.let(ShellCatalog::parse) }.getOrNull() ?: ShellCatalog()

    private fun keptShellPackages(): List<ShellPackage> = keptShellCatalog().packages

    fun backupIcon(pkg: String): android.graphics.Bitmap? = backups.icon(pkg)

    /** How a management action ended. */
    enum class ManageStatus {
        DONE, DISABLED, REMOVED, NO_MONITOR, FAILED, PERMISSION_DENIED, NOT_APPLIED, UNVERIFIED,
        /** Nothing was installed: the backup has no trusted manifest or its APKs no longer match it. */
        BACKUP_UNAVAILABLE,
        /** Nothing was installed: the backup's APKs no longer match the record Mingji keeps of them. */
        BACKUP_TAMPERED,
        /** Nothing was changed: a verifiable backup of the app could not be made. */
        BACKUP_NOT_CREATED,
        /** The updates were taken off for every user; whether the app went too could not be confirmed. */
        RESET_ONLY,
        /** The phone maker refuses to change this app; its own sentence is quoted as evidence. */
        VENDOR_BLOCKED,
        /** The phone's policy blocked the change without naming the app as protected. */
        POLICY_BLOCKED,
        /** Another change still held the management lock, so this one was not attempted at all. */
        BUSY
    }

    /** [asRoot]: the change was tried as root, not by the monitor as the shell. [vendor]: the phone
     * maker's own refusal line, when it left one in the system log; null means no evidence was found. */
    data class ManageResult(
        val status: ManageStatus, val running: Boolean? = null, val asRoot: Boolean = false, val vendor: String? = null,
        /** [SCOPE_USER] when the change reached one user where the whole phone was asked for. */
        val scope: String? = null
    )

    private val manageLock = Mutex()

    /**
     * The freeze watch keeps its own pace and writes its own records; the controller only runs it
     * while the monitor is up, and refreshes once something lapsed.
     */
    private val freezeWatch = FreezeWatch(
        lock = manageLock,
        records = { store.userActions(0, Long.MAX_VALUE) },
        packages = { shellPackages() },
        autoRefreeze = { local.value.autoRefreeze },
        canFreeze = { pkg -> managedNow(pkg)?.actions?.contains(ManageAction.DISABLE) == true },
        shellListStale = { shellReadAt = 0L },
        record = { t, uid, pkg, event -> store.insertPackageEvent(t, uid, pkg, event) }
    )

    /**
     * Carries out [action] on [pkg] through the monitor, which alone may change packages, and
     * records it. A monitor that is not running is left that way and the answer is
     * [ManageStatus.NO_MONITOR]: changing an app never starts one. An app deleted from here is
     * first backed up, so it can be installed again.
     */
    suspend fun manage(
        pkg: String, action: ManageAction, keepData: Boolean = true, resetUpdates: Boolean = false
    ): ManageResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        var auditUid = -1
        // Every attempt is kept, including failures and ones that never ran, so a high-risk action
        // can always be traced afterwards: when, what, how it ended, who ran it, how far it reached.
        fun record(answer: ManageResult, identity: String? = null, detail: String? = null): ManageResult {
            val ok = answer.status == ManageStatus.DONE || answer.status == ManageStatus.DISABLED || answer.status == ManageStatus.REMOVED
            store.insertUserAction(
                MingjiStore.UserAction(
                    started, auditUid, pkg,
                    if (ok) Management.recordedAction(action, answer.scope) else action.id,
                    ok = ok, result = answer.status.name, identity = identity,
                    scope = Management.recordedScope(action, answer.scope), detail = detail,
                    requested = action.id, keepData = keepData, resetUpdates = resetUpdates
                )
            )
            return answer
        }
        fun detailOf(r: JSONObject?): String? {
            r ?: return null
            val output = r.optString("output").takeIf { it.isNotEmpty() }
            val vendor = r.optString("vendor").takeIf { it.isNotEmpty() && it != output }
            return listOfNotNull(output, vendor).joinToString("\n").take(4_000).ifEmpty { null }
        }
        val first = managedNow(pkg)
        auditUid = first?.facts?.uid ?: first?.backup?.uid ?: -1
        if (first?.let { action in it.actions } != true) return@withContext record(ManageResult(ManageStatus.FAILED))
        // Rolling back updates clears every user's data and only fits a whole-phone removal.
        if (resetUpdates && (keepData || action != ManageAction.REMOVE_SYSTEM ||
                first.facts?.updatedSystemApp != true)
        ) return@withContext record(ManageResult(ManageStatus.FAILED))
        val service = ensureMonitor() ?: return@withContext record(ManageResult(ManageStatus.NO_MONITOR))
        // The lock is waited for, not for good: a change that holds it and stopped answering would
        // otherwise leave every later change queued behind it with nothing to end the wait. The wait owns
        // the lock: a cancel that lands once the lock is taken still runs the release in the same block.
        val answer = withTimeoutOrNull(MANAGE_LOCK_TIMEOUT_MS) {
            manageLock.lock()
            try {
                val m = managedNow(pkg) ?: return@withTimeoutOrNull record(ManageResult(ManageStatus.FAILED))
                auditUid = m.facts?.uid ?: m.backup?.uid ?: auditUid
                if (action !in m.actions) return@withTimeoutOrNull record(ManageResult(ManageStatus.FAILED))
                if (action == ManageAction.UNINSTALL) {
                    val pm = context.packageManager
                    val app = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                        ?: return@withTimeoutOrNull record(ManageResult(ManageStatus.FAILED))
                    val icon = runCatching { pm.getApplicationIcon(app).toBitmap(192, 192) }.getOrNull()
                    // The monitor names and streams the APKs; the app never reads a path of its own.
                    val apks = BackupApks.read(service, pkg, app.uid)
                        ?: return@withTimeoutOrNull record(ManageResult(ManageStatus.BACKUP_NOT_CREATED))
                    backups.create(app, app.loadLabel(pm).toString(), icon, apks)
                        ?: return@withTimeoutOrNull record(ManageResult(ManageStatus.BACKUP_NOT_CREATED))
                }
                val backupIdentity = if (action == ManageAction.REINSTALL) {
                    backups.identity(pkg) ?: return@withTimeoutOrNull record(ManageResult(ManageStatus.BACKUP_UNAVAILABLE))
                } else ""
                val response = changePackage(service, pkg, action, backupIdentity, keepData, resetUpdates, m.facts)
                val ok = response?.optBoolean("ok") == true
                // Set when the phone carried the change out for one user where the whole phone was asked for.
                val scope = response?.optString("scope")?.takeIf { it.isNotEmpty() }
                val stillInstalled = if (action == ManageAction.UNINSTALL && !ok) runCatching {
                    JSONObject(service.packageState(pkg, false)).opt("installed") as? Boolean
                }.getOrNull() else null
                if (ok && action == ManageAction.REINSTALL) backups.delete(pkg)
                shellReadAt = 0L
                val named = manageStatusFor(response?.optString("failure"))
                val status = named.takeUnless { it == ManageStatus.FAILED }
                    ?: if (action == ManageAction.UNINSTALL && !ok && stillInstalled != true) ManageStatus.UNVERIFIED else ManageStatus.FAILED
                if (ok || status == ManageStatus.UNVERIFIED || status == ManageStatus.RESET_ONLY) runCatching { shellPackages() }
                appsChanged()
                refresh()
                // The record keeps the change the phone made, not the one asked for, so a narrowed removal
                // does not later read as the whole phone's; `requested` in the row keeps the original
                // action. A lost answer can only have come from the shell path: root answers always
                // come back, even when the command timed out, so an identity is recorded whenever the
                // change was attempted; attempts that never ran leave it empty.
                val identity = response?.let { Management.recordedIdentity(it.optBoolean("root")) }
                val detail = detailOf(response)
                if (!ok) return@withTimeoutOrNull record(
                    ManageResult(
                        status,
                        asRoot = response?.optBoolean("root") == true,
                        // The phone maker's own refusal, when it wrote one; otherwise left empty.
                        vendor = response?.optString("vendor")?.takeIf { it.isNotEmpty() },
                        scope = scope
                    ),
                    identity, detail
                )
                val running = response?.opt("running") as? Boolean
                val result = when (action) {
                    ManageAction.DISABLE -> ManageResult(ManageStatus.DISABLED, running, scope = scope)
                    ManageAction.REMOVE -> ManageResult(ManageStatus.REMOVED, running, scope = scope)
                    else -> ManageResult(ManageStatus.DONE, scope = scope)
                }
                record(result, identity, detail)
            } finally {
                manageLock.unlock()
            }
        } ?: return@withContext record(ManageResult(ManageStatus.BUSY))
        return@withContext answer
    }

    /** One page of the management log, newest first, so the screen does not read every row at once. */
    suspend fun managementLogPage(limit: Int, offset: Int): List<MingjiStore.UserAction> =
        withContext(Dispatchers.IO) { store.managementLogPage(limit, offset) }

    /**
     * Freezes, unfreezes, removes for this user or restores [pkg] as root when the chosen way holds
     * root, which the shell may not do for every app; otherwise, and for uninstalling and reinstalling
     * apps the user added (which the shell may always do), the monitor makes the change as the shell.
     * The answer has the monitor's shape: {"ok","output","failure"?,"running"?}.
     */
    private fun changePackage(
        service: com.libai4hao.mingji.probe.IProbeService, pkg: String, action: ManageAction, backupIdentity: String = "",
        keepData: Boolean = true, resetUpdates: Boolean = false, before: PackageFacts? = null
    ): JSONObject? {
        val result = changeAsRoot(service, pkg, action)
            ?: runCatching {
                JSONObject(service.managePackage(action.id, pkg, backupIdentity, keepData, resetUpdates))
            }.getOrNull()
        if (result != null) return result
        // A disconnected probe may have already sent the change. Do not start another attempt: read the
        // package state back and report what it says, as after any other change (ADR 0002).
        return lostAnswer(service, pkg, action, resetUpdates, before)
    }

    /**
     * The answer to a change whose own answer was lost, decided by the state read back. A state that
     * could not be read is unconfirmed, and so is the one the action asked for: the monitor's own account
     * of what it did is missing, so nothing is recorded as done. A state that is exactly as it was was
     * never changed; any other did not take effect as asked.
     */
    private fun lostAnswer(
        service: com.libai4hao.mingji.probe.IProbeService, pkg: String, action: ManageAction,
        resetUpdates: Boolean, before: PackageFacts?
    ): JSONObject {
        val state = runCatching { JSONObject(service.packageState(pkg, false)) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("failure", PackageChangeFailure.UNVERIFIED.name)
        val installed = state.opt("installed") as? Boolean
        val enabled = state.opt("enabled") as? Boolean
        val suspended = state.opt("suspended") as? Boolean
        val reached = when (action) {
            ManageAction.DISABLE -> enabled == false
            ManageAction.ENABLE -> enabled == true
            ManageAction.UNSUSPEND -> suspended == false
            ManageAction.UNINSTALL, ManageAction.REMOVE, ManageAction.REMOVE_SYSTEM -> installed != true
            ManageAction.RESTORE, ManageAction.REINSTALL -> installed == true
        }
        val unchanged = before != null && installed == before.installed && enabled == !before.disabled &&
            suspended == before.suspendedByShell
        val failure = when {
            reached -> PackageChangeFailure.UNVERIFIED
            // The updates were taken off for every user, and the app is still there.
            action == ManageAction.REMOVE_SYSTEM && resetUpdates && installed == true -> PackageChangeFailure.RESET_ONLY
            unchanged -> null
            else -> PackageChangeFailure.NOT_APPLIED
        }
        return JSONObject().put("ok", false).apply { failure?.let { put("failure", it.name) } }
    }

    /**
     * pm disable as root sets the system's own DISABLED state, which the shell cannot set and some
     * phones refuse the shell's DISABLED_USER for; some phones refuse the shell removing their
     * preinstalled apps too. The same commands as the shell's run as root, for this user only, and the
     * monitor then reads the result back. Freeze and enable keep verifying after an uncertain Root response.
     */
    private fun changeAsRoot(service: com.libai4hao.mingji.probe.IProbeService, pkg: String, action: ManageAction): org.json.JSONObject? {
        if (!Management.isPackageName(pkg)) return null
        val user = Process.myUid() / PER_USER_RANGE
        val command = when (action) {
            ManageAction.DISABLE -> "pm disable --user $user $pkg"
            ManageAction.ENABLE -> "pm enable --user $user $pkg"
            ManageAction.REMOVE -> "pm uninstall -k --user $user $pkg"
            ManageAction.RESTORE -> "cmd package install-existing --user $user $pkg"
            else -> return null
        }
        val checkRunning = action == ManageAction.DISABLE || action == ManageAction.REMOVE
        val method = access.method.value
        val rootSelected = method == AccessMethod.ROOT || (method == AccessMethod.SHIZUKU && access.shizuku.refresh().root)
        if (!rootSelected) return null
        val output = access.asRoot(command, ROOT_COMMAND_MS)
        // null means the root request may have timed out or lost its response after execution.
        // Keep this path authoritative: verify the resulting state below, but never fall back to
        // a second shell command while the first root command's outcome is uncertain.
        val result = JSONObject().put("output", output.orEmpty().take(MAX_COMMAND_OUTPUT)).put("root", true)
        output?.let(PackageChangeFailure::fromCommandOutput)?.let { return result.put("ok", false).put("failure", it.name) }
        val state = runCatching { org.json.JSONObject(service.packageState(pkg, checkRunning)) }.getOrNull()
            ?.takeIf { it.has("enabled") }
            ?: return result.put("ok", false).put("failure", PackageChangeFailure.UNVERIFIED.name)
        val installed = state.optBoolean("installed")
        val enabled = state.optInt("enabled", -1)
        val applied = when (action) {
            ManageAction.DISABLE -> installed && Management.isDisabled(enabled)
            ManageAction.ENABLE -> installed && enabled == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            ManageAction.REMOVE -> !installed
            else -> installed
        }
        if (!applied) return result.put("ok", false).put("failure",
            if (output == null) PackageChangeFailure.UNVERIFIED.name else PackageChangeFailure.NOT_APPLIED.name)
        return result.put("ok", true).apply { (state.opt("running") as? Boolean)?.let { put("running", it) } }
    }

    /**
     * Looks for apps frozen from here that the monitor now reads turned on again, records each once,
     * and freezes it again when [UiState.autoRefreeze] is on. Runs at most every few minutes and only
     * while the monitor runs, since only it reads every app's state. The pacing and what is written
     * for each lapse belong to [freezeWatch].
     */
    private suspend fun checkFreezes() {
        val service = probe.service.value ?: return
        val lapsed = freezeWatch.check { pkg -> changePackage(service, pkg, ManageAction.DISABLE)?.optBoolean("ok") == true }
        if (lapsed.isEmpty()) return
        android.util.Log.i(TAG, "freezes lapsed: ${lapsed.size}")
        appsChanged()
        refresh()
    }

    suspend fun appAccess(key: com.libai4hao.mingji.data.AppKey, action: String, permission: String = ""):
        org.json.JSONObject? = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext null
        if (action == "networkDeny" || action == "networkAllow") {
            return@withContext networkManagement.change(key, blocked = action == "networkDeny", expert = local.value.expertMode)
        }
        val service = probe.service.value
        if (service == null) {
            val offline = JSONObject().put("lock", "monitor")
            if (action != "permissions") return@withContext offline
            val info = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull()
                ?.takeIf { it.applicationInfo?.uid == key.uid } ?: return@withContext offline
            val flags = info.requestedPermissionsFlags ?: IntArray(0)
            val rows = info.requestedPermissions.orEmpty().mapIndexed { index, name ->
                JSONObject().put("name", name).put("editable", false)
                    .put("allowed", flags.getOrNull(index)?.let { it and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 })
            }
            return@withContext offline.put("rows", org.json.JSONArray(rows))
        }
        runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, permission, local.value.expertMode)) }.getOrNull()
    }

    /**
     * The permissions among [wanted] that the installed apps declare, and whether each is granted, read
     * by the monitor in one call over every package. A read needs a running monitor; the answer says
     * "lock" instead: "monitor" when none runs, "timeout" when it did not answer in time. Only when
     * [start] is set — a person asking again — is a monitor that is not running started.
     */
    suspend fun permissionOverview(wanted: List<String>, start: Boolean = false): org.json.JSONObject =
        withContext(Dispatchers.IO) {
        val service = (if (start) ensureMonitor() else probe.service.value)
            ?: return@withContext JSONObject().put("lock", "monitor")
        val packages = shellPackages().filter { it.installed }
            // Apps a person installed come first, so a group opens on them rather than on the phone's
            // own services; the monitor answers in this order and the page keeps it within equal counts.
            .sortedWith(compareBy({ it.system }, { it.pkg })).map { it.pkg }
        if (packages.isEmpty() || wanted.isEmpty()) return@withContext JSONObject().put("apps", org.json.JSONArray())
        withTimeoutOrNull(PERMISSION_OVERVIEW_TIMEOUT_MS) {
            runCatching {
                org.json.JSONObject(service.packagePermissions(packages.joinToString(","), wanted.joinToString(",")))
            }.getOrElse { JSONObject().put("lock", "unknown") }
        } ?: JSONObject().put("lock", "timeout")
    }

    /**
     * What Mingji changed and still holds, each read back by the monitor: JSON {"changes":[…]} as
     * IProbeService.ownedChanges returns it, or "lock" instead — "monitor" when none runs, "timeout"
     * when it did not answer in time. A read never starts one.
     */
    suspend fun ownedChanges(): org.json.JSONObject = withContext(Dispatchers.IO) {
        val service = probe.service.value ?: return@withContext JSONObject().put("lock", "monitor")
        withTimeoutOrNull(OWNED_CHANGES_TIMEOUT_MS) {
            runCatching { JSONObject().put("changes", org.json.JSONArray(service.ownedChanges())) }
                .getOrElse { JSONObject().put("lock", "unknown") }
        } ?: JSONObject().put("lock", "timeout")
    }

    /**
     * Which apps hold each of the four special accesses, as IProbeService.specialAccess returns them, or
     * "lock" instead — "monitor" when none runs, "timeout" when it did not answer in time. A read never
     * starts one: these are changed in the system's own settings, so there is nothing to change here.
     */
    suspend fun specialAccess(): org.json.JSONObject = withContext(Dispatchers.IO) {
        val service = probe.service.value ?: return@withContext JSONObject().put("lock", "monitor")
        withTimeoutOrNull(SPECIAL_ACCESS_TIMEOUT_MS) {
            runCatching { org.json.JSONObject(service.specialAccess()) }
                .getOrElse { JSONObject().put("lock", "unknown") }
        } ?: JSONObject().put("lock", "timeout")
    }

    /**
     * How the app may run in the background, as the monitor reads it, or the [action] applied first:
     * "forceStop", "bucketRestrict", "bucketRestore", "batteryRemove", "batteryRestore". A read needs a
     * running monitor, and so does a change: neither starts one, an answer says "lock": "monitor"
     * instead. See [com.libai4hao.mingji.data.AppProfile] and IProbeService.
     */
    suspend fun background(key: com.libai4hao.mingji.data.AppKey, action: String = "background"):
        org.json.JSONObject? = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext null
        val service = if (action == "background") probe.service.value ?: return@withContext JSONObject().put("lock", "monitor")
            else ensureMonitor() ?: return@withContext JSONObject().put("lock", "monitor")
        if (action == "background") {
            // A read that keeps a page waiting is reported as such rather than left pending.
            return@withContext withTimeoutOrNull(BACKGROUND_READ_TIMEOUT_MS) {
                runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, "", local.value.expertMode)) }.getOrNull()
            } ?: JSONObject().put("lock", "timeout")
        }
        runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, "", local.value.expertMode)) }.getOrNull()
    }

    /**
     * The running monitor; null when none is attached. A change never starts one: that would open a
     * session, show the persistent notice and may turn Wireless debugging back on, none of which the
     * user asked for by changing one app.
     */
    private fun ensureMonitor(): com.libai4hao.mingji.probe.IProbeService? = probeService()

    /** Throws away the backup of a deleted app; it can no longer be installed again from here. */
    suspend fun discardBackup(pkg: String) = withContext(Dispatchers.IO) {
        backups.delete(pkg)
        appsChanged()
        refresh()
    }

    /** ADB persistence: the monitor can be started without Wi-Fi, through a local port, until a restart. */
    val adbPersistence: StateFlow<Boolean> get() = pairing.persistenceEnabled

    /** A local port is open for this boot: the monitor can be started without Wi-Fi. */
    val hasLocalAdbPort: Boolean get() = pairing.hasLocalAdbPort

    /** A classic listener opened by an older build still has a saved port for this boot. */
    val localPortClosePending: Boolean get() = pairing.localListenerClosePending

    /** The local port needs USB debugging on as well; null when the phone will not say. */
    fun usbDebuggingEnabled(): Boolean? = pairing.isUsbDebuggingEnabled()

    /** Allows reusing verified loopback ADB. Closing a legacy listener waits for the monitor to stop. */
    fun setAdbPersistence(on: Boolean) {
        if (on) pairing.setPersistenceEnabled(true)
        else scope.launch(Dispatchers.IO) { pairing.disablePersistence() }
    }

    fun setExpertMode(on: Boolean) {
        settings.edit().putBoolean(KEY_EXPERT, on).apply()
        local.update { it.copy(expertMode = on) }
    }

    fun setAutoRefreeze(on: Boolean) {
        settings.edit().putBoolean(KEY_AUTO_REFREEZE, on).apply()
        local.update { it.copy(autoRefreeze = on) }
        if (on) {
            freezeWatch.reset()
            scope.launch(Dispatchers.IO) { checkFreezes() }
        }
    }

    fun setAllowRemovePreinstalled(on: Boolean) {
        settings.edit().putBoolean(KEY_ALLOW_REMOVE, on).apply()
        local.update { it.copy(allowRemovePreinstalled = on) }
    }

    private data class Env(val method: com.libai4hao.mingji.access.AccessMethod, val trust: PairingTrustState,
                           val root: RootShell.State, val shizuku: com.libai4hao.mingji.access.ShizukuState)

    private val env = combine(access.method, pairing.pairingTrustState, access.root.state, access.shizuku.state, ::Env)
    private var networkRetry: Job? = null
    data class NetworkCheck(val pending: Boolean = false, val result: NetworkAdb.Result? = null)

    private var networkCheckJob: Job? = null
    private val _networkCheck = MutableStateFlow(NetworkCheck())
    val networkCheck = _networkCheck.asStateFlow()
    val networkAdbPort: StateFlow<Int?> get() = networkAdb.savedPort
    private val connectionEnv = combine(env, networkAdb.savedPort, networkCheck, ::Triple)

    fun ensureNetworkAdbChecked() {
        if (networkCheck.value.result == null) checkNetworkAdb()
    }

    /** Selecting the method checks the local endpoint without opening an Android authorization prompt. */
    fun checkNetworkAdb(port: Int? = null, authorize: Boolean = false) {
        if (access.method.value != AccessMethod.NETWORK || networkCheck.value.pending) return
        _networkCheck.value = NetworkCheck(pending = true)
        networkCheckJob = scope.launch(Dispatchers.Main.immediate) {
            val result = try {
                networkAdb.use(port, allowAuthorization = authorize)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Network ADB check failed", error)
                NetworkAdb.Result.Unavailable
            }
            if (result is NetworkAdb.Result.Ready) {
                networkAdb.rememberPort(result.port)
                local.update { if (MonitorNoticeRules.isNetworkProblem(it.problem)) it.copy(problem = null) else it }
                resumeInterrupted("network ADB configured")
            }
            _networkCheck.value = NetworkCheck(result = result)
        }
    }

    /** Retry a briefly unavailable local endpoint while this process remains alive. */
    @Synchronized
    private fun scheduleNetworkRetry() {
        if (networkRetry?.isActive == true || store.sessions().none { it.end == null }) return
        networkRetry = scope.launch(Dispatchers.IO) {
            for (pause in listOf(5_000L, 15_000L, 30_000L)) {
                delay(pause)
                if (probe.service.value != null || access.method.value != AccessMethod.NETWORK ||
                    local.value.problem != Problem.NETWORK_UNAVAILABLE) break
                resumeInterrupted("network ADB retry").join()
            }
        }
    }

    val state: StateFlow<UiState> = combine(
        pairing.state, pairing.failure, probe.service, local, connectionEnv
    ) { pairingState, failure, service, l, (e, networkPort, check) ->
        val ready = when (e.method) {
            com.libai4hao.mingji.access.AccessMethod.WIRELESS -> e.trust == PairingTrustState.PAIRED
            AccessMethod.NETWORK -> !check.pending &&
                (check.result is NetworkAdb.Result.Ready || (check.result == null && networkPort != null))
            // Until this run of the app has asked again, a grant from before counts, as it does for
            // starting unattended: otherwise every cold start shows "authorize" for a moment.
            com.libai4hao.mingji.access.AccessMethod.ROOT -> e.root == RootShell.State.READY ||
                (e.root == RootShell.State.UNCHECKED && access.root.wasReady)
            com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> e.shizuku.ready
        }
        val problem = l.problem?.takeUnless { e.shizuku.ready && it.isShizukuReadiness }
        UiState(pairingState, e.trust, failure, service != null, l.busy, l.awaiting > 0 && service == null, problem, l.footprint, l.range,
            l.ledger, l.callTracing, l.session, l.spoolLimitMb, l.window, l.spans, l.live, l.liveApps, l.activity, l.shownRange, l.allowRemovePreinstalled, l.expertMode,
            l.autoRefreeze, l.notices, e.method, ready, e.shizuku, e.root)
    }.stateIn(scope, SharingStarted.Eagerly, UiState())

    /**
     * The collectors run from here, not from an init block above the later properties: on a slow phone
     * the monitor collector's first emission arrived while the constructor was still initialising,
     * and it read a session book that did not exist yet.
     */
    private fun startCollectors() {
        scope.launch(Dispatchers.IO) {
            // What the last run left of the location providers, read off the main thread; it does not
            // replace a read the monitor has already answered.
            runCatching { java.io.File(context.filesDir, LOCATION_PROVIDERS_FILE).readText() }.getOrNull()
                ?.takeIf { providersReadAt == 0L }?.let { locationProviders = readLocationProviders(it) }
        }
        // A fresh pairing connects automatically; continue straight into starting the monitor.
        scope.launch {
            pairing.state.collect { s ->
                if (s != PairingState.CONNECTED || local.value.busy != null) return@collect
                if (probe.service.value == null && access.method.value == AccessMethod.WIRELESS) {
                    startMonitor()
                } else {
                    pairing.disconnect(keepPairingInProgress = true)
                }
            }
        }
        scope.launch {
            // Startup recovery already covers the current transport state.
            pairing.wirelessTransportReady.drop(1).collectLatest { ready ->
                if (!ready || access.method.value != AccessMethod.WIRELESS || !isPaired ||
                    probe.service.value != null) return@collectLatest
                // A previous attempt may still be settling after the network was lost.
                local.first { it.busy == null }
                withContext(Dispatchers.IO) {
                    resumeInterruptedNow("wireless debugging available", requireWirelessTransport = true)
                }
            }
        }
        // Restarting adbd ends every process it started, the monitor among them; ADB persistence waits.
        pairing.adbdRestartAllowed = { probe.service.value == null }
        scope.launch {
            var hadMonitor = false
            probe.service.collect { service ->
                if (service == null) {
                    local.update { l -> l.copy(footprint = null) }
                    if (access.method.value == AccessMethod.NETWORK) networkInterruptionNotified = false
                    showIndicator()
                    // Lost without being stopped from here: try to pick the session up again.
                    if (hadMonitor && local.value.busy != Busy.STOPPING) resumeInterrupted("monitor lost")
                } else {
                    // A start that gave up waiting is answered all the same; it did not fail.
                    local.update { l ->
                        if (MonitorNoticeRules.isProbeStartProblem(l.problem) || MonitorNoticeRules.isNetworkProblem(l.problem) ||
                l.problem?.isShizuku == true
            ) {
                            l.copy(problem = null)
                        } else l
                    }
                    configure(service)
                    scope.launch { networkManagement.onConnected(service) }
                    scope.launch(Dispatchers.IO) {
                        shellCatalog()
                        refresh()
                    }
                    refreshFootprint()
                    refresh()
                }
                hadMonitor = service != null
            }
        }
        scope.launch(Dispatchers.IO) {
            synchronized(shellCatalogRefresh) {
                val cached = shellCatalogJson()
                if (cached?.optBoolean("packagesComplete", true) == true) {
                    runCatching { ShellCatalog.parse(cached) }.getOrNull()?.let(::indexPackages)
                }
            }
            refresh()
        }
        // A session left open by a restart, an update or a monitor that was ended is picked up again
        // whenever the app starts; makers that withhold the update or boot broadcast are covered too.
        resumeInterrupted("app start")
    }

    /** Paired now, read straight from pairing rather than from [state], which may not have caught up. */
    val isPaired: Boolean get() = pairing.pairingTrustState.value == PairingTrustState.PAIRED

    fun startPairing(input: PairingInput): Boolean {
        local.update { it.copy(problem = null) }
        return pairing.startRequiredPairing(input)
    }

    fun cancelPairing() = pairing.stopDiscovery()

    fun preparePairingSettings() = pairing.preparePairingSettings()

    fun cancelInAppPairing() = pairing.stopInAppPairing()

    fun submitInAppPairingCode(code: String): Boolean = pairing.submitInAppPairingCode(code)

    /** Tries the saved pairing again, without touching wireless debugging's own switch. */
    fun retryWirelessConnection() {
        pairing.reconnect(restoreWirelessDebugging = false)
    }

    /**
     * For a problem report: the phone, the way the monitor is started, the monitor's own account (its
     * identity, SELinux context and log) and what failed in reaching it. No recorded events.
     */
    private fun monitorDiagnostics(): String = buildString {
        appendLine("Mingji ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), monitor protocol ${com.libai4hao.mingji.probe.ProbeProtocol.VERSION}")
        appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} " +
            "(API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.DISPLAY}")
        val status = local.value
        appendLine("method=${access.method.value} root=${access.root.state.value} shizuku=${access.shizuku.state.value}")
        appendLine("busy=${status.busy} problem=${status.problem} session open=${store.hasOpenSession()}")
        val service = probe.service.value
        if (service == null) appendLine("monitor: not connected")
        else runCatching { org.json.JSONObject(service.diagnostics()) }.fold(
            onSuccess = { d ->
                appendLine("monitor: uid=${d.optInt("uid")} pid=${d.optInt("pid")} context=${d.optString("context")} " +
                    "up=${d.optLong("uptimeMs") / 1000}s")
                appendLine()
                appendLine("--- monitor log")
                appendLine(d.optString("log").trimEnd())
            },
            onFailure = { appendLine("monitor: connected, but did not answer: ${it.javaClass.simpleName}: ${it.message}") }
        )
        appendLine()
        appendLine("--- report")
        val shown = local.value
        appendLine("range=${shown.range} shown=${shown.shownRange} " +
            "window=${(shown.window.second - shown.window.first) / 60_000} min " +
            "rebuild=${if (rebuilds == 0) "none" else "${rebuildCostMs}ms"} live=${liveCostMs}ms rebuilds=$rebuilds " +
            "sinceRebuild=${if (rebuiltAt == 0L) "none" else "${(System.currentTimeMillis() - rebuiltAt) / 1000}s"}")
        // A build that has not finished says so, rather than reading as a fast one.
        val built = (context.applicationContext as? MingjiApp)?.controllerBuiltMs ?: 0L
        appendLine(if (built > 0L) "controller built in $built ms" else "controller not built yet")
        appendLine()
        appendLine("--- app")
        listOf("$MONITOR_LOG.1", MONITOR_LOG).map { java.io.File(context.filesDir, "logs/$it") }.filter { it.isFile }
            .forEach { append(it.readText()) }
    }.trimEnd() + "\n"

    /** What the pairing log holds, with the state it was written in, for a report. */
    fun pairingDiagnostics(): String = buildString {
        appendLine("Mingji ${BuildConfig.VERSION_NAME} | Android API ${android.os.Build.VERSION.SDK_INT}")
        appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("state=${pairing.state.value.name} trust=${pairing.pairingTrustState.value.name} failure=${pairing.failure.value?.name}")
        append(pairing.pairingDiagnostics())
    }.trimEnd()

    /**
     * When a session is still open but no monitor is connected (after an app update, a restart of the
     * phone, or a monitor that was ended), starts it again the way it was started, so an interruption
     * does not silently end monitoring. A monitor that only lost touch with the app offers itself
     * again within seconds, so this waits a moment first. Only a channel that needs nobody is used:
     * Wireless debugging is not turned on unasked, and a root or Shizuku prompt is not opened.
     * [launched] is given by a receiver holding its broadcast open, and runs once that may be let go.
     */
    fun resumeInterrupted(trigger: String, launched: (() -> Unit)? = null): Job = scope.launch(Dispatchers.IO) {
        resumeInterruptedNow(trigger, launched)
    }

    private suspend fun resumeInterruptedNow(
        trigger: String,
        launched: (() -> Unit)? = null,
        requireWirelessTransport: Boolean = false
    ) {
        // Shown as under way from the first moment, not only once a start goes out.
        var waiting = false
        val stopWaiting = {
            if (waiting) {
                waiting = false
                local.update { it.copy(awaiting = it.awaiting - 1) }
            }
        }
        try {
            if (probe.service.value != null || !store.hasOpenSession()) return
            waiting = local.value.busy == null
            if (waiting) local.update { it.copy(awaiting = it.awaiting + 1) }
            // A monitor restarted by its supervisor, or still offering itself, gets there first. Not while
            // a broadcast is held ([launched]): until it is let go no offer reaches this process, so the
            // start goes out at once and lets it go.
            if (launched == null) withTimeoutOrNull(RESUME_DELAY_MS) { probe.service.first { it != null } }
            val skip = ResumeRules.skipReason(
                running = probe.service.value != null,
                busy = local.value.busy?.name,
                openSession = store.hasOpenSession(),
                requireWirelessTransport = requireWirelessTransport,
                wirelessTransportReady = pairing.wirelessTransportReady.value,
                method = access.method.value,
                unattended = canStartUnattended()
            )
            android.util.Log.i(TAG, "resume ($trigger): ${skip ?: "starting"}")
            if (skip != null) return
            beginMonitorStart(
                restoreWirelessDebugging = false,
                launched = launched ?: {},
                resumeOpenSession = true,
                requireWirelessTransport = requireWirelessTransport
            )
            // The start shows itself from here on.
            stopWaiting()
            // Held until the start is settled, so the process is not let go halfway.
            withTimeoutOrNull(CONNECT_TIMEOUT_MS + START_TIMEOUT_MS) { local.first { it.busy == null } }
        } finally {
            stopWaiting()
            launched?.invoke()
        }
    }

    /**
     * Starts the monitor the chosen way. [launched] runs once the start command has gone out, before
     * waiting for the monitor to answer (or when it never goes out): a broadcast receiver holding its
     * broadcast open must let it go then, since the monitor answers with a broadcast of its own, which
     * the system delivers to this process only after the one held.
     */
    fun startMonitor(restoreWirelessDebugging: Boolean = true, launched: () -> Unit = {}) =
        beginMonitorStart(restoreWirelessDebugging, launched)

    private fun beginMonitorStart(
        restoreWirelessDebugging: Boolean,
        launched: () -> Unit,
        resumeOpenSession: Boolean = false,
        requireWirelessTransport: Boolean = false
    ) {
        // Claimed in one step: a resume and a tap arriving together must not both start one.
        var claimed = false
        local.update { l -> (l.busy == null).also { claimed = it }.let { if (it) l.copy(busy = Busy.STARTING, problem = null) else l } }
        if (!claimed) return launched()
        scope.launch(Dispatchers.IO) {
            val method = access.method.value
            var problem: Problem? = null
            try {
                // Recheck after claiming Busy.STARTING so a finished session cannot be reopened.
                if (resumeOpenSession && !MonitorStartRules.resumeAllowed(
                        hasOpenSession = store.hasOpenSession(),
                        unattended = canStartUnattended(method),
                        method = method,
                        wirelessTransportReady = pairing.wirelessTransportReady.value,
                        requireWirelessTransport = requireWirelessTransport
                    )) return@launch
                if (probe.service.value != null) {
                    openSessionIfNone()
                    return@launch
                }
                problem = when (method) {
                    com.libai4hao.mingji.access.AccessMethod.WIRELESS -> startOverWireless(restoreWirelessDebugging, launched)
                    AccessMethod.NETWORK -> startOverNetwork(launched)
                    com.libai4hao.mingji.access.AccessMethod.ROOT -> startOverRoot(launched)
                    com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> startOverShizuku(launched)
                }
                if (problem == null || probe.service.value != null) openSessionIfNone()
            } finally {
                launched()
                // A monitor that answered after the wait ran out still counts as started.
                val settled = MonitorStartRules.settledProblem(
                    problem, probe.service.value != null, access.method.value != method
                )
                local.update { it.copy(busy = null, problem = settled) }
                when (MonitorStartRules.afterStart(access.method.value, settled)) {
                    MonitorStartRules.Indicator.NONE -> Unit
                    MonitorStartRules.Indicator.SHOW -> showIndicator()
                    MonitorStartRules.Indicator.SHOW_AND_RETRY -> {
                        showIndicator()
                        scheduleNetworkRetry()
                    }
                }
            }
        }
    }

    /** Over Wireless debugging (or its local channel): connect, start, and let ADB go again. */
    private suspend fun startOverWireless(restoreWirelessDebugging: Boolean, launched: () -> Unit): Problem? {
        try {
            if (!pairing.isShellReady) {
                // Not set off (Wi-Fi gone, pairing under way): nothing will connect, so do not wait for it.
                if (!pairing.reconnect(restoreWirelessDebugging = restoreWirelessDebugging)) return Problem.CONNECT
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                    combine(pairing.state, pairing.failure) { state, failure ->
                        state == PairingState.CONNECTED || failure != null
                    }.first { it }
                }
                if (!pairing.isShellReady) return Problem.CONNECT
            }
            val grants = pairing.shell(ownPermissionsCommand()) ?: return Problem.CONNECT
            if (grants.exitCode != 0) android.util.Log.w(TAG, "Wireless ADB optional grants not all applied (exit ${grants.exitCode})")
            val start = pairing.shell(probe.startCommand(probeConfiguration())) ?: return Problem.CONNECT
            if (start.exitCode != 0) {
                android.util.Log.w(TAG, "Wireless ADB probe launch exited with ${start.exitCode}")
                return Problem.START_COMMAND
            }
            launched()
            return waitForProbe()
        } finally {
            // The monitor does not depend on ADB; never keep the session open.
            pairing.disconnect(keepPairingInProgress = true)
        }
    }

    private suspend fun startOverNetwork(launched: () -> Unit): Problem? {
        val previousCheck = networkCheck.value
        var launchExitCode = 0
        val result = try {
            networkAdb.use { shell ->
                val grants = shell.shell(ownPermissionsCommand())
                if (grants.exitCode != 0) android.util.Log.w(TAG, "Network ADB optional grants not all applied (exit ${grants.exitCode})")
                launchExitCode = shell.shell(probe.startCommand(probeConfiguration())).exitCode
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Network ADB could not start the monitor", error)
            return Problem.START
        }
        if (!previousCheck.pending && access.method.value == AccessMethod.NETWORK) {
            _networkCheck.compareAndSet(previousCheck, NetworkCheck(result = result))
        }
        // A ready connection is remembered before the launch result is judged, as before.
        if (result is NetworkAdb.Result.Ready) networkAdb.rememberPort(result.port)
        val failure = MonitorStartRules.networkProblem(result, launchExitCode)
        if (failure != null) {
            if (failure == Problem.START_COMMAND) {
                android.util.Log.w(TAG, "Network ADB probe launch exited with $launchExitCode")
            }
            return failure
        }
        launched()
        return waitForProbe()
    }

    private suspend fun startOverRoot(launched: () -> Unit): Problem? {
        val command = ownPermissionsCommand() + "\n" + probe.startCommand(probeConfiguration(), stopWhenDeveloperOff = false)
        if (!access.root.shell(command, PROBE_SHELL_MS)) return Problem.START
        launched()
        return waitForProbe()
    }

    private suspend fun startOverShizuku(launched: () -> Unit): Problem? {
        val shizuku = access.shizuku
        return manageLock.withLock {
            try {
                when (val identity = shizuku.shell("id -u", PROBE_SHELL_MS)) {
                    is ShizukuShell.Result.Failed -> return@withLock identity.reason.startProblem(Problem.SHIZUKU_SHELL)
                    is ShizukuShell.Result.Completed -> if (identity.exitCode != 0 || identity.output.trim() != "2000") {
                        android.util.Log.w(SHIZUKU_TAG, "Shell identity check failed (exit=${identity.exitCode})")
                        return@withLock Problem.SHIZUKU_SHELL
                    }
                }
                // These optional grants can be refused even when the shell can start the monitor.
                when (val grants = shizuku.shell(ownPermissionsCommand(), PROBE_SHELL_MS)) {
                    is ShizukuShell.Result.Failed -> android.util.Log.w(SHIZUKU_TAG, "Optional grants failed: ${grants.reason}")
                    is ShizukuShell.Result.Completed -> if (grants.exitCode != 0) {
                        android.util.Log.w(SHIZUKU_TAG, "Optional grants exited with ${grants.exitCode}")
                    }
                }
                // Started with root, the monitor keeps running when developer options are off.
                val stopWhenDeveloperOff = !shizuku.refresh().root
                when (val start = shizuku.shell(probe.startCommand(probeConfiguration(), stopWhenDeveloperOff), START_TIMEOUT_MS)) {
                    is ShizukuShell.Result.Failed -> return@withLock start.reason.startProblem(Problem.START_COMMAND)
                    is ShizukuShell.Result.Completed -> if (start.exitCode != 0) {
                        android.util.Log.w(SHIZUKU_TAG, "Probe launch exited with ${start.exitCode}")
                        return@withLock Problem.START_COMMAND
                    }
                }
                launched()
                waitForProbe().also {
                    if (it != null) android.util.Log.w(SHIZUKU_TAG, "Probe did not reply within ${START_TIMEOUT_MS}ms")
                }
            } finally {
                shizuku.release()
            }
        }
    }

    private suspend fun waitForProbe(): Problem? =
        if (withTimeoutOrNull(START_TIMEOUT_MS) { probe.service.first { it != null } } == null) Problem.START_NO_REPLY else null

    /** Whether the chosen way can start the monitor without asking the user anything. */
    private fun canStartUnattended(method: AccessMethod = access.method.value): Boolean =
        MonitorStartRules.canStartUnattended(
            method, isPaired, networkAdb.savedPort.value, access.root.wasReady, access.shizuku.refresh().ready
        )

    private val checkGate = com.libai4hao.mingji.access.AccessCheckGate()

    /** Asks the root manager for root (its own dialog, where supported), or checks whether root was granted. */
    fun authorizeRoot() {
        if (local.value.busy != null || !checkGate.beginRoot()) return
        local.update { it.copy(problem = null) }
        scope.launch(Dispatchers.IO) {
            try {
                access.root.authorize()
            } finally {
                checkGate.endRoot()
            }
        }
    }

    /** Asks Shizuku to let this app use it (Shizuku's own dialog). */
    fun authorizeShizuku() {
        if (!checkGate.beginShizuku()) return
        scope.launch {
            try {
                val ok = access.shizuku.requestAuthorization()
                if (access.method.value != AccessMethod.SHIZUKU) return@launch
                val problem = if (ok) null else access.shizuku.refresh().unavailable?.startProblem()
                local.update {
                    if (problem != null || it.problem?.isShizukuReadiness == true) it.copy(problem = problem) else it
                }
            } finally {
                checkGate.endShizuku()
            }
        }
    }

    fun selectAccess(method: com.libai4hao.mingji.access.AccessMethod) {
        val changed = access.method.value != method
        access.select(method)
        if (changed && method != AccessMethod.NETWORK) {
            networkCheckJob?.cancel()
            _networkCheck.value = NetworkCheck()
        }
        local.update { it.copy(problem = null) }
        when (method) {
            com.libai4hao.mingji.access.AccessMethod.WIRELESS -> Unit
            AccessMethod.NETWORK -> checkNetworkAdb()
            com.libai4hao.mingji.access.AccessMethod.ROOT -> {
                if (checkGate.onSelectRoot(changed, access.root.ready)) authorizeRoot()
            }
            com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> {
                if (checkGate.onSelectShizuku(access.shizuku.refresh())) authorizeShizuku()
            }
        }
    }

    /** Records that the user left Mingji (including via a floating window) while no prompt of ours was running. */
    fun onAppPaused() {
        appVisible = false
        checkGate.onPaused()
    }

    /** Updates Root or Shizuku readiness when returning from a root manager or Shizuku without restarting. */
    fun onAppResumed() {
        appVisible = true
        refreshMonitoringPackages()
        when (access.method.value) {
            com.libai4hao.mingji.access.AccessMethod.WIRELESS, AccessMethod.NETWORK -> checkGate.onResumeWireless()
            com.libai4hao.mingji.access.AccessMethod.ROOT -> {
                if (checkGate.onResumeRoot(access.root.ready)) authorizeRoot()
            }
            com.libai4hao.mingji.access.AccessMethod.SHIZUKU -> {
                val s = access.shizuku.refresh()
                val shouldAsk = checkGate.onResumeShizuku(s)
                if (s.ready) {
                    local.update { if (it.problem?.isShizukuReadiness == true) it.copy(problem = null) else it }
                } else if (shouldAsk) {
                    authorizeShizuku()
                }
            }
        }
        // An open session whose monitor was lost while the app was away is picked up on return.
        resumeInterrupted("app returned")
        // A notice shown as a plain one while the app was in the background can be a foreground service again.
        if (shownSince != null && !MonitorNotificationService.isForeground()) scope.launch(Dispatchers.IO) { reshowIndicator() }
    }

    /** Ends the session; the monitor stops if it runs (after an interruption it may not). */
    fun stopMonitor() {
        if (local.getAndUpdate { if (it.busy == null) it.copy(busy = Busy.STOPPING, problem = null) else it }.busy != null) return
        scope.launch(Dispatchers.IO) {
            // Not a child of this wait: a monitor that hangs instead of failing would otherwise hold the
            // stop for good. Past the limit the stop counts as unconfirmed, and the session can be ended.
            val work = scope.async(Dispatchers.IO) {
                runCatching {
                // The lock is waited for only as long as the stop itself may take: a change that holds it
                // and stopped answering must not leave this stop queued for good. The wait owns the lock:
                // a cancel that lands once the lock is taken still runs the release in the same block.
                withTimeoutOrNull(STOP_TIMEOUT_MS) {
                    manageLock.lock()
                    try {
                        val service = probe.service.value ?: return@withTimeoutOrNull false
                        val partial = syncLock.withLock {
                            val traceIncomplete = service.finishRecording()
                            sync.pullEvents(service)
                            traceIncomplete
                        }
                        service.shutdown()
                        check(withTimeoutOrNull(5_000) { probe.service.first { it == null }; true } == true)
                        partial
                    } finally {
                        manageLock.unlock()
                    }
                } ?: throw java.util.concurrent.TimeoutException("another change holds the management lock")
                }
            }
            val stopped = withTimeoutOrNull(STOP_TIMEOUT_MS) { work.await() }
                ?: Result.failure(java.util.concurrent.TimeoutException("monitor did not finish in ${STOP_TIMEOUT_MS / 1000}s"))
            val problem = stopProblem(answered = stopped.isSuccess, traceIncomplete = stopped.getOrNull() == true)
            if (stopped.isFailure) {
                android.util.Log.w(TAG, "Could not finish monitoring", stopped.exceptionOrNull())
                note("stop not confirmed", stopped.exceptionOrNull())
                local.update { it.copy(busy = null, problem = problem) }
                return@launch
            }
            val now = System.currentTimeMillis()
            sessionBook.endAll(now)
            showSessionChange(opened = false)
            showIndicator()
            local.update { it.copy(busy = null, problem = problem) }
            refresh()
            // Closing a legacy listener can restart adbd, so wait until the session is finished.
            if (probe.service.value == null) runCatching { pairing.closePendingLocalListener() }
        }
    }

    /**
     * After a stop that could not confirm the last records were saved, ends the session all the same:
     * the monitor is asked to stop without waiting for it, and what was saved before is kept. Otherwise
     * a monitor that no longer answers as it should leaves a session that can never be ended.
     */
    fun endAnyway() {
        if (local.getAndUpdate { if (it.busy == null) it.copy(busy = Busy.STOPPING, problem = null) else it }.busy != null) return
        scope.launch(Dispatchers.IO) {
            // Not awaited: the monitor this is for may not answer at all.
            probe.service.value?.let { service ->
                scope.launch(Dispatchers.IO) { runCatching { service.shutdown() }.onFailure { note("shutdown not accepted", it) } }
            }
            note("session ended without confirming the last records")
            val now = System.currentTimeMillis()
            sessionBook.endAll(now)
            showSessionChange(opened = false)
            showIndicator()
            local.update { it.copy(busy = null, problem = Problem.ENDED_UNCONFIRMED) }
            refresh()
        }
    }

    /**
     * The persistent notification follows the monitor: shown while it runs within an open session and
     * the user wants it, removed otherwise. Refreshes correct the timer from newly imported monitor
     * events. When the monitor stops under the open session it was shown for, a notice says so instead.
     */
    @Synchronized
    private fun showIndicator() {
        val open = sessionBook.openSession()
        val running = probe.service.value != null
        val status = local.value
        val on = status.notices.persistent
        val network = access.method.value == AccessMethod.NETWORK
        if (MonitorNoticeRules.clearsInterruptionFlag(running, open != null, on)) networkInterruptionNotified = false
        val session = open?.takeIf { running && on }
        if (session == null) {
            if (shownSince != null) {
                MonitorNotificationService.hide(context)
                if (MonitorNoticeRules.postsStopNotice(
                        network, on, open != null, running, shownSince, open?.start,
                        stopping = status.busy == Busy.STOPPING
                    )) {
                    MonitorNotice.postInterrupted(context)
                }
                shownSince = null
            }
            // At boot there may be no previous running notification. Only notify once the
            // unattended recovery has failed, and deduplicate later retries of this interruption.
            if (MonitorNoticeRules.postsInterruption(
                    network, on, open != null, running, status.busy != null,
                    networkInterruptionNotified, status.problem
                )) {
                networkInterruptionNotified =
                    MonitorNotice.postInterrupted(context, MonitorNoticeRules.interruptionMessage(status.problem))
            }
        } else {
            MonitorNotice.cancelInterrupted(context)
            val since = session.start
            val base = noticeChronometerBase(session)
            if (since == shownSince) {
                MonitorNotificationService.update(context, since) { it.copy(chronometerBase = base) }
            } else {
                // A foreground service may be refused while the app is in the background: the notice is
                // then shown as a plain one, which keeps the stop button, and is made a foreground
                // service again the next time the app is in use.
                val notice = MonitorNotice.Running(since, base, noticeSummary(since))
                if (!MonitorNotificationService.show(context, notice)) MonitorNotificationService.showPlain(context, notice)
                shownSince = since
            }
        }
        if (open == null || !on) MonitorNotice.cancelInterrupted(context)
        if (open == null) MonitorNotice.cancelAlerts(context)
        followNotices()
    }

    @Volatile private var shownSince: Long? = null
    @Volatile private var networkInterruptionNotified = false

    /** Posts the notification again, for when it was posted before notifications were allowed. */
    fun reshowIndicator() {
        shownSince = null
        networkInterruptionNotified = false
        scope.launch(Dispatchers.IO) { showIndicator() }
    }

    fun setNoticePersistent(on: Boolean) = setNotices(local.value.notices.copy(persistent = on))

    fun setNoticeSummary(on: Boolean) = setNotices(local.value.notices.copy(summary = on))

    fun setNoticeAlerts(on: Boolean) = setNotices(local.value.notices.copy(alerts = on))

    private fun setNotices(notices: Notices) {
        val before = local.value.notices
        settings.edit().putBoolean(KEY_NOTICE_PERSISTENT, notices.persistent).putBoolean(KEY_NOTICE_SUMMARY, notices.summary)
            .putBoolean(KEY_NOTICE_ALERTS, notices.alerts).apply()
        local.update { it.copy(notices = notices) }
        scope.launch(Dispatchers.IO) {
            // Alerts turned on are for what comes next: everything raised so far counts as seen.
            if (notices.alerts && !before.alerts) store.sessions().firstOrNull { it.end == null }?.let { open ->
                markAlerted(open.start, AttentionAlerts.keys(sessionReport(open.start).attention))
            }
            if (!notices.alerts) MonitorNotice.cancelAlerts(context)
            showIndicator()
            // The summary appears or goes at once, not at the next pull.
            if (notices.summary != before.summary) shownSince?.let { since ->
                val summary = noticeSummary(since)
                MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
            }
        }
    }

    /** The summary for the notification of the session that began at [since], when the user wants one. */
    private fun noticeSummary(since: Long): NoticeSummary? =
        if (local.value.notices.summary) NoticeSummary.of(sessionReport(since), System.currentTimeMillis()) else null

    /** The chronometer uses elapsed realtime, seeded with the same covered duration as the session UI. */
    private fun noticeChronometerBase(session: MingjiStore.Session): Long {
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        return elapsed - coverage(session, now).coveredMs
    }

    /**
     * The report of the open session that began at [since]: the one on screen when it covers that
     * session and is fresh, else built for the purpose.
     */
    private fun sessionReport(since: Long): Report {
        val l = local.value
        val now = System.currentTimeMillis()
        val ledger = l.ledger
        if (ledger != null && l.range == Range.SESSION && l.session?.session?.start == since && l.session?.latest == true &&
            now - rebuiltAt < NOTICE_INTERVAL_MS) return ledger
        return builder.report(since, now)
    }

    @Volatile private var appVisible = false
    private var noticeJob: kotlinx.coroutines.Job? = null

    /**
     * While the persistent notification is shown and its summary or alerts are wanted, the record is
     * pulled about once a minute when the screen is on (the app's own pages pull it while open), and
     * the notifications follow it. Nothing is pulled while the screen is off.
     */
    @Synchronized
    private fun followNotices() {
        val wanted = shownSince != null && local.value.notices.live
        if (!wanted) {
            noticeJob?.cancel()
            noticeJob = null
        } else if (noticeJob?.isActive != true) {
            noticeJob = scope.launch(Dispatchers.IO) {
                while (true) {
                    kotlinx.coroutines.delay(noticeIntervalMs)
                    runCatching { updateNotices() }.onFailure { android.util.Log.w(TAG, "notice update failed", it) }
                }
            }
        }
    }

    private val power = context.getSystemService(android.os.PowerManager::class.java)
    @Volatile private var noticeIntervalMs = NOTICE_INTERVAL_MS

    private suspend fun updateNotices() {
        val since = shownSince ?: return
        if (power?.isInteractive == false) return
        val service = probe.service.value ?: return
        val started = System.currentTimeMillis()
        syncLock.withLock {
            if (!appVisible) {
                configure(service)
                pendingLive = pullLiveChanges(service) || pendingLive
            }
            val report = sessionReport(since)
            val notices = local.value.notices
            if (notices.summary) {
                val summary = NoticeSummary.of(report, System.currentTimeMillis())
                MonitorNotificationService.update(context, since) { it.copy(summary = summary) }
            }
            if (notices.alerts) alert(since, report)
        }
        // A long session costs more to summarize; give the phone a breather in proportion.
        noticeIntervalMs = maxOf(NOTICE_INTERVAL_MS, (System.currentTimeMillis() - started) * 20)
    }

    /** Alerts the apps newly raised in the session that began at [since], once each per item. */
    private fun alert(since: Long, report: Report) {
        val notify = attentionRules.items.filter { it.notify }.map { it.id }.toSet()
        val fresh = AttentionAlerts.fresh(report.attention, notify, alerted(since))
        if (fresh.isEmpty()) return
        fresh.forEach { item ->
            report.attention.firstOrNull { it.id == item.id }?.let { MonitorNotice.postAlert(context, it, item.apps) }
        }
        markAlerted(since, alerted(since) + AttentionAlerts.keys(fresh))
    }

    /** What was alerted in the session that began at [since]; kept for the latest session only. */
    private fun alerted(since: Long): Set<String> =
        if (settings.getLong(KEY_ALERTED_SESSION, 0L) == since) settings.getStringSet(KEY_ALERTED, null).orEmpty() else emptySet()

    private fun markAlerted(since: Long, keys: Set<String>) {
        settings.edit().putLong(KEY_ALERTED_SESSION, since).putStringSet(KEY_ALERTED, keys).apply()
    }

    /** Starting begins a session; resuming after an interruption continues the open one. */
    private fun openSessionIfNone() {
        if (!sessionBook.open(System.currentTimeMillis())) return
        // Shown as running at once: the first sync imports the system's history and can take a while.
        showSessionChange(opened = true)
        scope.launch(Dispatchers.IO) {
            syncLock.withLock { rebuild() }
            refresh()
        }
    }

    /** Every session, newest first, for the monitoring record. */
    suspend fun sessions(): List<SessionView> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        store.sessions().mapIndexed { i, s -> SessionView(s, coverage(s, now), now, latest = i == 0) }
    }

    fun selectSession(id: Long) {
        local.update { it.copy(range = Range.SESSION, selected = id) }
        refresh()
    }

    /** Pulls what the monitor recorded (when it runs) and rebuilds the report from the store. */
    fun refresh() {
        scope.launch(Dispatchers.IO) {
            syncLock.withLock {
                probe.service.value?.let { service ->
                    configure(service)
                    runCatching { sync.sync(service) }.onFailure { android.util.Log.w(TAG, "sync failed", it); note("sync failed", it) }
                    refreshLocationProviders(service)
                }
                rebuild()
            }
            checkFreezes()
        }
    }

    /**
     * Called every few seconds while the app is on screen: pulls what the monitor recorded since and,
     * only when something new came in, rebuilds the report, so every view follows a running session.
     * Skipped while another refresh is under way.
     */
    suspend fun refreshLive() = withContext(Dispatchers.IO) {
        val service = probe.service.value ?: return@withContext
        if (!syncLock.tryLock()) return@withContext
        try {
            configure(service)
            pendingLive = pullLiveChanges(service) || pendingLive
            refreshLocationProviders(service)
            // A long range costs more to rebuild; give the phone a breather in proportion.
            if (MonitorRefreshRules.rebuildLive(
                    pendingLive, scrollingTimelines.isNotEmpty(),
                    System.currentTimeMillis() - rebuiltAt, rebuildCostMs
                )) rebuild()
        } finally {
            syncLock.unlock()
        }
        checkFreezes()
    }

    private fun pullLiveChanges(service: com.libai4hao.mingji.probe.IProbeService): Boolean =
        runCatching { sync.sync(service) }.onFailure { android.util.Log.w(TAG, "sync failed", it); note("sync failed", it) }.getOrDefault(false)

    private val scrollingTimelines = java.util.concurrent.ConcurrentHashMap.newKeySet<Any>()

    /** Collecting and storing keep running while the UI is busy moving through older records. */
    internal fun timelineScrolling(owner: Any, scrolling: Boolean) {
        if (scrolling) scrollingTimelines.add(owner) else scrollingTimelines.remove(owner)
    }

    private class Built(val report: Report, val window: Pair<Long, Long>, val spans: List<LongRange>, val activity: Activity)

    /**
     * Sessions open and end only here, and it counts both; a report begun before the latest change is not shown.
     */
    private val sessionBook = SessionBook(
        sessions = { store.sessions() },
        startSession = { t -> store.startSession(t) },
        endSession = { id, t -> store.endSession(id, t) }
    )

    /**
     * Shows a session just opened or ended at once, before its report: that is rebuilt under syncLock,
     * which a sync or another range's rebuild may hold for seconds, and until then the start or stop
     * seemed to have done nothing.
     */
    private fun showSessionChange(opened: Boolean) {
        val now = System.currentTimeMillis()
        val latest = chosenSession(now, selected = null)
        local.update {
            when {
                // The opened session's range, empty until its first report: it is shown as running.
                opened -> it.copy(range = Range.SESSION, selected = null, session = latest, ledger = null,
                    window = now to now, spans = emptyList(), live = null, liveApps = 0, activity = null,
                    shownRange = Range.SESSION)
                it.selected == null -> it.copy(session = latest)
                // Another session is on show: only the report of the one just ended changes.
                else -> it
            }
        }
    }

    private fun build(range: Range, session: SessionView?, now: Long): Built {
        val window = window(session, now, range)
        val report = builder.report(window.first, window.second, reuseGroups = true)
        val spans = store.sessions().filter { it.start < window.second && (it.end ?: now) > window.first }
            .flatMap { coverage(it, now).spans }.sortedBy { it.first }
        val activity = Activity.of(report.timeline, report.attention, report.apps, window.first, window.second, spans,
            report.systemSlots, routineKinds = report.routineKinds)
        return Built(report, window, spans, activity)
    }

    private fun rebuild() {
        val now = System.currentTimeMillis()
        val changes = sessionBook.changesSoFar
        // Records are kept for the longest range shown, rolling; older ones go once an hour.
        if (MonitorRefreshRules.pruningDue(now, prunedAt)) {
            runCatching { store.prune(daysEndingToday(now, KEPT_DAYS)) }
                .onFailure { android.util.Log.w(TAG, "old records not removed", it) }
            prunedAt = now
        }
        val requested = local.value
        val range = requested.range
        val selected = requested.selected
        val session = chosenSession(now, selected)
        val current = build(range, session, now)
        val window = current.window
        // The open session, for the running monitor's card: the same curve as the session range shows.
        val open = store.sessions().firstOrNull()?.takeIf { it.end == null }
        val live = when {
            // Nothing was built apart this time: the figure says so, instead of keeping the last one.
            open == null -> {
                liveCostMs = 0L
                null
            }
            MonitorRefreshRules.liveIsShown(true, range, selected) -> {
                liveCostMs = 0L
                current
            }
            // A second, full report of the open session, kept only for the card's two figures and its
            // curve: timed apart from the range's own report, since it is the one that can be dropped.
            else -> {
                val startedAt = System.currentTimeMillis()
                build(Range.SESSION, SessionView(open, coverage(open, now), now, latest = true), now)
                    .also { liveCostMs = System.currentTimeMillis() - startedAt }
            }
        }
        local.update {
            // A session opened or ended meanwhile: the rebuild that follows it shows the report.
            if (!MonitorRefreshRules.rebuildStillApplies(
                    it.range, it.selected, range, selected, changes, sessionBook.changesSoFar
                )) {
                it
            } else {
                it.copy(ledger = current.report, session = session, window = window, spans = current.spans,
                    live = live?.activity, liveApps = live?.report?.apps?.count { a -> a.accesses + a.calls > 0 || a.systemTotal > 0 } ?: 0,
                    activity = current.activity, shownRange = range)
            }
        }
        rebuiltAt = System.currentTimeMillis()
        rebuildCostMs = rebuiltAt - now
        rebuilds++
        pendingLive = false
        showIndicator()
    }

    // Kept under syncLock.
    private var prunedAt = 0L
    private var rebuiltAt = 0L
    private var rebuildCostMs = 0L
    private var liveCostMs = 0L
    private var rebuilds = 0
    private var pendingLive = false

    /** Most space the monitor's spool may use while the app is not opened; 0 means no limit. */
    fun setSpoolLimit(mb: Int) {
        settings.edit().putInt(KEY_SPOOL_MB, mb).apply()
        local.update { it.copy(spoolLimitMb = mb) }
        val service = probe.service.value ?: return
        scope.launch(Dispatchers.IO) { configure(service) }
    }

    private fun probeConfiguration(): String = rules.monitorConfig(local.value.callTracing, local.value.spoolLimitMb,
        monitoringExclusions.value.toJson())

    @Synchronized
    private fun configure(service: com.libai4hao.mingji.probe.IProbeService) {
        val config = probeConfiguration()
        if (configuredService === service && sentConfig == config) return
        runCatching { service.configure(config) }.onSuccess {
            configuredService = service
            sentConfig = config
        }.onFailure { android.util.Log.w(TAG, "probe configuration failed", it); note("monitor configuration failed", it) }
    }

    fun setRange(range: Range) {
        local.update { it.copy(range = range, selected = if (range == Range.SESSION) it.selected else null) }
        refresh()
    }

    suspend fun detail(key: AppKey): AppDetail = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val (from, to) = window(chosenSession(now), now)
        builder.detail(key, from, to)
    }

    /** The picked session, or else the latest; null before the first session. */
    private fun chosenSession(now: Long, selected: Long? = local.value.selected): SessionView? {
        val all = store.sessions()
        val picked = selected?.let { id -> all.firstOrNull { it.id == id } } ?: all.firstOrNull() ?: return null
        return SessionView(picked, coverage(picked, now), now, latest = picked.id == all.first().id)
    }

    private fun coverage(s: MingjiStore.Session, now: Long) =
        Coverage.compute(s.start, s.end, store.monitorEvents(s.start - Coverage.MAX_GAP_MS, s.end ?: now), now)

    /** The time the report covers: one session, or a span reaching back from now. */
    private fun window(session: SessionView?, now: Long, range: Range = local.value.range): Pair<Long, Long> =
        reportWindow(range, session, now, KEPT_DAYS)

    /**
     * Writes the record of [range] (null: everything kept) to [uri] as a zip of CSV files; see
     * [LogExport]. [label] and [name] give app names and texts in the language the user sees.
     */
    suspend fun export(
        uri: android.net.Uri,
        range: Range?,
        readme: String,
        label: (AppKey) -> String,
        name: (prefix: String, id: String) -> String?,
        only: AppKey? = null
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val (from, to) = if (range == null) 0L to now else window(chosenSession(now), now, range)
            val sessions = store.sessions().filter { s -> s.start <= to && (s.end ?: now) >= from }
                .map { LogExport.SessionRow(it, coverage(it, now)) }
            val pairingLog = java.io.File(context.filesDir, "logs/adb.log").takeIf { it.isFile }?.readBytes()
            // What the phone says about the app, alongside its records: the two are kept apart in the zip.
            val profile = only?.pkg?.let { AppProfile.read(context.packageManager, it) }
            context.contentResolver.openOutputStream(uri)!!.use { out ->
                LogExport(store, label, name).write(out, from, to, builder.report(from, to), sessions, readme,
                    listOfNotNull(pairingLog?.let { "pairing.log" to it }, "monitor.txt" to monitorDiagnostics().toByteArray()).toMap(),
                    only, profile)
            }
        }.onFailure { android.util.Log.w(TAG, "export failed", it) }.isSuccess
    }

    fun unpair() {
        pairing.resetPairing()
        local.update { it.copy(problem = null) }
    }

    private fun refreshFootprint() {
        val service = probe.service.value ?: return
        scope.launch(Dispatchers.IO) {
            val footprint = runCatching { ProbeJson.footprint(service.footprint()) }.getOrNull()
            local.update { it.copy(footprint = footprint) }
        }
    }

    /**
     * These grants change only this app: restoring Wireless debugging later and reading per-app traffic.
     * Any of them can be refused where the phone keeps the shell from granting it, and the monitor starts
     * either way; the code only says that not all of them were applied.
     */
    private fun ownPermissionsCommand(): String {
        val pkg = context.packageName
        return "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS; " +
            "appops set $pkg GET_USAGE_STATS allow" +
            (if (definesPermission(GET_INSTALLED_APPS)) "; pm grant $pkg $GET_INSTALLED_APPS" else "")
    }

    private fun definesPermission(name: String) = runCatching { context.packageManager.getPermissionInfo(name, 0) }.isSuccess

    private companion object {
        /** Days of records kept, the longest range shown included. */
        const val KEPT_DAYS = 30
        /** How often old records are dropped; the store is opened most days, so this is enough. */
        const val TAG = "MingjiSync"
        const val MONITOR_LOG = "monitor.log"
        const val SHIZUKU_TAG = "MingjiShizuku"
        const val KEY_SPOOL_MB = "spool_limit_mb"
        const val KEY_ALLOW_REMOVE = "allow_remove_preinstalled"
        const val KEY_EXPERT = "expert_mode"
        const val DEFAULT_SPOOL_MB = 256
        const val CONNECT_TIMEOUT_MS = 30_000L
        const val RESUME_DELAY_MS = 3_000L
        const val START_TIMEOUT_MS = 15_000L
        const val PROBE_SHELL_MS = 30_000L
        /** A background read runs three platform commands, each bounded on the monitor's side; this bounds the page. */
        const val BACKGROUND_READ_TIMEOUT_MS = 60_000L
        /** One package-manager pass over every installed app, on a phone with several hundred of them. */
        const val PERMISSION_OVERVIEW_TIMEOUT_MS = 30_000L
        /** Reading back each change reads one app's grants and state per entry, a command or two each. */
        const val OWNED_CHANGES_TIMEOUT_MS = 60_000L
        /** Three app-ops queries per access over the whole phone, plus one package list. */
        const val SPECIAL_ACCESS_TIMEOUT_MS = 30_000L
        const val SHELL_PACKAGES_FILE = "shell_packages.json"
        const val LOCATION_PROVIDERS_FILE = "location_providers.json"
        const val PROVIDERS_MAX_AGE_MS = 10 * 60_000L

        /** The packages of a monitor's location-provider list; empty for none or anything unreadable. */
        fun readLocationProviders(json: String?): Set<String> = runCatching {
            val a = org.json.JSONArray(json ?: return emptySet())
            (0 until a.length()).map { a.getJSONObject(it).getString("pkg") }.toSet()
        }.getOrDefault(emptySet())
        const val SHELL_LIST_MAX_AGE_MS = 60_000L
        const val ROOT_COMMAND_MS = 60_000L
        /** How long a change waits for another one to finish; past it the change is not attempted at all. */
        const val MANAGE_LOCK_TIMEOUT_MS = 120_000L
        const val MAX_COMMAND_OUTPUT = 4_000
        const val PER_USER_RANGE = 100_000
        const val KEY_AUTO_REFREEZE = "auto_refreeze"
        const val KEY_NOTICE_PERSISTENT = "notice_persistent"
        const val KEY_NOTICE_SUMMARY = "notice_summary"
        const val KEY_NOTICE_ALERTS = "notice_alerts"
        const val KEY_ALERTED_SESSION = "alerted_session"
        const val KEY_ALERTED = "alerted"
        /** How often the notifications follow the record in the background, at the least. */
        const val NOTICE_INTERVAL_MS = 60_000L
        /** The app-list permission some phone makers add; granted where the phone defines it. */
        const val GET_INSTALLED_APPS = "com.android.permission.GET_INSTALLED_APPS"
    }

    /** Last of all, once every property above exists. */
    init {
        startCollectors()
    }
}

internal fun ShizukuFailure.startProblem(commandProblem: MonitorController.Problem = MonitorController.Problem.START_COMMAND): MonitorController.Problem =
    when (this) {
        ShizukuFailure.CONNECTION -> MonitorController.Problem.SHIZUKU_CONNECTION
        ShizukuFailure.AUTHORIZATION -> MonitorController.Problem.SHIZUKU_AUTHORIZATION
        ShizukuFailure.UNSUPPORTED -> MonitorController.Problem.SHIZUKU_UNSUPPORTED
        ShizukuFailure.SERVICE -> MonitorController.Problem.SHIZUKU_SERVICE
        ShizukuFailure.COMMAND -> commandProblem
    }

/**
 * How long a stop waits for the monitor to save its last records and go. Past it the stop counts as
 * unconfirmed, and the session can still be ended.
 */
internal const val STOP_TIMEOUT_MS = 30_000L

/**
 * What a stop attempt leaves the session with, decided only by whether the monitor answered within
 * [STOP_TIMEOUT_MS] and whether it could close the trace.
 *
 * A monitor that does not answer leaves the session running: the records already saved stay, the stop
 * button retries, and [MonitorController.Problem.STOP] is what makes the card offer ending anyway. A
 * monitor that answers ends the session, and says so when the trace was cut.
 */
internal fun stopProblem(answered: Boolean, traceIncomplete: Boolean): MonitorController.Problem? = when {
    !answered -> MonitorController.Problem.STOP
    traceIncomplete -> MonitorController.Problem.STOP_PARTIAL
    else -> null
}

/** Whether the card offers to end the session anyway: only after a stop the monitor did not confirm. */
internal val MonitorController.Problem?.allowsEndAnyway: Boolean
    get() = this == MonitorController.Problem.STOP

/**
 * How a change ended, from the failure name the monitor reported. [MonitorController.ManageStatus.FAILED]
 * means either that no name came back or that it was one this app does not know.
 */
internal fun manageStatusFor(failure: String?): MonitorController.ManageStatus = when (failure) {
    PackageChangeFailure.PERMISSION_DENIED.name -> MonitorController.ManageStatus.PERMISSION_DENIED
    PackageChangeFailure.NOT_APPLIED.name -> MonitorController.ManageStatus.NOT_APPLIED
    PackageChangeFailure.UNVERIFIED.name -> MonitorController.ManageStatus.UNVERIFIED
    PackageChangeFailure.BACKUP_UNVERIFIED.name -> MonitorController.ManageStatus.BACKUP_TAMPERED
    PackageChangeFailure.RESET_ONLY.name -> MonitorController.ManageStatus.RESET_ONLY
    PackageChangeFailure.VENDOR_BLOCKED.name -> MonitorController.ManageStatus.VENDOR_BLOCKED
    PackageChangeFailure.POLICY_BLOCKED.name -> MonitorController.ManageStatus.POLICY_BLOCKED
    else -> MonitorController.ManageStatus.FAILED
}
