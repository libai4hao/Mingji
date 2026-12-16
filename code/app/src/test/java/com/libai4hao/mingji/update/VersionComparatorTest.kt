// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SemVer precedence, which decides whether an update is offered and whether the installer takes it. */
class VersionComparatorTest {
    @Test fun coreNumbersAreComparedAsNumbers() {
        assertTrue(VersionComparator.isNewer("0.7.2", "0.7.1"))
        assertTrue(VersionComparator.isNewer("0.8.0", "0.7.9"))
        assertTrue(VersionComparator.isNewer("1.0.0", "0.99.99"))
        assertTrue(VersionComparator.isNewer("1.10.0", "1.9.0"))
        assertFalse(VersionComparator.isNewer("1.9.0", "1.10.0"))
        assertFalse(VersionComparator.isNewer("0.7.1", "0.7.1"))
    }

    @Test fun aReleaseOutranksItsPrereleases() {
        assertTrue(VersionComparator.isNewer("1.0.0", "1.0.0-rc.1"))
        assertFalse(VersionComparator.isNewer("1.0.0-rc.1", "1.0.0"))
        assertTrue(VersionComparator.isNewer("1.0.0-rc.1", "1.0.0-beta.11"))
        assertTrue(VersionComparator.isNewer("1.0.0-beta.11", "1.0.0-beta.2"))
        assertTrue(VersionComparator.isNewer("1.0.0-beta", "1.0.0-alpha.beta"))
        assertTrue(VersionComparator.isNewer("1.0.0-alpha.beta", "1.0.0-alpha.1"))
        assertTrue(VersionComparator.isNewer("1.0.0-alpha.1", "1.0.0-alpha"))
    }

    @Test fun aNumericPrereleaseRanksBelowALetterOne() {
        // SemVer 11.4: numeric identifiers have lower precedence than alphanumeric ones.
        assertTrue(VersionComparator.isNewer("1.0.0-alpha.beta", "1.0.0-alpha.1"))
        assertFalse(VersionComparator.isNewer("1.0.0-alpha.1", "1.0.0-alpha.beta"))
    }

    @Test fun aTagAndBuildMetadataAreAcceptedButDoNotDecide() {
        assertTrue(VersionComparator.isValid("v0.7.2"))
        assertTrue(VersionComparator.isValid("1.0.0+build.5"))
        assertTrue(VersionComparator.isNewer("v1.0.0", "0.7.2"))
        assertFalse(VersionComparator.isNewer("1.0.0+b", "1.0.0+a"))
    }

    @Test fun onlyThreePartVersionsAreRead() {
        assertTrue(VersionComparator.isValid("0.7.2"))
        assertFalse(VersionComparator.isValid("0.7"))
        assertFalse(VersionComparator.isValid("01.0.0"))
        assertFalse(VersionComparator.isValid("1.0.0-01"))
        assertFalse(VersionComparator.isValid("latest"))
        // An unreadable version never justifies replacing what is installed.
        assertFalse(VersionComparator.isNewer("latest", "0.7.2"))
        assertFalse(VersionComparator.isNewer("1.0.0", "latest"))
    }
}
