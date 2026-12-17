package com.libai4hao.mingji

import com.libai4hao.mingji.MonitorController.ManageStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ManageStatusTest {
    @Test fun backupUnverifiedIsDistinctTamperedStatus() {
        assertEquals(ManageStatus.BACKUP_TAMPERED, manageStatusFor("BACKUP_UNVERIFIED"))
    }

    @Test fun otherFailuresKeepTheirStatuses() {
        assertEquals(ManageStatus.PERMISSION_DENIED, manageStatusFor("PERMISSION_DENIED"))
        assertEquals(ManageStatus.NOT_APPLIED, manageStatusFor("NOT_APPLIED"))
        assertEquals(ManageStatus.UNVERIFIED, manageStatusFor("UNVERIFIED"))
        assertEquals(ManageStatus.RESET_ONLY, manageStatusFor("RESET_ONLY"))
        assertEquals(ManageStatus.VENDOR_BLOCKED, manageStatusFor("VENDOR_BLOCKED"))
        assertEquals(ManageStatus.POLICY_BLOCKED, manageStatusFor("POLICY_BLOCKED"))
    }

    @Test fun unknownOrMissingFailureFallsBackToFailed() {
        assertEquals(ManageStatus.FAILED, manageStatusFor(null))
        assertEquals(ManageStatus.FAILED, manageStatusFor(""))
        assertEquals(ManageStatus.FAILED, manageStatusFor("SOMETHING_ELSE"))
    }
}
