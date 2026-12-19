package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Test

class PmVerdictTest {
    @Test fun successIsClean() = assertEquals(PmVerdict.CLEAN, classifyPm(0, "Success"))

    @Test fun aCommandThatNeverAnsweredHasToBeReadBack() = assertEquals(PmVerdict.AMBIGUOUS, classifyPm(null, "pm timed out"))

    @Test fun exitZeroWithFailureLookingTextHasToBeReadBack() {
        assertEquals(PmVerdict.AMBIGUOUS, classifyPm(0, "Success\nWarning: Exception while logging"))
    }

    @Test fun aNonZeroExitIsAPlainFailure() = assertEquals(PmVerdict.FAILED, classifyPm(1, "Failure [DELETE_FAILED_INTERNAL_ERROR]"))

    @Test fun aPermissionDenialIsDeniedWhateverTheExitCode() {
        assertEquals(PmVerdict.DENIED, classifyPm(0, "java.lang.SecurityException: Permission Denial"))
        assertEquals(PmVerdict.DENIED, classifyPm(null, "Permission denied"))
    }
}
