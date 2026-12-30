// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.AccessRules
import com.libai4hao.mingji.data.AppKinds
import com.libai4hao.mingji.data.AttentionRules
import com.libai4hao.mingji.data.HourSummaryRow
import com.libai4hao.mingji.data.MingjiStorage
import com.libai4hao.mingji.data.MingjiStore
import com.libai4hao.mingji.data.NetworkUsage
import com.libai4hao.mingji.data.NoticeSummary
import com.libai4hao.mingji.data.PackageOwners
import com.libai4hao.mingji.data.SessionBook
import com.libai4hao.mingji.probe.MonitoringExclusions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A timeline screen's report is built once, and its notice figures come from the same timeline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitorReportFlowTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val rules by lazy { AccessRules.load(context) }
    private val attentionRules by lazy { AttentionRules.load(context) }
    private val policy = MutableStateFlow(MonitoringExclusions())
    private lateinit var store: MingjiStore

    /** Counts DNS lookup reads; a full read or an incremental read from a store revision is one pass. */
    private class CountingStore(private val real: MingjiStorage) : MingjiStorage by real {
        var lookups = 0
        override fun forEachLookup(from: Long, to: Long, uid: Int?, each: (MingjiStore.Lookup) -> Unit) {
            lookups++
            real.forEachLookup(from, to, uid, each)
        }
        override fun forEachLookupAfter(afterRowId: Long, from: Long, each: (MingjiStore.Lookup) -> Unit): Long? {
            lookups++
            return real.forEachLookupAfter(afterRowId, from, each)
        }
    }

    @Before fun open() {
        store = MingjiStore(context, policy, rules)
    }

    @After fun close() = store.close()

    @Test
    fun `a timeline report is built once and carries the notice figures`() {
        val hour = HourSummaryRow.HOUR_MS
        val start = HourSummaryRow.hourOf(System.currentTimeMillis()) - 2 * hour + 10 * 60_000L
        store.startSession(start)
        store.insertAccess(store.writableDatabase, MingjiStore.Access(
            start + 20 * 60_000L, start + 20 * 60_000L, "android:read_clipboard", 10100, "com.example.app",
            null, 1, "fg", true, 0, false, "live"
        ))

        val counting = CountingStore(store)
        val local = MutableStateFlow(MonitorController.Local(detailWanted = true))
        val flow = MonitorReportFlow(
            filesDir = context.filesDir,
            store = counting,
            rules = rules,
            owners = PackageOwners(context.packageManager, catalogPackages = { emptyList() }),
            usage = NetworkUsage(context),
            appKinds = AppKinds(context.packageManager),
            attentionRules = attentionRules,
            monitoringExclusions = policy,
            syncState = MonitorSyncState(),
            sessionBook = SessionBook({ store.sessions() }, { store.startSession(it) }, { id, t -> store.endSession(id, t) }),
            local = local,
            showIndicator = {}
        )

        flow.rebuild()

        // One read of the lookups: the summary pass and the detailed pass are no longer both built.
        assertEquals(1, counting.lookups)
        val state = local.value
        val ledger = state.ledger
        val summary = state.summary
        assertNotNull(ledger)
        assertNotNull(summary)
        assertEquals(ledger!!.timeline, summary!!.timeline)
        assertEquals(ledger.apps, summary.apps)
        assertEquals(NoticeSummary.of(ledger, System.currentTimeMillis()), summary.notice)
        assertEquals(1, summary.notice?.accesses)
    }
}