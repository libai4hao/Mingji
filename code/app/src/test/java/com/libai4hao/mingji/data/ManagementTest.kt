// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What may be done to a package, without a phone: the decisions that keep the app from disabling
 * something the phone needs, and the guards that keep a package name out of a shell command.
 */
class ManagementTest {
    private val rules = ManageRules.parse(
        """
        {
          "sharedUsers": ["android.uid.system"],
          "protectedPackages": ["com.android.providers.contacts"],
          "cautionPackages": ["com.maker.sync"],
          "cautionPrefixes": ["com.maker."],
          "corePackages": ["com.android.systemui"]
        }
        """.trimIndent()
    )

    private fun app(
        pkg: String = "com.example.app",
        uid: Int = 10_123,
        preinstalled: Boolean = false,
        persistent: Boolean = false,
        sharedUser: String? = null,
        installed: Boolean = true,
        disabled: Boolean = false,
        hasCode: Boolean? = true,
        launchable: Boolean = true,
        roles: Set<String> = emptySet(),
        installer: String? = "com.android.vending",
        factoryPreload: Boolean = false,
        suspendedByShell: Boolean = false
    ) = PackageFacts(pkg, uid, preinstalled, persistent, sharedUser, installed, disabled, hasCode, launchable,
        roles, installer, factoryPreload, suspendedByShell = suspendedByShell)

    @Test fun theAppItselfIsNeverTouched() {
        assertEquals(Refusal.Reason.SELF, Management.refusal(app(pkg = SELF), rules, SELF)?.reason)
        assertEquals(Refusal.Reason.SELF, Management.refusal(app(pkg = SELF), rules, SELF, expert = true)?.reason)
        assertFalse(Management.expertUnlocks(app(pkg = SELF), rules, SELF))
    }

    @Test fun aPlatformIdentityIsRefusedUntilExpertMode() {
        val system = app(pkg = "com.android.phone", uid = 1_000)
        assertEquals(Refusal.Reason.PLATFORM, Management.refusal(system, rules, SELF)?.reason)
        assertNull(Management.refusal(system, rules, SELF, expert = true))
        assertTrue(Management.expertUnlocks(system, rules, SELF))
    }

    @Test fun whatWouldLeaveNoWayBackStaysRefusedInExpertMode() {
        val persistentApp = app(pkg = "com.android.phone", uid = 1_000, persistent = true)
        assertEquals(Refusal.Reason.PLATFORM, Management.refusal(persistentApp, rules, SELF, expert = true)?.reason)
        val core = app(pkg = "com.android.systemui", uid = 1_012, persistent = true)
        assertEquals(Refusal.Reason.PLATFORM, Management.refusal(core, rules, SELF, expert = true)?.reason)
        // Shared with the system's own identity, but not persistent: expert mode may change it.
        val shared = app(pkg = "com.android.providers.settings", uid = 10_050, sharedUser = "android.uid.system")
        assertEquals(Refusal.Reason.PLATFORM, Management.refusal(shared, rules, SELF)?.reason)
        assertNull(Management.refusal(shared, rules, SELF, expert = true))
    }

    @Test fun theKeyboardInUseIsRefusedInEveryMode() {
        val keyboard = app(pkg = "com.example.keys", roles = setOf("keyboard"))
        assertEquals(Refusal(Refusal.Reason.ROLE, "keyboard"), Management.refusal(keyboard, rules, SELF))
        assertEquals(Refusal(Refusal.Reason.ROLE, "keyboard"), Management.refusal(keyboard, rules, SELF, expert = true))
        assertFalse(Management.expertUnlocks(keyboard, rules, SELF))
    }

    @Test fun aProtectedPackageAndADefaultRoleNeedExpertMode() {
        val protected = app(pkg = "com.android.providers.contacts", uid = 10_200)
        assertEquals(Refusal.Reason.PROTECTED, Management.refusal(protected, rules, SELF)?.reason)
        assertNull(Management.refusal(protected, rules, SELF, expert = true))
        val home = app(roles = setOf("home"))
        assertEquals(Refusal(Refusal.Reason.ROLE, "home"), Management.refusal(home, rules, SELF))
        assertNull(Management.refusal(home, rules, SELF, expert = true))
    }

    @Test fun anOrdinaryAppIsAllowed() {
        assertNull(Management.refusal(app(), rules, SELF))
        assertNull(Management.refusal(app(), rules, SELF, expert = true))
    }

