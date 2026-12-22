// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji

import com.libai4hao.mingji.data.ManageAction
import com.libai4hao.mingji.data.PackageFacts
import com.libai4hao.mingji.probe.PackageChangeFailure
import com.libai4hao.mingji.probe.IProbeService
import com.libai4hao.mingji.probe.ProbeProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ManageAnswersTest {

    private fun facts(installed: Boolean = true, disabled: Boolean = false, suspended: Boolean = false) = PackageFacts(
        pkg = "com.example.chat", uid = 10100, preinstalled = false, persistent = false, sharedUser = null,
        installed = installed, disabled = disabled, suspendedByShell = suspended
    )

    private fun service(state: String?): IProbeService = Proxy.newProxyInstance(
        IProbeService::class.java.classLoader, arrayOf(IProbeService::class.java)
    ) { _, method, _ ->
        when {
            method.name == "packageState" -> state ?: throw IllegalStateException("probe gone")
            method.returnType == Boolean::class.javaPrimitiveType -> false
            method.returnType == Int::class.javaPrimitiveType -> 0
            else -> null
        }
    } as IProbeService

    @Test
    fun detailKeepsOutputAndVendorButNotTwice() {
        assertEquals("denied", ManageAnswers.detailOf(JSONObject().put("output", "denied")))
        assertEquals("denied\nvendor says no",
            ManageAnswers.detailOf(JSONObject().put("output", "denied").put("vendor", "vendor says no")))
        assertEquals("denied", ManageAnswers.detailOf(JSONObject().put("output", "denied").put("vendor", "denied")))
        assertNull(ManageAnswers.detailOf(JSONObject()))
        assertNull(ManageAnswers.detailOf(null))
    }

    @Test
    fun aReadBackStateDecidesWhatALostAnswerMeans() {
        // "enabled" is the integer pm state: 2 disabled, 3 disabled by the user, 0 enabled.
        assertEquals(PackageChangeFailure.UNVERIFIED,
            ManageAnswers.lostFailure(ManageAction.DISABLE, true, 2, true, false, facts(disabled = false)))
        assertEquals(PackageChangeFailure.UNVERIFIED,
            ManageAnswers.lostFailure(ManageAction.UNSUSPEND, true, 0, false, false, facts(suspended = true)))
        assertNull(ManageAnswers.lostFailure(ManageAction.DISABLE, true, 0, false, false, facts(disabled = false)))
        assertEquals(PackageChangeFailure.NOT_APPLIED,
            ManageAnswers.lostFailure(ManageAction.REMOVE, true, 0, null, false, facts(installed = true)))
        assertEquals(PackageChangeFailure.RESET_ONLY,
            ManageAnswers.lostFailure(ManageAction.REMOVE_SYSTEM, true, 2, false, true,
                facts(installed = true, disabled = true)))
    }

    private fun lost(action: ManageAction, state: String, before: PackageFacts = facts()): JSONObject =
        ManageAnswers.lostAnswer(service(state), "com.example.chat", action, false, before)

    @Test
    fun aLostDisableThatTookEffectIsUnverified() {
        val answer = lost(ManageAction.DISABLE, """{"installed":true,"enabled":2,"suspended":false}""")
        assertFalse(answer.getBoolean("ok"))
        assertEquals("UNVERIFIED", answer.getString("failure"))
    }

    @Test
    fun aLostDisableThatChangedNothingHasNoFailure() {
        val answer = lost(ManageAction.DISABLE, """{"installed":true,"enabled":0,"suspended":false}""")
        assertFalse(answer.getBoolean("ok"))
        assertFalse(answer.has("failure"))
    }

    @Test
    fun aLostEnableThatTookEffectIsUnverified() {
        val answer = lost(ManageAction.ENABLE, """{"installed":true,"enabled":1,"suspended":false}""",
            facts(disabled = true))
        assertFalse(answer.getBoolean("ok"))
        assertEquals("UNVERIFIED", answer.getString("failure"))
    }

    @Test
    fun aMissingEnabledFieldAfterALostAnswerIsUnverified() {
        val answer = lost(ManageAction.DISABLE, """{"installed":true}""")
        assertFalse(answer.getBoolean("ok"))
        assertEquals("UNVERIFIED", answer.getString("failure"))
    }

    @Test
    fun anEmptyStateAfterALostAnswerIsUnverified() {
        val answer = lost(ManageAction.DISABLE, "{}")
        assertFalse(answer.getBoolean("ok"))
        assertEquals("UNVERIFIED", answer.getString("failure"))
    }

    @Test
    fun anUnreadableStateAfterALostAnswerIsUnverified() {
        val answer = ManageAnswers.lostAnswer(service(null), "com.example.chat", ManageAction.DISABLE, false, facts())
        assertFalse(answer.getBoolean("ok"))
        assertEquals(PackageChangeFailure.UNVERIFIED.name, answer.getString("failure"))
    }

    @Test
    fun theRootPathVerifiesItsOwnCommandAndDoesNothingWhenRootIsNotSelected() {
        var ran: String? = null
        assertNull(ManageAnswers.changeAsRoot(
            service("""{"installed":true,"enabled":3}"""), "com.example.chat", ManageAction.DISABLE, 10,
            rootSelected = false, runAsRoot = { command, _ -> ran = command; "ok" }
        ))
        assertNull(ran)

        val answer = ManageAnswers.changeAsRoot(
            service("""{"installed":true,"enabled":2,"running":false}"""), "com.example.chat",
            ManageAction.DISABLE, 10, rootSelected = true, runAsRoot = { command, _ ->
                ran = command
                "Package com.example.chat new state: disabled"
            }
        )
        assertEquals("pm disable --user 10 com.example.chat", ran)
        assertTrue(answer!!.getBoolean("ok"))
        assertFalse(answer.getBoolean("running"))
        assertTrue(answer.getBoolean("root"))

        val uncertain = ManageAnswers.changeAsRoot(
            service("""{"installed":true,"enabled":0}"""), "com.example.chat", ManageAction.DISABLE, 10,
            rootSelected = true, runAsRoot = { _, _ -> null }
        )
        assertFalse(uncertain!!.getBoolean("ok"))
        assertEquals(PackageChangeFailure.UNVERIFIED.name, uncertain.getString("failure"))
    }

    @Test
    fun theRootPathRejectsAnUnsafePackageNameBeforeRunningAnything() {
        var ran = false
        assertNull(ManageAnswers.changeAsRoot(
            service("""{"installed":true,"enabled":3}"""), "com.example.chat; rm -rf /", ManageAction.DISABLE, 10,
            rootSelected = true, runAsRoot = { _, _ -> ran = true; "ok" }
        ))
        assertFalse(ran)
    }

    @Test
    fun theRootPathTreatsAMissingOrUnreadableStateAsUnverified() {
        val missingInstalled = ManageAnswers.changeAsRoot(
            service("""{"enabled":3}"""), "com.example.chat", ManageAction.DISABLE, 10,
            rootSelected = true, runAsRoot = { _, _ -> "Package com.example.chat new state: disabled" }
        )
        assertEquals(PackageChangeFailure.UNVERIFIED.name, missingInstalled!!.getString("failure"))
        assertFalse(missingInstalled.getBoolean("ok"))
        for (state in listOf("""{"installed":true,"enabled":null}""", """{"installed":true,"enabled":"3"}""")) {
            val answer = ManageAnswers.changeAsRoot(
                service(state), "com.example.chat", ManageAction.DISABLE, 10,
                rootSelected = true, runAsRoot = { _, _ -> "Package com.example.chat new state: disabled" }
            )
            assertEquals(PackageChangeFailure.UNVERIFIED.name, answer!!.getString("failure"))
            assertFalse(answer.getBoolean("ok"))
        }
        val noState = ManageAnswers.changeAsRoot(
            service(null), "com.example.chat", ManageAction.DISABLE, 10,
            rootSelected = true, runAsRoot = { _, _ -> "ok" }
        )
        assertEquals(PackageChangeFailure.UNVERIFIED.name, noState!!.getString("failure"))
    }

    @Test
    fun theRootPathRemovalNeedsOnlyTheInstalledState() {
        // An uninstalled package has no enabled value; the read-back still shows the removal worked.
        val state = service("""{"installed":false,"suspended":false}""")
        val answer = ManageAnswers.changeAsRoot(
            state, "com.example.chat", ManageAction.REMOVE, 10,
            rootSelected = true, runAsRoot = { _, _ -> "Success" }
        )
        assertTrue(answer!!.getBoolean("ok"))
        val stillThere = ManageAnswers.changeAsRoot(
            service("""{"installed":true}"""), "com.example.chat", ManageAction.REMOVE, 10,
            rootSelected = true, runAsRoot = { _, _ -> "Success" }
        )
        assertEquals(PackageChangeFailure.NOT_APPLIED.name, stillThere!!.getString("failure"))
    }

    @Test
    fun theRootPathRefusesTheNeverChangeListBeforeRunningAnything() {
        // The monitor refuses these on its shell path; the app's root shortcut must not run them either.
        for (pkg in listOf("android", "com.android.systemui")) {
            var ran = false
            val answer = ManageAnswers.changeAsRoot(
                service("""{"installed":true,"enabled":0}"""), pkg, ManageAction.DISABLE, 10,
                rootSelected = true, runAsRoot = { _, _ -> ran = true; "ok" }
            )
            assertNull(answer)
            assertFalse("$pkg must not be changed through the root shortcut", ran)
            assertTrue(pkg in ProbeProtocol.NEVER_CHANGE_PACKAGES)
        }
    }
}