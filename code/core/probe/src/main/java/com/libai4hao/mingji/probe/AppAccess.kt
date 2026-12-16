// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Uses Android's own permission, app-op and UID firewall rules. All writes share one lock.
 *
 * With expert mode the app may also change what affects more than the one app or overrides someone
 * else's rule: a shared UID, other users and profiles, a firewall rule set elsewhere, others' rules in
 * the firewall chain, permissions a role granted. Each such case is named in "warn". Mingji itself,
 * platform UIDs and persistent apps stay locked even then.
 */
internal class AppAccess(context: Context, directory: File, private val self: String) {
    private val pm = context.packageManager
    private val ledger = AtomicFile(File(directory, "app-access.json"))
    /** Set once this phone has refused an app ops write to the shell; reads then say so, not "can be limited". */
    @Volatile private var opWritesDenied = false

    private data class Target(
        val pkg: String, val uid: Int, val user: Int, val lock: String?, val identity: String, val peers: List<String>,
        val expert: Boolean, val warn: Set<String>, val installedAt: Long
    )
    /** An app op's mode for the package and for its whole UID, null where none is set. */
    data class OpState(val pkg: String?, val uid: String?) {
        val packageMode get() = pkg ?: "default"
        val denied get() = pkg in deniedModes || uid in deniedModes
        /** What decides it: a denial wherever set, else the package's own mode, else the UID's, else the default. */
        val mode get() = listOf(uid, pkg).firstOrNull { it in deniedModes }
            ?: pkg?.takeIf { it != "default" } ?: uid ?: "default"

        fun editLock(savedMode: String): String? = when {
            uid in deniedModes -> "uid"
            denied && (pkg != "ignore" || savedMode.isEmpty() || savedMode in deniedModes) -> "external"
            else -> null
        }
    }
    private data class Grant(
        val name: String, val allowed: Boolean?, val editable: Boolean, val role: Boolean = false,
        /** The runtime listing leaves it out, but the system grants it through another permission it holds. */
        val implied: Boolean = false
    )
    private data class Firewall(val enabled: Boolean, val denied: Boolean, val boot: String)

    @Synchronized
    fun run(pkg: String, uid: Int, user: Int, action: String, permission: String, expert: Boolean): JSONObject = runCatching {
        require(action in actions)
        val ops = action.startsWith("op")
        val network = action.startsWith("network")
        if (network && permission.isNotEmpty()) {
            val installedAt = permission.toLong().also { require(it > 0 && action == "networkDeny") }
            if (user != 0) return JSONObject().put("lock", "unknown")
            val installed = try {
                pm.getPackageInfo(pkg, 0)
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                return JSONObject().put("stale", true)
            }
            if (installed.firstInstallTime != installedAt || installed.applicationInfo?.uid != uid) {
                return JSONObject().put("stale", true)
            }
        } else {
            require(permission.isEmpty() || (if (ops) opList else permissionName).matches(permission))
        }
        val target = target(pkg, uid, user, expert) ?: return JSONObject().put("lock", "unknown")
        if (network && permission.isNotEmpty() && target.installedAt.toString() != permission) {
            return JSONObject().put("stale", true)
        }
        val saved = if (ledger.baseFile.exists()) JSONObject(ledger.readFully().decodeToString()) else JSONObject()
        val warn = target.warn.toMutableSet()
        val result = when {
            network -> network(target, saved, action, warn)
            ops -> ops(target, saved, action, permission.split(','))
            action in backgroundActions -> background(target, saved, action)
            else -> permissions(target, saved, action, permission)
        }
        result.put("peers", JSONArray(target.peers)).put("warn", JSONArray(warn.sorted()))
    }.getOrElse { JSONObject().put("lock", "unknown") }

