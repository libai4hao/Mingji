// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libai4hao.mingji.MonitorController
import com.libai4hao.mingji.R
import com.libai4hao.mingji.data.AppKey
import com.libai4hao.mingji.data.AppProfile

private enum class ComponentFilter(val label: Int, val desc: Int) {
    ALL(R.string.filter_all, R.string.profile_filter_all_desc),
    BOOT(R.string.profile_filter_boot, R.string.profile_filter_boot_desc),
    EXPORTED(R.string.profile_filter_exported, R.string.profile_filter_exported_desc),
    DISABLED(R.string.profile_filter_disabled, R.string.profile_filter_disabled_desc);

    fun matches(c: AppProfile.Component) = when (this) {
        ALL -> true
        BOOT -> c.boot
        EXPORTED -> c.exported
        DISABLED -> !c.enabled
    }
}

/**
 * One app as Android describes it: a header with the figures that matter most, then versions,
 * signing, related apps, native libraries and components. Read only, and only facts the system
 * reports. Long lists show their first entries until asked for the rest, so the page opens at once.
 */
@Composable
internal fun AppProfileScreen(controller: MonitorController, labels: AppLabels, key: AppKey, onBack: () -> Unit,
                              onOpenApp: (AppKey) -> Unit) {
    val context = LocalContext.current
    val pkg = key.pkg
    // Null until read; then the profile, or null inside when the app could not be read.
    val loaded by produceState<Pair<AppProfile?, Unit>?>(null, pkg) {
        value = (pkg?.let { controller.profile(it) }) to Unit
    }
    var filter by rememberSaveable(pkg) { mutableStateOf(ComponentFilter.ALL) }
    var expanded by rememberSaveable(pkg) { mutableStateOf(setOf<String>()) }
    val copied = stringResource(R.string.copied_package)
    val copy = { text: String ->
        context.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText(text, text))
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            android.widget.Toast.makeText(context, copied, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    SubScreen(stringResource(R.string.profile_title), onBack) { padding ->
        val p = loaded?.first
        LazyColumn(Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)) {
            item(key = "header") { ProfileHeader(labels, key, p) }
            if (p == null) {
                item(key = "state") {
                    if (loaded == null) Box(Modifier.fillMaxWidth().padding(top = 32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else EmptyCard(stringResource(R.string.profile_unavailable))
                }
                return@LazyColumn
            }
            item(key = "basics") {
                ProfileSection(stringResource(R.string.profile_basics))
                Card {
                    Fact(stringResource(R.string.profile_version), p.versionName ?: "—", "${p.versionCode}")
                    InsetDivider(start = 16.dp)
                    Fact(stringResource(R.string.profile_target_sdk), "${p.targetSdk}", stringResource(R.string.profile_min_sdk, p.minSdk))
                    InsetDivider(start = 16.dp)
                    Fact(stringResource(R.string.profile_installed), shortDateTime(p.installedAt))
                    InsetDivider(start = 16.dp)
                    Fact(stringResource(R.string.profile_updated), shortDateTime(p.updatedAt))
                    InsetDivider(start = 16.dp)
                    Fact(stringResource(R.string.profile_apk_size), p.apkBytes?.let { formatBytes(it) } ?: "—",
                        stringResource(R.string.profile_splits, p.splits).takeIf { p.splits > 0 })
                    InsetDivider(start = 16.dp)
                    Fact(stringResource(R.string.profile_cleartext),
                        stringResource(if (p.cleartextTraffic) R.string.profile_allowed else R.string.profile_not_allowed))
                    if (p.debuggable) {
                        InsetDivider(start = 16.dp)
                        Fact(stringResource(R.string.profile_debuggable), stringResource(R.string.profile_yes))
                    }
                    p.sharedUserId?.let {
                        InsetDivider(start = 16.dp)
                        Fact(stringResource(R.string.profile_shared_uid), it)
                    }
                }
                GroupFooter(stringResource(R.string.profile_target_sdk_desc))
            }
            item(key = "signing") {
                ProfileSection(stringResource(R.string.profile_signing))
                Card {
                    if (p.signers.isEmpty()) ListRow("—")
                    p.signers.forEachIndexed { i, sha ->
                        if (i > 0) InsetDivider(start = 16.dp)
                        ListRow("SHA-256", onClick = { copy(sha) }, extra = {
                            Text(sha, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                        })
                    }
                }
                GroupFooter(stringResource(R.string.profile_signing_desc))
            }
            if (p.sharedUidPeers.isNotEmpty()) item(key = "peers") {
                PackageGroup(stringResource(R.string.profile_shared_uid_peers), p.sharedUidPeers, labels, onOpenApp)
            }
            if (p.sameSigner.isNotEmpty()) item(key = "same-signer") {
                val all = "same-signer" in expanded
                PackageGroup(stringResource(R.string.profile_same_signer), if (all) p.sameSigner else p.sameSigner.take(FOLDED),
                    labels, onOpenApp, total = p.sameSigner.size) { expanded = expanded + "same-signer" }
            }
            item(key = "native") {
                val libs = p.nativeLibraries
                ProfileSection(stringResource(R.string.profile_native), libs?.size)
                Card {
                    when {
                        libs == null -> ListRow("—")
                        libs.isEmpty() -> ListRow(stringResource(R.string.profile_none))
                        else -> {
                            val shown = if ("native" in expanded) libs else libs.take(FOLDED)
                            shown.forEachIndexed { i, lib ->
                                if (i > 0) InsetDivider(start = 16.dp)
                                ListRow(lib.substringAfter('/'), subtitle = lib.substringBefore('/'), onClick = { copy(lib) })
                            }
                            if (shown.size < libs.size) ShowAll(libs.size) { expanded = expanded + "native" }
                        }
                    }
                }
                GroupFooter(stringResource(R.string.profile_native_desc))
            }
            item(key = "components-title") {
                ProfileSection(stringResource(R.string.profile_components), p.components.size)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    FilterChips(ComponentFilter.entries.map { stringResource(it.label) }, filter.ordinal) {
                        filter = ComponentFilter.entries[it]
                    }
                }
                Text(stringResource(filter.desc), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
            }
            components(p, filter, expanded, copy) { expanded = expanded + it }
        }
    }
}

/** The components the filter keeps, kind by kind, each kind folded to its first entries. */
private fun LazyListScope.components(p: AppProfile, filter: ComponentFilter, expanded: Set<String>,
                                    copy: (String) -> Unit, onExpand: (String) -> Unit) {
    val shown = p.components.filter(filter::matches).groupBy { it.kind }
    if (shown.isEmpty()) item(key = "components-empty") { Spacer(Modifier.height(8.dp)); EmptyCard(stringResource(R.string.profile_none)) }
    AppProfile.Kind.entries.forEach { kind ->
        val list = shown[kind] ?: return@forEach
        item(key = "kind-${kind.id}-${filter.name}") {
            Spacer(Modifier.height(12.dp))
            GroupTitle(stringResource(kindLabel(kind))) { TrailingValue(formatCount(list.size.toLong())) }
            val id = "kind-${kind.id}-${filter.name}"
            val rows = if (id in expanded) list else list.take(FOLDED)
            Card {
                rows.forEachIndexed { i, c ->
                    if (i > 0) InsetDivider(start = 16.dp)
                    val flags = listOfNotNull(
                        stringResource(R.string.profile_filter_boot).takeIf { c.boot },
                        stringResource(R.string.profile_filter_exported).takeIf { c.exported },
                        stringResource(R.string.profile_filter_disabled).takeIf { !c.enabled }
                    ).joinToString(" · ").ifEmpty { null }
                    ListRow(c.name.removePrefix(p.pkg).ifEmpty { c.name }, subtitle = flags, onClick = { copy(c.name) })
                }
                if (rows.size < list.size) ShowAll(list.size) { onExpand(id) }
            }
        }
    }
}

/** The app's icon, name and package, then its target SDK, size, native libraries and components at a glance. */
@Composable
private fun ProfileHeader(labels: AppLabels, key: AppKey, p: AppProfile?) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(labels, key.pkg, 48)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(labels.label(key), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    key.pkg?.let {
                        Text(it, Modifier.padding(top = 2.dp).copyOnClick(it), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (p != null) {
                HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    HeaderFigure("${p.targetSdk}", stringResource(R.string.profile_target_sdk), Modifier.weight(1f))
                    HeaderDivider()
                    HeaderFigure(p.apkBytes?.let { formatBytes(it) } ?: "—", stringResource(R.string.profile_apk_size), Modifier.weight(1f))
                    HeaderDivider()
                    HeaderFigure(p.nativeLibraries?.size?.toString() ?: "—", stringResource(R.string.profile_native), Modifier.weight(1f))
                    HeaderDivider()
                    HeaderFigure(formatCount(p.components.size.toLong()), stringResource(R.string.profile_components), Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun HeaderDivider() =
    VerticalDivider(Modifier.fillMaxHeight().padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun HeaderFigure(value: String, title: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** A section's title, with its count on the right. */
@Composable
private fun ProfileSection(title: String, count: Int? = null) {
    Spacer(Modifier.height(20.dp))
    GroupTitle(title) { count?.let { TrailingValue(formatCount(it.toLong())) } }
}

/** A name on the left and its value on the right, with a second line under the value when given. */
@Composable
private fun Fact(title: String, value: String, detail: String? = null) {
    ListRow(title) {
        Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ShowAll(total: Int, onClick: () -> Unit) {
    InsetDivider(start = 16.dp)
    ListRow(stringResource(R.string.profile_show_all, total), titleColor = MaterialTheme.colorScheme.onSurfaceVariant, onClick = onClick) {
        Chevron()
    }
}

@Composable
private fun PackageGroup(title: String, packages: List<String>, labels: AppLabels, onOpenApp: (AppKey) -> Unit,
                         total: Int = packages.size, onShowAll: () -> Unit = {}) {
    ProfileSection(title, total)
    val pm = LocalContext.current.packageManager
    Card {
        packages.forEachIndexed { i, other ->
            if (i > 0) InsetDivider()
            ListRow(labels.label(AppKey(0, other)), subtitle = other, leading = { AppIcon(labels, other, 32) }, onClick = {
                runCatching { pm.getPackageUid(other, 0) }.getOrNull()?.let { onOpenApp(AppKey(it, other)) }
            }) { Chevron() }
        }
        if (packages.size < total) ShowAll(total, onShowAll)
    }
}

private fun kindLabel(kind: AppProfile.Kind) = when (kind) {
    AppProfile.Kind.ACTIVITY -> R.string.profile_kind_activity
    AppProfile.Kind.SERVICE -> R.string.profile_kind_service
    AppProfile.Kind.RECEIVER -> R.string.profile_kind_receiver
    AppProfile.Kind.PROVIDER -> R.string.profile_kind_provider
}

/** Entries a long list shows before it is opened in full. */
private const val FOLDED = 20
