// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.util.ignoringFailure
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.core.content.edit
import com.libai4hao.mingji.adb.AirModePairingManager
import com.libai4hao.mingji.adb.AirModePairingManager.PairingState
import com.libai4hao.mingji.adb.AirModePairingManager.PairingInput
import com.libai4hao.mingji.adb.AirModePairingManager.PairingTrustState
import com.libai4hao.mingji.adb.AirPairingFailure
import com.libai4hao.mingji.adb.NetworkAdb
import com.libai4hao.mingji.access.AccessMethod
import com.libai4hao.mingji.access.RootShell
import com.libai4hao.mingji.access.ShizukuFailure
import com.libai4hao.mingji.access.unavailable
import com.libai4hao.mingji.data.AppBackups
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
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiSync
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.Report
import com.libai4hao.mingji.data.AppDetail
import com.libai4hao.mingji.data.Coverage
import com.libai4hao.mingji.data.Activity
import com.libai4hao.mingji.data.LogExport
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.AppKinds
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.Capability
import com.libai4hao.mingji.data.ChangeAudit
import com.libai4hao.mingji.data.CollectionProfile
import com.libai4hao.mingji.data.Freezes
import com.libai4hao.mingji.data.FreezeWatch
import com.libai4hao.mingji.data.recordedAppChangeTime
import com.libai4hao.mingji.probe.PackageChangeFailure
import com.libai4hao.mingji.probe.ProbeClient
import com.libai4hao.mingji.probe.ProbeProtocol
import com.libai4hao.mingji.dns.DomainVpnService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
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
    private val store: MingjiStorage,
    val access: com.libai4hao.mingji.access.Access,
    private val monitoring: MonitoringPreferences,
    /** The live monitor handle; tests hand in a fake state and service without a probe process. */
    private val probeState: StateFlow<com.libai4hao.mingji.probe.IProbeService?> = probe.service,
    private val probeService: () -> com.libai4hao.mingji.probe.IProbeService? = { probeState.value }
) {
    private val effectRules by lazy { com.libai4hao.mingji.data.EffectsRules.load(context) }
    private val lastUpdateCapture = java.util.concurrent.atomic.AtomicLong(0L)
    private val startedAtElapsed = SystemClock.elapsedRealtime()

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
        val profile: CollectionProfile = CollectionProfile.DEFAULT,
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
        /** True while the chosen range or session has not been built yet: a switch is waiting for its report. */
        val switching: Boolean = false,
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
        val root: RootShell.State = RootShell.State.UNCHECKED,
        /** What this phone and the current configuration let the monitor see, as last checked. */
        val capability: Capability.Report? = null,
        /** The capability panel is open (the first check opens it once, the home line opens it again). */
        val capabilityPanel: Boolean = false,
        /** Cards and alerts from the hourly summary; [ledger] is the detailed report, built on demand. */
        val summary: Report? = null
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

    internal data class Local(
        val footprint: Footprint? = null,
        val range: Range = Range.SESSION,
        val ledger: Report? = null,
        val profile: CollectionProfile = CollectionProfile.DEFAULT,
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
        val shownSelected: Long? = null,
        val allowRemovePreinstalled: Boolean = false,
        val expertMode: Boolean = false,
        val autoRefreeze: Boolean = false,
        val notices: Notices = Notices(),
        val capability: Capability.Report? = null,
        val capabilityPanel: Boolean = false,
        val summary: Report? = null,
        /** Whether a screen showing detail records currently wants [ledger] rebuilt. */
        val detailWanted: Boolean = true
    )

    private val settings = context.getSharedPreferences("mingji_settings", Context.MODE_PRIVATE)
    @Volatile private var inventoryByUid: Map<Int, List<String>> = emptyMap()
    private val owners = PackageOwners(context.packageManager, catalogPackages = { inventoryByUid[it].orEmpty() })
    private val spoolDecoder by lazy { com.libai4hao.mingji.data.SpoolDecryptor.keystore() }
    private val spoolKey by lazy { com.libai4hao.mingji.data.SpoolDecryptor.publicKeyBase64() }
    private val sync = MingjiSync(store, rules, onFailure = { what, error -> note(what, error) })
        .also { it.decoder = spoolDecoder }
    val monitoringExclusions = monitoring.exclusions
    internal val networkManagement = NetworkManagement(context) { probeService() }
    private val usage = NetworkUsage(context)
    private val appKinds = AppKinds(context.packageManager)

    private val attentionRules = AttentionRules.load(context)
    private val syncState = MonitorSyncState()
    private val lifecycle = MonitorLifecycle(scope)
    private val reportFlow: MonitorReportFlow by lazy {
        MonitorReportFlow(
            filesDir = context.filesDir, store = store, rules = rules, owners = owners, usage = usage,
            appKinds = appKinds, attentionRules = attentionRules, monitoringExclusions = monitoringExclusions,
            syncState = syncState, sessionBook = sessionBook, local = local,
            showIndicator = { noticeFlow.showIndicator() },
            expectations = { store.expectations().map { it.pkg to it.item }.toSet() },
            note = ::note
        )
    }
    private val noticeFlow: MonitorNoticeFlow by lazy {
        MonitorNoticeFlow(
            context = context, scope = scope, settings = settings, store = store, attentionRules = attentionRules,
            lifecycle = lifecycle, syncState = syncState, local = local, sessionBook = sessionBook,
            reportFlow = reportFlow, networkMethod = { access.method.value == AccessMethod.NETWORK },
            probeService = probeService, configure = ::configure,
            pullLiveChanges = { service, history -> pullLiveChanges(service, history) }
        )
    }
    private val sessionFlow: MonitorSessionFlow by lazy {
        MonitorSessionFlow(
            scope = scope, lifecycle = lifecycle, syncState = syncState, pairing = pairing,
            networkAdb = networkAdb, probe = probe, access = access, store = store, sync = sync,
            manageLock = manageLock, probeState = probeState, probeService = probeService,
            probeConfiguration = ::probeConfiguration, ownPermissionsCommand = ::ownPermissionsCommand,
            openSessionIfNone = ::openSessionIfNone, showIndicator = ::showIndicator,
            endSession = { now -> sessionBook.endAll(now) }, showSessionChanged = ::showSessionChange,
            refresh = { refresh(forceRebuild = true) }, note = ::note
        )
    }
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
        // Everything is collected by default; the collection profile decides what the monitor
        // traces (call tracing, per-connection bytes) and how often it reads the connection table.
        profile = CollectionProfile.ofId(settings.getString(KEY_PROFILE, null)),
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
        syncState.withLock {
            val uid = installedUid(pkg) ?: key.uid
            saveMonitoringExclusions(monitoringExclusions.value.set(pkg, uid, excluded, System.currentTimeMillis()))
        }
    }

    fun refreshMonitoringPackages() {
        if (monitoringExclusions.value.active.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            syncState.withLock {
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

    /** Called under the sync lock, so an import cannot commit against an older policy. */
    private fun saveMonitoringExclusions(next: com.libai4hao.mingji.probe.MonitoringExclusions): Boolean {
        if (next === monitoringExclusions.value) return true
        if (!monitoring.save(next)) return false
        reportFlow.invalidateCache()
        MonitorNotice.cancelAlerts(context)
        probeService()?.let(::configure)
        DomainVpnService.refresh(context)
        rebuildReport()
        noticeFlow.refreshSummaryIfShown()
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

    private val catalog = ShellCatalogCache(context.filesDir, { probeService() }, ::indexPackages)
    private fun shellPackages(): List<ShellPackage> = catalog.packages()
    private fun shellCatalog(): ShellCatalog = catalog.read()
    private fun keptShellCatalog(): ShellCatalog = catalog.kept()
    private fun keptShellPackages(): List<ShellPackage> = catalog.keptPackages()

    private fun indexPackages(catalog: ShellCatalog) {
        inventoryByUid = catalog.packages.filter { it.installed && it.uid >= 0 }.groupBy({ it.uid }, { it.pkg })
    }

    /** Whether the Apps tab should ask the running monitor again (see [ShellCatalogCache.stale]). */
    fun shellListStale(): Boolean = catalog.stale()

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
        unconfirmedUnfreezeAt = { pkg -> store.latestUnconfirmedUnfreeze(pkg) },
        shellListStale = { catalog.invalidateAge() },
        record = { t, uid, pkg, event ->
            runCatching { store.insertPackageEvent(t, uid, pkg, event) }
                .onFailure { android.util.Log.w(TAG, "package event not recorded", it); note("package event not recorded", it) }
        },
        audit = { row ->
            runCatching { store.insertUserAction(row) }
                .onFailure { android.util.Log.w(TAG, "audit row not recorded", it); note("audit row not recorded", it) }
        }
    )

    private val manageFlow = MonitorManageFlow(
        context = context, store = store, access = access, backups = backups, lock = manageLock,
        lockTimeoutMs = MANAGE_LOCK_TIMEOUT_MS, managed = ::managedNow, ensureMonitor = ::ensureMonitor,
        shellPackages = ::shellPackages, invalidateCatalog = { catalog.invalidateAge() },
        appsChanged = ::appsChanged, refresh = { refresh(forceRebuild = true) }
    )

    /**
     * Carries out [action] on [pkg] through the monitor, which alone may change packages, and
     * records it. A monitor that is not running is left that way and the answer is
     * [ManageStatus.NO_MONITOR]: changing an app never starts one. An app deleted from here is
     * first backed up, so it can be installed again.
     */
    suspend fun manage(
        pkg: String, action: ManageAction, resetUpdates: Boolean = false
    ): ManageResult = manageFlow.manage(pkg, action, resetUpdates)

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
        resetUpdates: Boolean = false, before: PackageFacts? = null
    ): JSONObject? = manageFlow.changePackage(service, pkg, action, backupIdentity, resetUpdates, before)

    /**
     * Looks for apps frozen from here that the monitor now reads turned on again, records each once,
     * and freezes it again when [UiState.autoRefreeze] is on. Runs at most every few minutes and only
     * while the monitor runs, since only it reads every app's state. The pacing and what is written
     * for each lapse belong to [freezeWatch].
     */
    private suspend fun checkFreezes() {
        val service = probeService() ?: return
        val lapsed = freezeWatch.check { pkg ->
            val response = changePackage(service, pkg, ManageAction.DISABLE)
            val ok = response?.optBoolean("ok") == true
            FreezeWatch.Refreeze(
                ok = ok,
                result = if (ok) ManageStatus.DISABLED.name else manageStatusFor(response?.optString("failure")).name,
                identity = response?.let { Management.recordedIdentity(it.optBoolean("root")) },
                detail = ManageAnswers.detailOf(response)
            )
        }
        if (lapsed.isEmpty()) return
        android.util.Log.i(TAG, "freezes lapsed: ${lapsed.size}")
        appsChanged()
        refresh(forceRebuild = true)
    }

    suspend fun appAccess(key: com.libai4hao.mingji.data.AppKey, action: String, permission: String = ""):
        org.json.JSONObject? = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext null
        val at = System.currentTimeMillis()
        if (action == "networkDeny" || action == "networkAllow") {
            val answer = networkManagement.change(key, blocked = action == "networkDeny", expert = local.value.expertMode)
            auditAccess(key.uid, pkg, action, "", answer, at)
            return@withContext answer
        }
        val service = probeService()
        if (service == null) {
            val offline = JSONObject().put("lock", "monitor")
            if (action != "permissions") {
                auditAccess(key.uid, pkg, action, permission, offline, at)
                return@withContext offline
            }
            val info = runCatching { context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull()
                ?.takeIf { it.applicationInfo?.uid == key.uid } ?: return@withContext offline
            val flags = info.requestedPermissionsFlags ?: IntArray(0)
            val rows = info.requestedPermissions.orEmpty().mapIndexed { index, name ->
                JSONObject().put("name", name).put("editable", false)
                    .put("allowed", flags.getOrNull(index)?.let { it and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 })
            }
            return@withContext offline.put("rows", org.json.JSONArray(rows))
        }
        val answer = runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, permission, local.value.expertMode)) }.getOrNull()
        if (action != "permissions") auditAccess(key.uid, pkg, action, permission, answer, at)
        answer
    }

    /**
     * The permissions among [wanted] that the installed apps declare, and whether each is granted, read
     * by the monitor in one call over every package. A read needs a running monitor; the answer says
     * "lock" instead: "monitor" when none runs, "timeout" when it did not answer in time. Only when
     * [start] is set — a person asking again — is a monitor that is not running started.
     */
    suspend fun permissionOverview(wanted: List<String>, start: Boolean = false): org.json.JSONObject =
        withContext(Dispatchers.IO) {
        val service = (if (start) ensureMonitor() else probeService())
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
        val service = probeService() ?: return@withContext JSONObject().put("lock", "monitor")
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
        val service = probeService() ?: return@withContext JSONObject().put("lock", "monitor")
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
        if (action == "background") {
            val service = probeService() ?: return@withContext JSONObject().put("lock", "monitor")
            // A read that keeps a page waiting is reported as such rather than left pending.
            return@withContext withTimeoutOrNull(BACKGROUND_READ_TIMEOUT_MS) {
                runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, "", local.value.expertMode)) }.getOrNull()
            } ?: JSONObject().put("lock", "timeout")
        }
        val at = System.currentTimeMillis()
        val service = ensureMonitor() ?: return@withContext JSONObject().put("lock", "monitor").also {
            auditAccess(key.uid, pkg, action, "", it, at)
        }
        val answer = runCatching { org.json.JSONObject(service.appAccess(pkg, key.uid, action, "", local.value.expertMode)) }.getOrNull()
        auditAccess(key.uid, pkg, action, "", answer, at)
        answer
    }

    /**
     * Keeps the attempt at a permission, app op, background or network change in user_action, the
     * way package changes already are: every attempt, with whether the read-back showed the change in
     * effect. The probe's "owned" marks carry no time; this is what lets a later comparison say
     * when a change was made.
     */
    private fun auditAccess(uid: Int, pkg: String, request: String, target: String, answer: JSONObject?, at: Long) {
        val result = ChangeAudit.evaluate(request, target, answer) ?: return
        runCatching {
            store.insertUserAction(MingjiStore.UserAction(
                at, uid, pkg, result.action, ok = result.ok, result = result.status,
                identity = "shell", detail = result.detail
            ))
        }.onFailure {
            android.util.Log.w(TAG, "change audit failed", it)
            note("change audit failed", it)
        }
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
    data class NetworkCheck(val pending: Boolean = false, val result: NetworkAdb.Result? = null)
    val networkCheck: StateFlow<NetworkCheck> get() = lifecycle.networkCheck
    val networkAdbPort: StateFlow<Int?> get() = networkAdb.savedPort
    private val connectionEnv = combine(env, networkAdb.savedPort, lifecycle.networkCheck, ::Triple)

    fun ensureNetworkAdbChecked() = sessionFlow.ensureNetworkAdbChecked()

    /** Selecting the method checks the local endpoint without opening an Android authorization prompt. */
    fun checkNetworkAdb(port: Int? = null, authorize: Boolean = false) =
        sessionFlow.checkNetworkAdb(port, authorize)

    private val lifecycleEnv = combine(lifecycle.state, connectionEnv) { lifecycleState, connection ->
        lifecycleState to connection
    }

    val state: StateFlow<UiState> = combine(
        pairing.state, pairing.failure, probeState, local, lifecycleEnv
    ) { pairingState, failure, service, l, lifecycleAndConnection ->
        val (lifecycleState, connection) = lifecycleAndConnection
        val (e, networkPort, check) = connection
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
        val problem = lifecycleState.problem?.takeUnless { e.shizuku.ready && it.isShizukuReadiness }
        UiState(pairingState, e.trust, failure, service != null, lifecycleState.busy,
            lifecycleState.awaiting > 0 && service == null, problem, l.footprint, l.range,
            l.ledger, l.profile, l.session, l.spoolLimitMb, l.window, l.spans, l.live, l.liveApps, l.activity, l.shownRange,
            l.range != l.shownRange || l.selected != l.shownSelected, l.allowRemovePreinstalled, l.expertMode,
            l.autoRefreeze, l.notices, e.method, ready, e.shizuku, e.root, l.capability, l.capabilityPanel, l.summary)
    }.stateIn(scope, SharingStarted.Eagerly, UiState())

    /**
     * The collectors run from here, not from an init block above the later properties: on a slow phone
     * the monitor collector's first emission arrived while the constructor was still initialising,
     * and it read a session book that did not exist yet.
     */
    private fun startCollectors() {
        scope.launch(Dispatchers.IO) {
            // A change in what domain recording can see (turned on, paused by Private DNS, another
            // VPN) is part of the capability snapshot, so it is written again when it changes.
            val capture = domainCapture ?: return@launch
            combine(capture.enabled, capture.running, capture.privateDnsPaused, capture.waitingForNetwork, capture.vpnPresent) {
                    recording, running, paused, waiting, vpnOther ->
                Capability.Domains(recording, running, paused, waiting, vpnOther)
            }.drop(1).collect {
                val service = probeService() ?: return@collect
                syncState.withLock { refreshCapability(service) }
            }
        }
        scope.launch(Dispatchers.IO) {
            // What the last run left of the location providers, read off the main thread; it does not
            // replace a read the monitor has already answered.
            reportFlow.loadSavedProviders()
        }
        // A fresh pairing connects automatically; continue straight into starting the monitor.
        scope.launch {
            pairing.state.collect { s ->
                if (s != PairingState.CONNECTED || lifecycle.current.busy != null) return@collect
                if (probeService() == null && access.method.value == AccessMethod.WIRELESS) {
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
                    probeService() != null) return@collectLatest
                // A previous attempt may still be settling after the network was lost.
                lifecycle.awaitIdle()
                withContext(Dispatchers.IO) {
                    sessionFlow.resumeInterruptedNow("wireless debugging available", requireWirelessTransport = true)
                }
            }
        }
        // Restarting adbd ends every process it started, the monitor among them; ADB persistence waits.
        pairing.adbdRestartAllowed = { probeService() == null }
        scope.launch {
            var hadMonitor = false
            probeState.collect { service ->
                if (service == null) {
                    local.update { l -> l.copy(footprint = null) }
                    if (access.method.value == AccessMethod.NETWORK) lifecycle.setNetworkInterruptionNotified(false)
                    showIndicator()
                    // Lost without being stopped from here: try to pick the session up again.
                    if (hadMonitor && lifecycle.current.busy != Busy.STOPPING) resumeInterrupted("monitor lost")
                } else {
                    // A start that gave up waiting is answered all the same; it did not fail.
                    lifecycle.updateProblem { p ->
                        if (MonitorNoticeRules.isProbeStartProblem(p) || MonitorNoticeRules.isNetworkProblem(p) ||
                            p?.isShizuku == true) null else p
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
            catalog.restoreIndex()
            refresh()
        }
        scope.launch(Dispatchers.Default) {
            local.first { it.summary != null || it.ledger != null }
            android.util.Log.i(TAG, "first report available in ${SystemClock.elapsedRealtime() - startedAtElapsed}ms")
        }
        // A session left open by a restart, an update or a monitor that was ended is picked up again
        // whenever the app starts; makers that withhold the update or boot broadcast are covered too.
        resumeInterrupted("app start")
    }

    /** Paired now, read straight from pairing rather than from [state], which may not have caught up. */
    val isPaired: Boolean get() = pairing.pairingTrustState.value == PairingTrustState.PAIRED

    fun startPairing(input: PairingInput): Boolean {
        lifecycle.clearProblem()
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
        appendLine("method=${access.method.value} root=${access.root.state.value} shizuku=${access.shizuku.state.value}")
        appendLine("busy=${lifecycle.current.busy} problem=${lifecycle.current.problem} session open=${store.hasOpenSession()}")
        val service = probeService()
        if (service == null) appendLine("monitor: not connected")
        else {
            val answer = runCatching { org.json.JSONObject(service.diagnostics()) }
            val d = answer.getOrNull()
            if (d != null) {
                appendLine("monitor: uid=${d.optInt("uid")} pid=${d.optInt("pid")} context=${d.optString("context")} " +
                    "up=${d.optLong("uptimeMs") / 1000}s")
                appendLine()
                appendLine("--- monitor log")
                appendLine(d.optString("log").trimEnd())
            } else {
                val error = answer.exceptionOrNull()
                appendLine("monitor: connected, but did not answer: ${error?.javaClass?.simpleName}: ${error?.message}")
            }
        }
        appendLine()
        appendLine("--- report")
        val shown = local.value
        appendLine("range=${shown.range} shown=${shown.shownRange} " +
            "window=${(shown.window.second - shown.window.first) / 60_000} min " +
            "rebuild=${if (syncState.rebuilds == 0) "none" else "${syncState.rebuildCostMs}ms"} live=${syncState.liveCostMs}ms rebuilds=${syncState.rebuilds} " +
            "sinceRebuild=${if (syncState.rebuiltAt == 0L) "none" else "${(System.currentTimeMillis() - syncState.rebuiltAt) / 1000}s"}")
        // A build that has not finished says so, rather than reading as a fast one.
        val built = (context.applicationContext as? MingjiApp)?.controllerBuiltMs ?: 0L
        appendLine(if (built > 0L) "controller built in $built ms" else "controller not built yet")
        appendLine()
        appendLine("--- domains")
        appendLine(com.libai4hao.mingji.dns.DomainVpnService.diagnostics())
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

    fun resumeInterrupted(trigger: String, launched: (() -> Unit)? = null): Job =
        sessionFlow.resumeInterrupted(trigger, launched)

    /**
     * Starts the monitor the chosen way. [launched] runs once the start command has gone out, before
     * waiting for the monitor to answer (or when it never goes out): a broadcast receiver holding its
     * broadcast open must let it go then, since the monitor answers with a broadcast of its own, which
     * the system delivers to this process only after the one held.
     */
    fun startMonitor(restoreWirelessDebugging: Boolean = true, launched: () -> Unit = {}) =
        sessionFlow.startMonitor(restoreWirelessDebugging, launched)

    private val checkGate = com.libai4hao.mingji.access.AccessCheckGate()

    /** Asks the root manager for root (its own dialog, where supported), or checks whether root was granted. */
    fun authorizeRoot() {
        if (lifecycle.current.busy != null || !checkGate.beginRoot()) return
        lifecycle.clearProblem()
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
                lifecycle.updateProblem { p ->
                    if (problem != null || p?.isShizukuReadiness == true) problem else p
                }
            } finally {
                checkGate.endShizuku()
            }
        }
    }

    fun selectAccess(method: com.libai4hao.mingji.access.AccessMethod) {
        val changed = access.method.value != method
        access.select(method)
        if (changed && method != AccessMethod.NETWORK) lifecycle.resetNetworkCheck()
        lifecycle.clearProblem()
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
        lifecycle.setAppVisible(false)
        checkGate.onPaused()
    }

    /** Updates Root or Shizuku readiness when returning from a root manager or Shizuku without restarting. */
    fun onAppResumed() {
        lifecycle.setAppVisible(true)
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
                    lifecycle.updateProblem { if (it?.isShizukuReadiness == true) null else it }
                } else if (shouldAsk) {
                    authorizeShizuku()
                }
            }
        }
        // An open session whose monitor was lost while the app was away is picked up on return.
        resumeInterrupted("app returned")
        // A notice shown as a plain one while the app was in the background can be a foreground service again.
        if (lifecycle.shownSince != null && !MonitorNotificationService.isForeground()) scope.launch(Dispatchers.IO) { reshowIndicator() }
    }

    /** Ends the session; the monitor stops if it runs (after an interruption it may not). */
    fun stopMonitor() = sessionFlow.stopMonitor()

    /**
     * After a stop that could not confirm the last records were saved, ends the session all the same:
     * the monitor is asked to stop without waiting for it, and what was saved before is kept. Otherwise
     * a monitor that no longer answers as it should leaves a session that can never be ended.
     */
    fun endAnyway() = sessionFlow.endAnyway()

    private fun showIndicator() = noticeFlow.showIndicator()

    /** Posts the notification again, for when it was posted before notifications were allowed. */
    fun reshowIndicator() = noticeFlow.reshowIndicator()

    fun setNoticePersistent(on: Boolean) = noticeFlow.setNoticePersistent(on)

    fun setNoticeSummary(on: Boolean) = noticeFlow.setNoticeSummary(on)

    fun setNoticeAlerts(on: Boolean) = noticeFlow.setNoticeAlerts(on)

    /** Starting begins a session; resuming after an interruption continues the open one. */
    private fun openSessionIfNone() {
        val now = System.currentTimeMillis()
        if (!sessionBook.open(now)) return
        // Shown as running at once: the first sync imports the system's history and can take a while.
        showSessionChange(opened = true)
        scope.launch(Dispatchers.IO) {
            // Which data this session is collected with, so a window read later can say what it lacks; the
            // sync and the one rebuild that follows it both run under the sync lock in [refresh].
            recordCollectionNote(local.value.profile, now)
            refresh()
        }
    }

    /** Every session, newest first, for the monitoring record. */
    suspend fun sessions(): List<SessionView> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val all = store.sessions()
        val covers = reportFlow.coverages(all, now)
        all.mapIndexed { i, s -> SessionView(s, covers.getValue(s.id), now, latest = i == 0) }
    }

    fun selectSession(id: Long) {
        local.update { it.copy(range = Range.SESSION, selected = id) }
        requestRangeChange()
    }

    /**
     * Pulls what the monitor recorded (when it runs) and rebuilds the report from the store only
     * when there is something new to show, or the screen has no current report yet. [forceRebuild]
     * is for callers that changed a report input on the way here (a profile note, a session end).
     */
    fun refresh() = refresh(forceRebuild = false)

    internal fun refresh(forceRebuild: Boolean) {
        scope.launch(Dispatchers.IO) { refreshNow(forceRebuild) }
    }

    /** A report build must not take the process down: keep the previous report and note the failure. */
    private fun rebuildReport() {
        runCatching { reportFlow.rebuild() }
            .onFailure { android.util.Log.w(TAG, "report rebuild failed", it); note("report rebuild failed", it) }
    }

    private suspend fun refreshNow(forceRebuild: Boolean = false) {
        syncState.withLock {
            val service = probeService()
            if (service == null) {
                if (forceRebuild || reportFlow.needsBuild() || reportFlow.dataChanged()) rebuildReport()
            } else {
                configure(service)
                refreshCapability(service)
                // Show what the monitor recorded before reading the phone's own history, which can
                // page through days of access records: the first screen should not wait for it.
                val events = runCatching { sync.pullEvents(service) > 0 }
                    .onFailure { android.util.Log.w(TAG, "sync failed", it); note("sync failed", it) }
                    .getOrDefault(false)
                reportFlow.refreshLocationProviders(service)
                if (events) rebuildReport()
                val history = runCatching { sync.syncHistory(service) }
                    .onFailure { android.util.Log.w(TAG, "sync failed", it); note("sync failed", it) }
                    .getOrDefault(false)
                if (history || (!events && (forceRebuild || reportFlow.needsBuild() || reportFlow.dataChanged()))) {
                    rebuildReport()
                }
            }
        }
        checkFreezes()
        captureUpdatesIfDue()
    }

    /**
     * Reads the installed packages' versions and declared permissions in one batch, at most once
     * every ten minutes: on monitoring start and when the app comes to the screen. Only third-party
     * packages not excluded from monitoring keep a baseline.
     */
    private fun captureUpdatesIfDue() {
        val now = System.currentTimeMillis()
        val prev = lastUpdateCapture.get()
        if (prev != 0L && now - prev < UPDATE_CAPTURE_MS) return
        if (!lastUpdateCapture.compareAndSet(prev, now)) return
        runCatching {
            val skip = { pkg: String, uid: Int ->
                pkg == context.packageName || monitoringExclusions.value.hides(uid, pkg) ||
                    appKinds.kindOf(AppKey(uid, pkg)).id != com.libai4hao.mingji.data.AppKind.THIRD_PARTY.id
            }
            com.libai4hao.mingji.data.UpdateWatch.capture(context.packageManager, store, skip, now)
        }.onFailure { note("update snapshot failed", it) }
    }

    /** One update of an app seen within the last seven days, and what was newly observed after it. */
    data class AppUpdate(val note: MingjiStore.UpdateNote, val observed: com.libai4hao.mingji.data.UpdateWatch.Observed)

    /**
     * Updates of [key] recorded in the last seven days, newest first, each with what was newly seen
     * afterwards in the records kept around it. Nothing is read from the phone here.
     */
    suspend fun updateChanges(key: AppKey): List<AppUpdate> = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext emptyList()
        runCatching {
            val now = System.currentTimeMillis()
            val notes = store.updateNotes(pkg).filter { it.updatedAt >= now - UPDATE_SHOW_MS && it.updatedAt <= now }
            if (notes.isEmpty()) return@runCatching emptyList()
            // How each source was watched over every update's comparison window, from the sessions on
            // record and the monitor's notes: the same model the report and after-changes read.
            val from = (notes.minOf { it.updatedAt } - com.libai4hao.mingji.data.UpdateWatch.BEFORE_MS).coerceAtLeast(0L)
            val spans = reportFlow.coverages(store.sessions(), now).values.flatMap { it.spans }
            val quality = com.libai4hao.mingji.data.ObservationQuality.over(
                from, now, spans, store.lastMonitorEvent(ProbeProtocol.COLLECTION_CHANGED, from), store.monitorEvents(from, now)
            )
            notes.take(3).map { AppUpdate(it, com.libai4hao.mingji.data.UpdateWatch.observe(store, rules, key.uid, it, quality, now)) }
        }.getOrElse {
            android.util.Log.w(TAG, "update changes failed", it)
            emptyList()
        }
    }

    /**
     * Called every few seconds while the app is on screen: pulls what the monitor recorded since and,
     * only when something new came in, rebuilds the report, so every view follows a running session.
     * Skipped while another refresh is under way.
     */
    suspend fun refreshLive() = withContext(Dispatchers.IO) {
        val service = probeService() ?: return@withContext
        val ran = syncState.tryWithLock {
            configure(service)
            syncState.markLivePulled(pullLiveChanges(service))
            reportFlow.refreshLocationProviders(service)
            // A long range costs more to rebuild; give the phone a breather in proportion.
            if (MonitorRefreshRules.rebuildLive(
                    syncState.pendingLive, syncState.isTimelineScrolling,
                    System.currentTimeMillis() - syncState.rebuiltAt, syncState.rebuildCostMs
                )) rebuildReport()
        }
        if (ran) checkFreezes()
    }

    /** Pulls what the monitor recorded; with [history] also the system's own access record and counts. */
    private fun pullLiveChanges(service: com.libai4hao.mingji.probe.IProbeService, history: Boolean = true): Boolean =
        runCatching { sync.sync(service, history = history) }
            .onFailure { android.util.Log.w(TAG, "sync failed", it); note("sync failed", it) }.getOrDefault(false)

    /** Collecting and storing keep running while the UI is busy moving through older records. */
    internal fun timelineScrolling(owner: Any, scrolling: Boolean) = syncState.timelineScrolling(owner, scrolling)

    /**
     * Sessions open and end only here, and it counts both; a report begun before the latest change is not shown.
     */
    private val sessionBook = SessionBook(
        sessions = { store.sessions() },
        startSession = { t -> store.startSession(t) },
        endSession = { id, t -> store.endSession(id, t) }
    )

    private fun showSessionChange(opened: Boolean) = reportFlow.showSessionChange(opened)

    /** Most space the monitor's spool may use while the app is not opened; 0 means no limit. */
    fun setSpoolLimit(mb: Int) {
        settings.edit().putInt(KEY_SPOOL_MB, mb).apply()
        local.update { it.copy(spoolLimitMb = mb) }
        val service = probeService() ?: return
        scope.launch(Dispatchers.IO) { configure(service) }
    }

    /**
     * Switches how much the monitor collects. Stored for the next start, applied to a running
     * monitor at once, and noted in the record so reports over the window say what was not collected.
     */
    fun setProfile(profile: CollectionProfile) {
        if (local.value.profile == profile) return
        settings.edit { putString(KEY_PROFILE, profile.id) }
        local.update { it.copy(profile = profile) }
        val t = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            // A profile picked while monitoring is stopped only applies to the next session; noting
            // it now would mark the idle time as uncollected by that profile. Starting the session
            // writes its own note in [openSessionIfNone].
            val sessionOpen = local.value.session?.let { it.latest && it.running } == true
            if (sessionOpen || probeState.value != null) recordCollectionNote(profile, t)
            refresh(forceRebuild = true)
        }
    }

    private val domainCapture: com.libai4hao.mingji.dns.DomainCapture?
        get() = (context.applicationContext as? MingjiApp)?.domains

    private fun domainState(): Capability.Domains? = domainCapture?.let { d ->
        Capability.Domains(d.enabled.value, d.running.value, d.privateDnsPaused.value, d.waitingForNetwork.value, d.vpnPresent.value)
    }

    /** Opens the panel listing what this phone and the chosen profile let the monitor see. */
    fun showCapabilities() = local.update { it.copy(capabilityPanel = true) }

    fun hideCapabilities() = local.update { it.copy(capabilityPanel = false) }

    /**
     * Asks the monitor what this phone and the configuration let it see and keeps the snapshot for
     * the home card, the panel and the export. A snapshot is written to monitor_event (state
     * [Capability.STATE]) when the value differs from the latest one or a new session has begun; the
     * first check of a fresh install opens the panel once so the user sees what will be seen.
     */
    private fun refreshCapability(service: com.libai4hao.mingji.probe.IProbeService) {
        runCatching {
            val probe = runCatching { JSONObject(service.capabilities()) }.getOrNull() ?: return
            val report = Capability.report(probe, domainState())
            local.update { it.copy(capability = report) }
            if (!settings.getBoolean(KEY_CAPABILITY_INTRO, false)) {
                settings.edit { putBoolean(KEY_CAPABILITY_INTRO, true) }
                local.update { it.copy(capabilityPanel = true) }
            }
            val json = report.toJson()
            val now = System.currentTimeMillis()
            val openStart = store.sessions().firstOrNull()?.takeIf { it.end == null }?.start ?: 0L
            val last = store.lastMonitorEvent(Capability.STATE, Long.MAX_VALUE)
            if (last != null && last.reason == json && last.t >= openStart) return
            val db = store.database()
            db.beginTransaction()
            try {
                var t = maxOf(now, openStart)
                var row = store.insertMonitorEvent(db, MingjiStore.MonitorEvent(t, Capability.STATE, json))
                if (row == -1L) {
                    // Another note of this state in the same millisecond: the next one is kept.
                    t = maxOf(t + 1, (last?.t ?: 0L) + 1)
                    store.insertMonitorEvent(db, MingjiStore.MonitorEvent(t, Capability.STATE, json))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onFailure {
            android.util.Log.w(TAG, "capability check failed", it)
            note("capability check failed", it)
        }
    }

    /** Writes the collection note reports read to say which data was collected from [t] on. */
    private fun recordCollectionNote(profile: CollectionProfile, t: Long) {
        runCatching {
            val db = store.database()
            db.beginTransaction()
            try {
                store.insertMonitorEvent(db, MingjiStore.MonitorEvent(t, ProbeProtocol.COLLECTION_CHANGED, profile.id))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onFailure {
            android.util.Log.w(TAG, "collection note not written", it)
            note("collection note not written", it)
        }
    }

    private fun probeConfiguration(): String = rules.monitorConfig(local.value.profile, local.value.spoolLimitMb,
        monitoringExclusions.value.toJson(), spoolKey)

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
        requestRangeChange()
    }

    private val rangeRequestLock = Any()
    private var rangeRequestVersion = 0L
    private var rangeRequestJob: Job? = null

    /**
     * Shows the picked range or session from stored records first, then syncs in the background.
     * A burst of taps only advances [rangeRequestVersion]: the one running sync is never cancelled,
     * and when it finishes the latest choice is rebuilt from the store once instead of queueing a
     * refresh for every tap. Still waits for the sync lock, so a sync elsewhere delays it.
     */
    private fun requestRangeChange() {
        var version = 0L
        var start = false
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var builtVersion = version
            val clickedAt = SystemClock.elapsedRealtime()
            val lockWaitStart = clickedAt
            syncState.withLock {
                val lockedAt = SystemClock.elapsedRealtime()
                rebuildReport()
                val builtAt = SystemClock.elapsedRealtime()
                android.util.Log.i(TAG, "range switch lock=${lockedAt - lockWaitStart}ms rebuild=${builtAt - lockedAt}ms")
            }
            refreshNow()
            while (true) {
                val next = synchronized(rangeRequestLock) {
                    if (rangeRequestVersion == builtVersion) {
                        rangeRequestJob = null
                        null
                    } else {
                        builtVersion = rangeRequestVersion
                        builtVersion
                    }
                } ?: break
                // A newer tap came in during the sync: show it from the store without syncing again.
                syncState.withLock { if (reportFlow.needsBuild()) rebuildReport() }
            }
        }
        synchronized(rangeRequestLock) {
            rangeRequestVersion++
            if (rangeRequestJob?.isCompleted == false) {
                job.cancel()
            } else {
                version = rangeRequestVersion
                rangeRequestJob = job
                start = true
            }
        }
        if (start) job.start()
    }

    /** A timeline, group or record page wants detailed records; summary-only screens release the build. */
    fun setDetailWanted(wanted: Boolean) {
        if (local.value.detailWanted == wanted) return
        local.update { it.copy(detailWanted = wanted) }
        if (wanted) scope.launch(Dispatchers.IO) { syncState.withLock { rebuildReport() } }
    }

    suspend fun detail(key: AppKey): AppDetail = withContext(Dispatchers.IO) {
        val started = SystemClock.elapsedRealtime()
        reportFlow.detail(key).also {
            android.util.Log.i(TAG, "app detail built in ${SystemClock.elapsedRealtime() - started}ms")
        }
    }

    /**
     * Writes the record of [range] (null: everything kept) to [uri] as a zip of CSV files; see
     * [LogExport]. [label] and [name] give app names and texts in the language the user sees.
     */
    /**
     * Marks one attention item of an app as matching expectations, or clears the mark: reminders stop
     * counting it, records stay. Keyed by package, not uid, and kept outside the monitoring window.
     */
    suspend fun setExpectation(key: AppKey, item: String, expected: Boolean): Boolean = withContext(Dispatchers.IO) {
        val pkg = key.pkg ?: return@withContext false
        val ok = runCatching { store.setExpectation(pkg, item, expected, System.currentTimeMillis()) }.isSuccess
        if (ok) syncState.withLock { rebuildReport() }
        ok
    }

    /**
     * What came after each limiting change still in effect, for [only] or for every app: the app's
     * records before and after the change, compared only as counts and only where monitoring
     * covered enough of both windows. Reads the stored records; nothing is changed or probed.
     */
    suspend fun effects(only: AppKey? = null): List<com.libai4hao.mingji.data.AfterAction.Effect> =
        withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val rows = store.managementLog(0L, now, only?.pkg, only?.uid).filter { it.ok }
            if (rows.isEmpty()) return@runCatching emptyList()
            val active = rows.groupBy { it.uid to it.pkg }.flatMap { (_, list) ->
                com.libai4hao.mingji.data.AfterAction.active(list, effectRules)
            }.filter { only == null || (it.uid == only.uid && it.pkg == only.pkg) }
            if (active.isEmpty()) return@runCatching emptyList()
            val from = (active.minOf { it.t } - com.libai4hao.mingji.data.AfterAction.BEFORE_MS).coerceAtLeast(0L)
            val spans = reportFlow.coverages(store.sessions(), now).values.flatMap { it.spans }
            val quality = com.libai4hao.mingji.data.ObservationQuality.over(
                from, now, spans, store.lastMonitorEvent(ProbeProtocol.COLLECTION_CHANGED, from), store.monitorEvents(from, now)
            )
            active.mapNotNull { change ->
                com.libai4hao.mingji.data.AfterAction.evaluate(
                    AppKey(change.uid, change.pkg), change, effectRules, quality, now
                ) { metric, a, b ->
                    com.libai4hao.mingji.data.AfterAction.count(store, rules, change.uid, metric, a, b)
                }
            }.sortedByDescending { it.change.t }
        }.getOrElse {
            android.util.Log.w(TAG, "effects failed", it)
            emptyList()
        }
    }

    suspend fun export(
        uri: android.net.Uri,
        range: Range?,
        readme: String,
        label: (AppKey) -> String,
        name: (prefix: String, id: String) -> String?,
        only: AppKey? = null,
        mode: com.libai4hao.mingji.data.ExportMode = com.libai4hao.mingji.data.ExportMode.ARCHIVE
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val share = mode == com.libai4hao.mingji.data.ExportMode.SHAREABLE
            val (from, to) = reportFlow.exportWindow(range, now)
            val overlapping = store.sessions().filter { s -> s.start <= to && (s.end ?: now) >= from }
            val covers = reportFlow.coverages(overlapping, now)
            val sessions = overlapping.map { LogExport.SessionRow(it, covers.getValue(it.id)) }
            // Raw logs may name ports, paths and the phone; the shareable copy carries a small state summary instead.
            val pairingLog = if (share) null else java.io.File(context.filesDir, "logs/adb.log").takeIf { it.isFile }?.readBytes()
            val diagnostics = if (share) mapOf(
                "pairing-state.txt" to sharePairingState().toByteArray(),
                "monitor-summary.txt" to shareMonitorSummary().toByteArray()
            ) else listOfNotNull(pairingLog?.let { "pairing.log" to it }, "monitor.txt" to monitorDiagnostics().toByteArray()).toMap()
            // The capability snapshot in effect at the end of the window, for summary.md.
            val capability = store.lastMonitorEvent(Capability.STATE, to)?.reason?.let(Capability.Report::parse)
            // What came after each limiting change still in effect, in the summary alongside the totals.
            val effects = effects(only)
            // What the phone says about the app, alongside its records: the two are kept apart in the zip.
            val profile = only?.pkg?.let { AppProfile.read(context.packageManager, it) }
            (context.contentResolver.openOutputStream(uri)
                ?: throw java.io.IOException("no output stream for export")).use { out ->
                LogExport(store, label, name).write(out, from, to, reportFlow.report(from, to), sessions, readme,
                    diagnostics, only, profile, capability, effects, mode)
            }
        }.onFailure { android.util.Log.w(TAG, "export failed", it) }.isSuccess
    }

    /** Version and state enums only: no ports, no loopback addresses, no phone output. */
    private fun sharePairingState(): String = buildString {
        val st = lifecycle.current
        appendLine("pairing state summary")
        appendLine("app_version: " + BuildConfig.VERSION_NAME)
        appendLine("android_api: " + android.os.Build.VERSION.SDK_INT)
        appendLine("busy: " + (st.busy?.name ?: "none"))
        appendLine("problem: " + (st.problem?.name ?: "none"))
        appendLine("session_open: " + store.hasOpenSession())
        appendLine("method: " + access.method.value)
        appendLine("root: " + access.root.state.value)
        appendLine("shizuku: " + access.shizuku.state.value)
    }

    /** What the monitor is doing, counted, without its own log, the phone model or any address. */
    private fun shareMonitorSummary(): String = buildString {
        val st = lifecycle.current
        val shown = local.value
        appendLine("monitor summary")
        appendLine("app_version: " + BuildConfig.VERSION_NAME)
        appendLine("probe_protocol: " + com.libai4hao.mingji.probe.ProbeProtocol.VERSION)
        appendLine("android_api: " + android.os.Build.VERSION.SDK_INT)
        appendLine("busy: " + (st.busy?.name ?: "none"))
        appendLine("problem: " + (st.problem?.name ?: "none"))
        appendLine("session_open: " + store.hasOpenSession())
        appendLine("profile: " + shown.profile.id)
        appendLine("capability_items: " + (shown.capability?.items?.size ?: 0))
    }

    fun unpair() {
        pairing.resetPairing()
        lifecycle.clearProblem()
    }

    private fun refreshFootprint() {
        val service = probeService() ?: return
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
        const val TAG = "MingjiSync"
        const val MONITOR_LOG = "monitor.log"
        const val SHIZUKU_TAG = "MingjiShizuku"
        const val KEY_SPOOL_MB = "spool_limit_mb"
        const val KEY_PROFILE = "collection_profile"
        /** The first capability check has opened its panel once. */
        const val KEY_CAPABILITY_INTRO = "capability_intro_seen"
        const val KEY_ALLOW_REMOVE = "allow_remove_preinstalled"
        const val KEY_EXPERT = "expert_mode"
        const val DEFAULT_SPOOL_MB = 256
        /** How often the installed packages are read for update baselines. */
        const val UPDATE_CAPTURE_MS = 10 * 60_000L
        /** How long after an update its new behavior is shown on the app's page. */
        const val UPDATE_SHOW_MS = 7 * 24 * 3_600_000L
        /** A background read runs three platform commands, each bounded on the monitor's side; this bounds the page. */
        const val BACKGROUND_READ_TIMEOUT_MS = 60_000L
        /** One package-manager pass over every installed app, on a phone with several hundred of them. */
        const val PERMISSION_OVERVIEW_TIMEOUT_MS = 30_000L
        /** Reading back each change reads one app's grants and state per entry, a command or two each. */
        const val OWNED_CHANGES_TIMEOUT_MS = 60_000L
        /** Three app-ops queries per access over the whole phone, plus one package list. */
        const val SPECIAL_ACCESS_TIMEOUT_MS = 30_000L
        const val KEY_AUTO_REFREEZE = "auto_refreeze"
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
