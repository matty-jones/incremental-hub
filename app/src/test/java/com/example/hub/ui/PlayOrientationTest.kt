package com.example.hub.ui

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayOrientationTest {
    @Test
    fun trimpsLocksOnlyTheClosedCover() {
        assertTrue(PlayOrientation.locksLandscape("trimps", 411))
        assertFalse(PlayOrientation.locksLandscape("trimps", 701))
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PlayOrientation.request("trimps", 411),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            PlayOrientation.request("trimps", 701),
        )
    }

    @Test
    fun siliconBerylliumDeusLocksLandscapeInBothPostures() {
        assertTrue(PlayOrientation.locksLandscape("silicon-beryllium-deus", 411))
        assertTrue(PlayOrientation.locksLandscape("silicon-beryllium-deus", 701))
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PlayOrientation.request("silicon-beryllium-deus", 411),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PlayOrientation.request("silicon-beryllium-deus", 701),
        )
    }

    @Test
    fun otherGamesAndHubStayUnspecified() {
        assertFalse(PlayOrientation.locksLandscape("shark-incremental", 411))
        assertFalse(PlayOrientation.locksLandscape("ethereal-farm", 701))
        assertFalse(PlayOrientation.locksLandscape(null, 411))
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            PlayOrientation.request("shark-incremental", 411),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            PlayOrientation.request(null, 701),
        )
    }

    @Test
    fun twoLandscapeRequestsStayLandscape() {
        val coverTrimps = PlayOrientation.request("trimps", 411)
        val coverSbd = PlayOrientation.request("silicon-beryllium-deus", 411)
        val innerSbd = PlayOrientation.request("silicon-beryllium-deus", 701)
        assertEquals(coverTrimps, coverSbd)
        assertEquals(coverSbd, innerSbd)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, innerSbd)
    }
}