    @Synchronized
    fun ownedNetworkRules(user: Int): JSONArray {
        if (user != 0 || !ledger.baseFile.exists()) return JSONArray()
        val saved = JSONObject(ledger.readFully().decodeToString())
        return JSONArray().apply {
            for (key in saved.keys()) {
                if (!key.startsWith("network:")) continue
                val parts = key.removePrefix("network:").split(':', limit = 3)
                if (parts.size != 3) continue
                val uid = parts[0].toIntOrNull() ?: continue
                val installedAt = parts[1].toLongOrNull() ?: continue
                val pkg = parts[2]
                val recordedBoot = saved.optInt(key, -1)
                if (recordedBoot < 0 || installedAt <= 0 || target(pkg, uid, user, false)?.identity != key.removePrefix("network:")) continue
                val current = checkNotNull(firewall(pkg))
                if (recordedBoot > current.boot.toInt() || recordedBoot.toString() == current.boot && (!current.denied || !current.enabled)) continue
                put(JSONObject().put("pkg", pkg).put("uid", uid).put("installedAt", installedAt)
                    .put("blocked", true).put("verifiedBoot", recordedBoot))
            }
        }
    }

    /**
     * Every change this app made through the monitor that is still in effect, each read back now:
     * permissions and app ops it turned off, a restricted standby bucket, a removed battery exemption.
     * Network rules are listed by [ownedNetworkRules]. An app installed again since is left out.
     */
    @Synchronized
    fun ownedChanges(user: Int): JSONArray {
        if (!ledger.baseFile.exists()) return JSONArray()
        val saved = JSONObject(ledger.readFully().decodeToString())
        val out = JSONArray()
        for ((identity, kinds) in changedKinds(saved)) {
            val parts = identity.split(':', limit = 3)
            if (parts.size != 3) continue
            val uid = parts[0].toIntOrNull() ?: continue
            val pkg = parts[2]
            val t = target(pkg, uid, user, false)?.takeIf { it.identity == identity } ?: continue
            val row = JSONObject().put("pkg", pkg).put("uid", uid).put("installedAt", t.installedAt)
            kinds.optJSONObject("permissions")?.let { owned ->
                val off = grants(t)?.filter { it.allowed == false && owned.optBoolean(it.name) }?.map { it.name }.orEmpty()
                if (off.isNotEmpty()) row.put("permissions", JSONArray(off))
            }
            kinds.optJSONObject("ops")?.let { owned ->
                val off = owned.keys().asSequence().toList().filter { op -> opState(t, op)?.let { it.denied && it.pkg == "ignore" } == true }
                if (off.isNotEmpty()) row.put("ops", JSONArray(off))
            }
            kinds.optJSONObject("background")?.let { owned ->
                if (owned.has("bucket") && bucket(t) == BUCKET_RESTRICTED) row.put("bucket", true)
                if (owned.optBoolean("battery") && battery(pkg) == BATTERY_NONE) row.put("battery", true)
            }
            if (row.length() > 3) out.put(row)
        }
        return out
    }

    /**
     * Which apps hold each of the four special accesses, as app ops report them for [user]: set to allow,
     * or set off explicitly. An op this phone does not answer is named in "missing" instead of being
     * shown empty. Read-only: these are changed in the system's own settings.
     */
    @Synchronized
    fun specialAccess(user: Int): JSONObject {
        val installed = command("cmd", "package", "list", "packages", "--user", "$user", "-U")
            ?: return JSONObject().put("lock", "unknown")
        val uids = LinkedHashMap<String, Int>()
        for (line in installed.lineSequence()) {
            val match = packageRow.matchEntire(line.trim()) ?: continue
            val uid = match.groupValues[2].toIntOrNull() ?: continue
            if (uid / USER_RANGE != user) continue
            uids[match.groupValues[1]] = uid
        }
        val system = command("cmd", "package", "list", "packages", "--user", "$user", "-s")
            ?.let(::packageLines).orEmpty().toSet()
        val apps = JSONArray()
        for ((pkg, uid) in uids) {
            apps.put(JSONObject().put("pkg", pkg).put("uid", uid).put("system", pkg in system))
        }
        val ops = JSONObject()
        val off = JSONObject()
        val missing = JSONArray()
        for (op in SPECIAL_OPS) {
            fun query(mode: String) = command("cmd", "appops", "query-op", "--user", "$user", op, mode)
                ?.takeUnless { it.trimStart().startsWith("Error") }?.let(::packageLines)
            // All three are asked: "ignore" and "deny" both mean the app does not have it.
            val allowed = query("allow")
            val ignored = query("ignore")
            val denied = query("deny")
            if (allowed == null || ignored == null || denied == null) {
                missing.put(op)
                continue
            }
            ops.put(op, JSONArray(allowed.filter { it in uids }))
            off.put(op, JSONArray((ignored + denied).distinct().filter { it in uids }))
        }
        return JSONObject().put("apps", apps).put("ops", ops).put("opsOff", off).put("missing", missing)
    }