    @Test fun actionsFollowTheStateThePackageIsIn() {
        assertEquals(listOf(ManageAction.DISABLE, ManageAction.UNINSTALL), Management.actions(app(), allowRemove = true))
        assertEquals(listOf(ManageAction.ENABLE, ManageAction.UNINSTALL),
            Management.actions(app(disabled = true), allowRemove = true))
        assertEquals(listOf(ManageAction.UNSUSPEND, ManageAction.UNINSTALL),
            Management.actions(app(suspendedByShell = true, disabled = true), allowRemove = true))
        assertEquals(listOf(ManageAction.DISABLE), Management.actions(app(preinstalled = true), allowRemove = false))
        assertEquals(listOf(ManageAction.DISABLE, ManageAction.REMOVE, ManageAction.REMOVE_SYSTEM),
            Management.actions(app(preinstalled = true), allowRemove = true))
        // A persistent app is how the phone boots; taking it off the whole phone is not offered.
        assertEquals(listOf(ManageAction.DISABLE, ManageAction.REMOVE),
            Management.actions(app(preinstalled = true, persistent = true), allowRemove = true))
        assertEquals(listOf(ManageAction.RESTORE),
            Management.actions(app(preinstalled = true, installed = false), allowRemove = true))
    }

    @Test fun nothingIsOfferedForAPackageWithoutItsOwnCodeOrAName() {
        assertEquals(emptyList<ManageAction>(), Management.actions(app(hasCode = false), allowRemove = true))
        assertEquals(emptyList<ManageAction>(), Management.actions(app(uid = -1), allowRemove = true))
        assertEquals(emptyList<ManageAction>(), Management.actions(app(pkg = "nodots"), allowRemove = true))
        assertEquals(emptyList<ManageAction>(), Management.actions(app(installed = false), allowRemove = true))
    }

    @Test fun riskNamesWhatChangingTheAppMayDisturb() {
        assertEquals(Risk.CORE, Management.risk(app(uid = 1_000), rules))
        assertEquals(Risk.PROTECTED, Management.risk(app(pkg = "com.android.providers.contacts", uid = 10_200), rules))
        assertEquals(Risk.ROLE, Management.risk(app(roles = setOf("sms")), rules))
        assertEquals(Risk.LISTED, Management.risk(app(pkg = "com.maker.sync"), rules))
        assertEquals(Risk.LISTED, Management.risk(app(pkg = "com.maker.tool"), rules))
        assertEquals(Risk.BACKGROUND, Management.risk(app(preinstalled = true, launchable = false), rules))
        assertNull(Management.risk(app(), rules))
    }

    @Test fun whereTheAppCameFrom() {
        assertEquals(AppSource.PREINSTALLED, Management.source(app(preinstalled = true)))
        assertEquals(AppSource.PREINSTALLED, Management.source(app(factoryPreload = true)))
        assertEquals(AppSource.STORE, Management.source(app(installer = "com.android.vending")))
        assertEquals(AppSource.SIDELOADED, Management.source(app(installer = null)))
        assertEquals(AppSource.SIDELOADED, Management.source(app(installer = "com.android.packageinstaller")))
        assertEquals(AppSource.SIDELOADED, Management.source(app(installer = "com.android.shell")))
    }

    @Test fun aPackageNameIsAlsoASafeDirectoryAndCommandWord() {
        assertTrue(Management.isPackageName("com.example.app"))
        assertTrue(Management.isPackageName("com.example.app_2"))
        assertFalse(Management.isPackageName("nodots"))
        assertFalse(Management.isPackageName("com..app"))
        assertFalse(Management.isPackageName("com.exa-mple.app"))
        assertFalse(Management.isPackageName("com.example.app;rm -rf /"))
        // The inventory also holds modules and components without two parts.
        assertTrue(Management.isCatalogPackage("nodots"))
        assertTrue(Management.isCatalogPackage("com.example.app"))
    }

    @Test fun factoryInstallTime() {
        assertTrue(Management.isFactoryTime(1_000_000 + 60_000, 1_000_000))
        assertFalse(Management.isFactoryTime(1_000_000 + 10 * 60_000, 1_000_000))
        assertFalse(Management.isFactoryTime(1_000_000 - 1, 1_000_000))
    }

    @Test fun onlyRemovingAPreinstalledAppForThisUserKeepsData() {
        assertTrue(Management.keepDataFor(ManageAction.REMOVE))
        ManageAction.entries.filter { it != ManageAction.REMOVE }
            .forEach { assertFalse(it.name, Management.keepDataFor(it)) }
    }

    @Test fun undoActionsAndTheReasonsTheyNeedNoGuard() {
        assertTrue(Management.isUndo(ManageAction.ENABLE))
        assertTrue(Management.isUndo(ManageAction.UNSUSPEND))
        assertTrue(Management.isUndo(ManageAction.RESTORE))
        assertTrue(Management.isUndo(ManageAction.REINSTALL))
        assertFalse(Management.isUndo(ManageAction.DISABLE))
        assertFalse(Management.isUndo(ManageAction.UNINSTALL))
        assertFalse(Management.isUndo(ManageAction.REMOVE))
        assertFalse(Management.isUndo(ManageAction.REMOVE_SYSTEM))
    }

    private companion object {
        const val SELF = "com.libai4hao.mingji"
    }
}
