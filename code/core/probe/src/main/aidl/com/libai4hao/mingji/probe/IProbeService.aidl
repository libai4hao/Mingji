// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe;

import android.os.ParcelFileDescriptor;

/** Shell-identity monitor. Every method except protocolVersion accepts only the owning app. */
interface IProbeService {
    int protocolVersion();
    /**
     * The app hands the monitor a fresh token in this one-way call; the monitor answers by calling
     * the token with ProbeProtocol.TOKEN_HELLO from the shell uid, which is what tells the app this
     * binder is the monitor rather than a binder offered by another app that holds DUMP. One-way so
     * the app never waits on a binder it has not adopted. The monitor re-offers after this token
     * dies and the app process starts again.
     */
    oneway void attach(IBinder token);
    /** JSON {"ops":[...],"calls":{...},"network":{...},"spool":{"limitMb":n}}. Kept across monitor restarts. */
    void configure(String config);
    /**
     * JSON {"epoch":n,"events":[...],"last":seq,"first":seq,"more":bool}. A cursor
     * acknowledges events only in the same spool epoch.
     */
    String readEvents(long epoch, long afterSeq, int max);
    /**
     * The system's per-access record (the one behind its privacy dashboard; a few kinds of data, kept
     * about a week), at or after fromTime. Offset zero reads a snapshot; the returned next index
     * continues that same snapshot when more is true. JSON {"status":"ok","events":[...],"next":n,
     * "more":bool}. "status" says when the page is not a history: "unsupported" when this phone's
     * appops dump has no discrete history, "failed" when the first page could not be read and
     * "incomplete" when a later page of the snapshot could not be produced; then "reason" says why,
     * events is empty, next echoes offset and more is false. An empty page with status "ok" is the
     * whole answer and means there are no records.
     */
    String readDiscreteHistory(long fromTime, int offset, int max);
    /**
     * The system's long-term access counts for the operations being watched: its time slots that ended
     * after sinceTime, newest first, skipping the first skip and returning at most max. JSON array of
     * {"from","to","ops":[{"uid","pkg","op","fg","bg","fgRejected","bgRejected","durationMs"}]}.
     */
    String readHistoricalOps(long sinceTime, int skip, int max);
    /** The monitor's own resource use. Returns JSON. */
    String footprint();
    /**
     * What this phone and the configuration in effect let the monitor see; no recorded events and no
     * transient faults. JSON {"sdk":n,"access":{"noted":"watch"|"poll"|"none","active":...},
     * "tracer":{"perfetto":bool,"callsWanted":bool,"callsOn":bool,"packetsWanted":bool,
     * "packetsOn":bool,"packetSource":bool},"connections":{"enabled":bool,"intervalMs":n,
     * "readable":bool},"processStarts":bool}. "watch" comes from the system's own listener, "poll"
     * from reading AppOps at an interval, "none" when no operation is watched. "packetSource" only
     * says whether the platform registered the packet data source; "packetsOn" adds Android 14+ and
     * the chosen profile.
     */
    String capabilities();
    /**
     * For a problem report: JSON {"uid","pid","context" (its SELinux context),"uptimeMs",
     * "parseFailures" (per-source counts of system output or callbacks it could not read, omitted
     * until something failed),"log" (the end of its own log: collectors started or refused, exits)}.
     * Holds no recorded events.
     */
    String diagnostics();
    /** Stops the collectors, writes their remaining events, and returns true if trace records were lost. */
    boolean finishRecording();
    void shutdown();
    /**
     * Changes a package for the calling user: action "disable", "enable", "unsuspend", "uninstall"
     * (removes it and its data for this user; other users keep theirs), "remove" (a preinstalled app, for this user only,
     * keeping its data when keepData), "removeSystem" (a preinstalled app for the whole phone, for every user: the
     * shared APK is gone and only the phone's own image can bring it back), "restore"
     * (brings a removed preinstalled app back) or "reinstall" (installs the APKs the app backed up
     * under its external files, backups/<packageName>/). For reinstall, backupIdentity is the
     * authenticated manifest supplied from app-private storage; other actions pass an empty string.
     * keepData applies to "remove" and "removeSystem". resetUpdates applies to "removeSystem" alone,
     * never together with keepData: it first puts every user back on the factory version, which clears
     * their data, and then removes the app.
     * Returns JSON {"ok":bool,"output":text}.
     * "failure", when known, is "PERMISSION_DENIED", "NOT_APPLIED" (the observed state differs from
     * the requested state), "UNVERIFIED" (the state could not be read after the command),
     * "RESET_ONLY" (the updates were taken off for every user and the app is still installed) or
     * "VENDOR_BLOCKED" (the phone maker's own refusal was found in its system log, quoted in "vendor").
     * "running", when available after a verified disable or removal, reports the observed process state.
     * "scope":"user", when present, says the change reached the calling user where "removeSystem" asked
     * for the whole phone: the framework's installer was not reachable, so the shell's pm carried it out
     * for this user alone and the shared APK is still there. Absent means the whole phone was asked for
     * and nothing narrowed it.
     * For disable and enable, "path" lists the attempted shell command and, when used, framework Binder;
     * for "removeSystem" it names the installer that was asked.
     */
    String managePackage(String action, String packageName, String backupIdentity, boolean keepData, boolean resetUpdates);
    /**
     * The installation files of a third-party app owned by [uid] in the calling user: JSON
     * {"pkg","uid","versionCode","token","names":[…],"sizes":[…]}. The paths stay in the monitor;
     * only their names and sizes are reported.
     */
    String packageApks(String packageName, int uid);
    /**
     * A read-only stream for one APK of the same installation, picked by index and checked against
     * the token [packageApks] returned. A caller that names a file, not an index, is refused.
     */
    ParcelFileDescriptor openPackageApk(String packageName, int uid, int index, String token);
    /**
     * Every package for the calling user as the shell sees it, which some phones hide from apps.
     * JSON with packages, packagesComplete, and modules when the APEX list could be read.
     * Each package has its name, UID, installation and suspension state, and available metadata.
     */
    String listPackages();
    /**
     * The apps the system has bound as its location providers, from its location dump. JSON array of
     * {"name":provider,"uid":n,"pkg":name}.
     */
    String locationProviders();
    /**
     * Reads or changes a single installed app’s access. Returns verified state and operation results.
     * [expert] lets through changes that reach past the one app; the result names each in "warn".
     */
    String appAccess(String packageName, int uid, String action, String permission, boolean expert);
    /**
     * Which of the permissions in [permissions] each of [packages] declares, and whether each is
     * granted, read for the calling user. Both arguments are comma-separated. JSON {"apps":[{"pkg",
     * "uid","declared":[…],"granted":[…]}],"truncated":bool}; apps declaring none of them are left out.
     */
    String packagePermissions(String packages, String permissions);
    /** JSON array of the app's recorded network restrictions for the calling user. */
    String ownedNetworkRules();
    /**
     * Changes made through appAccess that are still in effect, each read back for the calling user:
     * JSON array of {"pkg","uid","installedAt","permissions"?:[names],"ops"?:[ops],"bucket"?:true,
     * "battery"?:true}. An app installed again since, or one whose change was undone elsewhere, is left out.
     */
    String ownedChanges();
    /**
     * Which apps hold each of four special accesses for the calling user: SYSTEM_ALERT_WINDOW,
     * WRITE_SETTINGS, MANAGE_EXTERNAL_STORAGE and GET_USAGE_STATS, as app ops report them. JSON
     * {"apps":[{"pkg","uid","system"}],"ops":{op:[pkg]},"opsOff":{op:[pkg]},"missing":[op]} — "ops" lists
     * apps set to allow, "opsOff" those set off explicitly (ignore or deny), "missing" the ops this
     * phone does not report. Apps not installed for the user are left out.
     */
    String specialAccess();
    /**
     * A package's state for the calling user, read back after a change made outside the monitor (as
     * root). JSON {"installed":bool,"enabled":n,"suspended":bool}, plus "running" when asked for and
     * known; {} when the state could not be read.
     */
    String packageState(String packageName, boolean checkRunning);
}