    private fun command(vararg args: String): String? =
        runCatching { Shell.run(args.toList()) }.getOrNull()?.takeIf { it.exitCode == 0 }?.output?.trimEnd()

    private fun target(pkg: String, uid: Int, user: Int, expert: Boolean): Target? {
        if (uid < 0 || uid / USER_RANGE != user) return null
        val listed = command("cmd", "package", "list", "packages", "--user", "$user", "-U", "--uid", "$uid") ?: return null
        val rows = listed.lines().filter(String::isNotBlank).map { packageRow.matchEntire(it.trim()) ?: return null }
        if (rows.none { it.groupValues[1] == pkg && it.groupValues[2] == "$uid" }) return null
        val info = if (user == 0) runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() else null
        val shared = rows.size != 1
        val lock = when {
            pkg == self || uid % USER_RANGE < 10_000 || (info?.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_PERSISTENT != 0 -> "protected"
            shared && !expert -> "shared"
            info == null || info.applicationInfo?.uid != uid -> "unknown"
            else -> null
        }
        val peers = rows.map { it.groupValues[1] }.filter { it != pkg }.distinct().sorted()
        val installedAt = info?.firstInstallTime ?: 0
        return Target(pkg, uid, user, lock, "$uid:$installedAt:$pkg", peers, expert,
            if (shared && lock == null) setOf("shared") else emptySet(), installedAt)
    }

    private fun grants(t: Target): List<Grant>? {
        val dump = command("dumpsys", "package", t.pkg) ?: return null
        val permissions = PackageDump.permissions(dump, t.pkg, t.uid % USER_RANGE, t.user) ?: return null
        // Android grants some permissions through others — holding fine location holds coarse — and its
        // runtime listing shows only what was granted outright. The package manager answers for the
        // whole group, which is what the app can actually use; it is marked, not switched.
        val held = if (t.user == 0) runCatching { pm.getPackageInfo(t.pkg, PackageManager.GET_PERMISSIONS) }.getOrNull() else null
        return permissions.requested.map { name ->
            val state = permissions.runtime[name] ?: permissions.installed[name]
            val flags = state?.flags.orEmpty()
            val info = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull()
            // The system refuses fixed grants; a role's grant may be taken back, in expert mode only.
            val editable = t.lock == null && name in permissions.runtime &&
                info?.protection == PermissionInfo.PROTECTION_DANGEROUS &&
                flags.none { it == "SYSTEM_FIXED" || it == "POLICY_FIXED" || it == "GRANTED_BY_ROLE" && !t.expert }
            Grant(name, state?.allowed, editable, "GRANTED_BY_ROLE" in flags,
                grantedThroughGroup(held?.requestedPermissions, held?.requestedPermissionsFlags, name, state?.allowed))
        }
    }

    private fun permissions(t: Target, saved: JSONObject, action: String, name: String): JSONObject {
        var rows = grants(t) ?: return JSONObject().put("lock", "unknown")
        val key = "permissions:${t.identity}"
        val owned = saved.optJSONObject(key) ?: JSONObject().also { saved.put(key, it) }
        val changes = when (action) {
            "deny", "allow" -> rows.filter { it.name == name }
            "denyAll" -> rows.filter { it.editable && it.allowed == true }
            "restoreAll" -> rows.filter { it.editable && owned.optBoolean(it.name) && it.allowed == false }
            else -> emptyList()
        }
        val failed = JSONArray()
        var changed = 0
        val allow = action == "allow" || action == "restoreAll"
        for (row in changes) {
            if (!row.editable || target(t.pkg, t.uid, t.user, t.expert) != t) {
                failed.put(row.name)
                continue
            }
            if (row.allowed == allow) continue
            if (!allow) {
                owned.put(row.name, true)
                write(saved)
            }
            val verb = if (allow) "grant" else "revoke"
            command("pm", verb, "--user", "${t.user}", t.pkg, row.name)
            val current = grants(t)
            if (current == null) {
                failed.put(row.name)
                return JSONObject().put("lock", "unknown").put("failed", failed).put("changed", changed)
            }
            rows = current
            if (current.firstOrNull { it.name == row.name }?.allowed == allow) {
                changed++
                if (allow) owned.remove(row.name)
            } else {
                if (!allow && current.any { it.name == row.name && it.allowed == true }) owned.remove(row.name)
                failed.put(row.name)
            }
            write(saved)
        }
        if (action in setOf("deny", "allow") && changes.isEmpty()) failed.put(name)
        return JSONObject().put("lock", t.lock)
            .put("rows", JSONArray(rows.map {
                JSONObject().put("name", it.name).put("allowed", it.allowed).put("editable", it.editable)
                    .put("role", it.role).put("implied", it.implied)
            }))
            .put("restore", rows.any { it.editable && it.allowed == false && owned.optBoolean(it.name) })
            .put("changed", changed).put("failed", failed)
    }

    private fun connectivity(vararg args: String) = command("cmd", "connectivity", *args)

    private fun firewall(pkg: String): Firewall? {
        val enabled = when (connectivity("get-chain3-enabled")?.trim()) {
            "chain:enabled" -> true
            "chain:disabled" -> false
            else -> return null
        }
        val denied = when (connectivity("get-package-networking-enabled", pkg)?.trim()) {
            "$pkg:deny" -> true
            "$pkg:allow" -> false
            else -> return null
        }
        val boot = command("settings", "get", "global", "boot_count")?.trim()?.toIntOrNull()?.toString() ?: return null
        return Firewall(enabled, denied, boot)
    }

    private fun chainRules(): Set<Int>? {
        val dump = command("dumpsys", "connectivity", "trafficcontroller") ?: return null
        if ("current ownerMatch configuration:" !in dump) return null
        val lines = dump.lines().map(String::trim)
        val start = lines.indexOf("sUidOwnerMap:")
        val end = lines.indexOf("sUidPermissionMap:")
        if (start < 0 || end <= start) return null
        val rows = lines.subList(start + 1, end).filter(String::isNotEmpty)
        return rows.mapNotNull { line ->
            val match = firewallRow.matchEntire(line) ?: return null
            match.groupValues[1].toInt().takeIf { "OEM_DENY_3_MATCH" in match.groupValues[2].split(' ') }
        }.toSet()
    }

    /** Why the firewall rule may not be changed, or null; [warn] collects what expert mode let through. */
    private fun networkLock(t: Target, warn: MutableSet<String>): String? {
        if (t.lock != null) return t.lock
        val users = command("cmd", "package", "list", "users") ?: return "unknown"
        val lines = users.lines().filter(String::isNotBlank)
        if (lines.firstOrNull()?.trim() != "Users:") return "unknown"
        val ids = lines.drop(1).map { userList.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() ?: return "unknown" }
        return when {
            ids == listOf(0) && t.user == 0 -> null
            t.expert -> null.also { warn += "users" }
            else -> "users"
        }
    }

    private fun network(t: Target, saved: JSONObject, action: String, warn: MutableSet<String>): JSONObject {
        val before = firewall(t.pkg) ?: return JSONObject().put("lock", t.lock ?: "unsupported")
        val owned = "network:${t.identity}"
        val ownsRule = saved.optString(owned) == before.boot
        val others = !before.enabled && chainRules()?.all { it == t.uid && ownsRule } != true
        val lock = networkLock(t, warn) ?: when {
            before.denied && !ownsRule -> if (t.expert) null.also { warn += "external" } else "external"
            others -> if (t.expert) null.also { warn += "chain" } else "chain"
            else -> null
        }
        var error = false
        if (action != "network" && lock == null) {
            if (target(t.pkg, t.uid, t.user, t.expert)?.copy(warn = t.warn) != t || networkLock(t, warn) != null ||
                firewall(t.pkg) != before) {
                return JSONObject().put("lock", "unknown")
            }
            val allow = action == "networkAllow"
            if (!allow) {
                saved.put(owned, before.boot)
                if (!before.enabled) saved.put("chain", before.boot)
                write(saved)
            }
            connectivity("set-package-networking-enabled", "$allow", t.pkg)
            if (!allow && !before.enabled && firewall(t.pkg)?.denied == true) {
                if (t.expert || chainRules() == setOf(t.uid)) connectivity("set-chain3-enabled", "true")
                if (firewall(t.pkg)?.enabled == false) connectivity("set-package-networking-enabled", "true", t.pkg)
            }
            val after = firewall(t.pkg) ?: return JSONObject().put("lock", "unknown")
            error = if (allow) after.denied else !after.denied || !after.enabled
            if (!after.denied) {
                saved.remove(owned)
                if (saved.optString("chain") == before.boot && chainRules()?.isEmpty() == true) {
                    if (after.enabled) connectivity("set-chain3-enabled", "false")
                    if (firewall(t.pkg)?.enabled == false) saved.remove("chain")
                }
                write(saved)
            }
        }
        val current = firewall(t.pkg) ?: return JSONObject().put("lock", "unknown")
        return JSONObject().put("lock", lock).put("allowed", !(current.enabled && current.denied))
            .put("boot", current.boot.toInt()).put("installedAt", t.installedAt)
            .put("owned", current.denied && saved.optString(owned) == current.boot)
            .put("failed", error || action != "network" && lock != null)
    }

    /** [op]'s modes for [t], read one op at a time so package and UID modes are told apart. */
    private fun opState(t: Target, op: String): OpState? =
        command("appops", "get", "--user", "${t.user}", t.pkg, op)?.let { opState(it, op) }

    /** Sets and restores only the selected package's mode. A UID denial or unowned package denial is read-only. */
    private fun ops(t: Target, saved: JSONObject, action: String, names: List<String>): JSONObject {
        val lock = t.lock?.takeIf { it != "shared" }
        val key = "ops:${t.identity}"
        val owned = saved.optJSONObject(key) ?: JSONObject().also { saved.put(key, it) }
        val failed = JSONArray()
        if (action != "ops") {
            val op = names.single()
            val before = opState(t, op)
            val savedMode = owned.optString(op)
            if (lock != null || before == null || before.editLock(savedMode) != null ||
                target(t.pkg, t.uid, t.user, t.expert) != t
            ) {
                failed.put(op)
            } else {
                val allow = action == "opAllow"
                if (before.denied == allow) {
                    val desiredMode = if (allow) savedMode else "ignore"
                    if (!allow) {
                        owned.put(op, before.packageMode)
                        write(saved)
                    }
                    // Some phones let the shell read app ops but not change them; say so once, then stop
                    // offering writes this phone will refuse.
                    val written = runCatching {
                        Shell.run(listOf("appops", "set", "--user", "${t.user}", t.pkg, op, desiredMode))
                    }.getOrNull()
                    if (written != null && (written.output.contains("MANAGE_APP_OPS_MODES") ||
                        written.output.contains("does not have android.permission"))) {
                        opWritesDenied = true
                    }
                    val after = opState(t, op)
                    if (after == null || after.packageMode != desiredMode || after.denied == allow) failed.put(op)
                    if (after != null && after.pkg != "ignore") {
                        owned.remove(op)
                        write(saved)
                    }
                }
            }
        }
        val rows = JSONArray()
        for (op in names) {
            val state = opState(t, op) ?: continue
            rows.put(JSONObject().put("op", op).put("mode", state.mode).put("allowed", !state.denied)
                .put("lock", state.editLock(owned.optString(op))))
        }
        if (rows.length() == 0 && names.isNotEmpty()) return JSONObject().put("lock", lock ?: "unknown")
            .put("writable", !opWritesDenied).put("failed", failed)
        return JSONObject().put("lock", lock).put("ops", rows).put("writable", !opWritesDenied).put("failed", failed)
    }

    private fun write(saved: JSONObject) {
        val output = ledger.startWrite()
        try {
            output.write(saved.toString().encodeToByteArray())
            ledger.finishWrite(output)
        } catch (error: Exception) {
            ledger.failWrite(output)
            throw error
        }
    }

    /** The app's standby bucket as the system reports it (10 active … 45 restricted), or null. */
    private fun bucket(t: Target): Int? =
        command("am", "get-standby-bucket", "--user", "${t.user}", t.pkg)?.trim()?.toIntOrNull()

    private fun battery(pkg: String): String? =
        command("dumpsys", "deviceidle", "whitelist")?.let { batteryState(it, pkg) }

    private fun running(t: Target): Boolean? = runCatching {
        val result = Shell.run(listOf("dumpsys", "activity", "processes", t.pkg), timeoutMs = 5_000)
        if (result.exitCode == 0) PackageDump.processRunning(result.output, t.user) else null
    }.getOrNull()

    /**
     * Reads or changes how the app may run in the background, through Android's own controls:
     * force-stop, the standby bucket (restricted), and the user's battery-optimization exemption.
     * What it changes is kept under "background:<identity>", so it can be put back as it was.
     */
    private fun background(t: Target, saved: JSONObject, action: String): JSONObject {
        val key = "background:${t.identity}"
        val owned = saved.optJSONObject(key) ?: JSONObject()
        val lock = t.lock
        var failed = false
        if (action != "background") {
            if (lock != null || target(t.pkg, t.uid, t.user, t.expert) != t) {
                failed = true
            } else when (action) {
                "forceStop" -> {
                    command("am", "force-stop", "--user", "${t.user}", t.pkg)
                    failed = running(t) != false
                }
                "bucketRestrict" -> {
                    val before = bucket(t)
                    // Below active the app is already treated better than restricted; above restricted
                    // (an app the system never used) restricting would raise its standing, not lower it.
                    if (before == null || before < BUCKET_ACTIVE || before > BUCKET_RESTRICTED) failed = true
                    else if (before < BUCKET_RESTRICTED) {
                        owned.put("bucket", before)
                        saved.put(key, owned)
                        write(saved)
                        command("am", "set-standby-bucket", "--user", "${t.user}", t.pkg, "restricted")
                        if (bucket(t) != BUCKET_RESTRICTED) {
                            failed = true
                            owned.remove("bucket")
                        }
                    }
                }
                "bucketRestore" -> {
                    val original = owned.optInt("bucket", -1)
                    if (bucket(t) == BUCKET_RESTRICTED) {
                        command("am", "set-standby-bucket", "--user", "${t.user}", t.pkg, bucketName(original))
                        failed = bucket(t)?.let { it >= BUCKET_RESTRICTED } != false
                    }
                    if (!failed) owned.remove("bucket")
                }
                "batteryRemove" -> when (battery(t.pkg)) {
                    BATTERY_USER -> {
                        owned.put("battery", true)
                        saved.put(key, owned)
                        write(saved)
                        command("cmd", "deviceidle", "whitelist", "-${t.pkg}")
                        if (battery(t.pkg) != BATTERY_NONE) {
                            failed = true
                            owned.remove("battery")
                        }
                    }
                    BATTERY_NONE -> Unit
                    else -> failed = true
                }
                "batteryRestore" -> {
                    if (owned.optBoolean("battery") && battery(t.pkg) == BATTERY_NONE) {
                        command("cmd", "deviceidle", "whitelist", "+${t.pkg}")
                        failed = battery(t.pkg) != BATTERY_USER
                    }
                    if (!failed) owned.remove("battery")
                }
            }
            if (owned.length() == 0) saved.remove(key) else saved.put(key, owned)
            write(saved)
        }
        val now = bucket(t)
        val exempt = battery(t.pkg)
        return JSONObject().put("lock", lock)
            .put("running", running(t))
            .put("bucket", now)
            .put("bucketOwned", owned.has("bucket") && now == BUCKET_RESTRICTED)
            .put("battery", exempt)
            .put("batteryOwned", owned.optBoolean("battery") && exempt == BATTERY_NONE)
            .put("failed", failed)
    }

    internal companion object {
        /**
         * Reads `appops get <pkg> <op>`: "Uid mode: OP: mode" is the UID's, "OP: mode" the package's;
         * "No operations." means neither is set. Null when the answer is neither.
         */
        fun opState(output: String, op: String): OpState? {
            val lines = output.lines().map(String::trim)
            var pkg: String? = null
            var uid: String? = null
            for (line in lines) {
                val match = opRow.matchEntire(line) ?: continue
                if (match.groupValues[2] != op) continue
                if (match.groupValues[1].isNotEmpty()) uid = match.groupValues[3] else pkg = match.groupValues[3]
            }
            if (pkg == null && uid == null && "No operations." !in lines) return null
            return OpState(pkg, uid)
        }

        /**
         * Whether [name] is held through the permission group: the runtime listing says it was not
         * granted outright, while the package manager reports it granted, as it does for coarse
         * location once fine location is held. False when the listing already says it is granted, or
         * when the package manager does not report it at all.
         */
        fun grantedThroughGroup(declared: Array<String>?, flags: IntArray?, name: String, listedAllowed: Boolean?): Boolean {
            if (listedAllowed != false || declared == null) return false
            val index = declared.indexOf(name)
            if (index < 0) return false
            return (flags?.getOrNull(index) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
        }

        /**
         * Where `dumpsys deviceidle whitelist` puts [pkg]: "system" (the phone's own list, which only it
         * may change), "user" (exempted in the battery settings) or "none". Rows read "kind,package,uid".
         */
        fun batteryState(dump: String, pkg: String): String {
            val kinds = dump.lineSequence().map { it.trim().split(',') }.filter { it.size >= 2 && it[1] == pkg }.map { it[0] }.toList()
            return when {
                kinds.any { it.startsWith("system") } -> BATTERY_SYSTEM
                "user" in kinds -> BATTERY_USER
                else -> BATTERY_NONE
            }
        }

        /** The name `am set-standby-bucket` takes for a bucket recorded before restricting the app. */
        fun bucketName(bucket: Int): String = when {
            bucket <= 10 -> "active"
            bucket <= 20 -> "working_set"
            bucket <= 30 -> "frequent"
            bucket <= 40 -> "rare"
            else -> "active"
        }

        const val BUCKET_ACTIVE = 10
        const val BUCKET_RESTRICTED = 45
        const val BATTERY_SYSTEM = "system"
        const val BATTERY_USER = "user"
        const val BATTERY_NONE = "none"
        /** The special accesses the page lists, in the order it lists them. */
        val SPECIAL_OPS = listOf("SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS", "MANAGE_EXTERNAL_STORAGE", "GET_USAGE_STATS")

        /**
         * The package names an `appops query-op` or `pm list packages` answer lists, one per line, with any
         * "package:" prefix and anything after the name dropped.
         */
        fun packageLines(output: String): List<String> =
            output.lineSequence().map { it.trim().removePrefix("package:").substringBefore(' ') }
                .filter { packageName.matches(it) }.distinct().toList()
        private const val USER_RANGE = 100_000
        private val backgroundActions = setOf("background", "forceStop", "bucketRestrict", "bucketRestore", "batteryRemove",
            "batteryRestore")
        private val actions = setOf("permissions", "allow", "deny", "denyAll", "restoreAll", "network", "networkAllow", "networkDeny",
            "ops", "opAllow", "opDeny") + backgroundActions
        private val opRow = Regex("""(Uid mode: )?([A-Z0-9_]+): ([a-z]+)\b.*""")
        private val opList = Regex("""[A-Z0-9_]+(?:,[A-Z0-9_]+)*""")
        private val deniedModes = setOf("ignore", "deny", "errored")
        private val packageRow = Regex("""package:([A-Za-z0-9_.]+)\s+uid:(\d+)""")
        private val packageName = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)*""")
        private val userList = Regex("""UserInfo\{(\d+):[^}]*\}(?:\s+running)?""")
        private val permissionName = Regex("""[A-Za-z0-9_.]+""")
        private val firewallRow = Regex("""(\d+) ((?:[A-Z0-9_]+_MATCH)(?: [A-Z0-9_]+_MATCH)*)""")
    }
}

/**
 * What the ledger still records for each app identity, with the kinds that can still be in effect:
 * "permissions" (turned off), "ops" (turned off) and "background" (bucket, battery). Network rules are
 * kept apart and read by ownedNetworkRules, so they are left out here.
 */
internal fun changedKinds(saved: JSONObject): Map<String, JSONObject> {
    val byIdentity = LinkedHashMap<String, JSONObject>()
    for (key in saved.keys()) {
        val kind = key.substringBefore(':')
        if (kind !in setOf("permissions", "ops", "background")) continue
        saved.optJSONObject(key)?.takeIf { it.length() > 0 }
            ?.let { byIdentity.getOrPut(key.substringAfter(':')) { JSONObject() }.put(kind, it) }
    }
    return byIdentity
}
