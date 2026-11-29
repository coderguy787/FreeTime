package com.freetime.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseCheckerTest {

    @Test
    fun compareVersions_handlesDottedVersions() {
        assertEquals(0, GitHubReleaseChecker.compareVersions("1.3", "1.3"))
        assertEquals(0, GitHubReleaseChecker.compareVersions("v1.3", "1.3"))
        assertEquals(-1, GitHubReleaseChecker.compareVersions("1.3", "1.3.1"))
        assertEquals(1, GitHubReleaseChecker.compareVersions("1.3.1", "1.3"))
        assertEquals(1, GitHubReleaseChecker.compareVersions("1.10", "1.9"))
        assertEquals(1, GitHubReleaseChecker.compareVersions("2", "1.9.9"))
        assertEquals(-1, GitHubReleaseChecker.compareVersions("1.2", "1.3"))
    }

    @Test
    fun compareVersions_ignoresSuffixes() {
        assertEquals(0, GitHubReleaseChecker.compareVersions("1.3.1", "1.3.1-debug"))
        assertEquals(0, GitHubReleaseChecker.compareVersions("1.3.1-beta", "1.3.1"))
        assertEquals(-1, GitHubReleaseChecker.compareVersions("1.3.0-rc1", "1.3.1"))
    }

    @Test
    fun isOutdated_comparesAgainstRunningVersion() {
        // The running app is 1.3 (debug builds add "-dev-debug").
        assertFalse(GitHubReleaseChecker.isOutdated("1.2"))
        assertFalse(GitHubReleaseChecker.isOutdated("1.3"))
        assertTrue(GitHubReleaseChecker.isOutdated("1.3.1"))
        assertTrue(GitHubReleaseChecker.isOutdated("1.4"))
        assertTrue(GitHubReleaseChecker.isOutdated("v2.0"))
    }
}
