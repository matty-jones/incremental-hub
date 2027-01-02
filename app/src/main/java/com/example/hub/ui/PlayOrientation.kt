package com.example.hub.ui

import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.example.hub.games.SiliconBerylliumDeusSave

/**
 * Orientation for a live play session. Trimps locks the closed cover.
 * Silicon Beryllium Deus stays landscape in both postures.
 */
internal object PlayOrientation {
    fun locksLandscape(gameId: String?, smallestScreenWidthDp: Int): Boolean {
        if (gameId.isNullOrBlank()) return false
        if (gameId == SiliconBerylliumDeusSave.GAME_ID) return true
        return TrimpsFrame.requestsLandscape(gameId, smallestScreenWidthDp)
    }

    fun request(gameId: String?, smallestScreenWidthDp: Int): Int =
        if (locksLandscape(gameId, smallestScreenWidthDp)) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
}

@Composable
internal fun PlayOrientationLock(gameId: String) {
    val context = LocalContext.current
    val smallestWidth = LocalConfiguration.current.smallestScreenWidthDp
    val request = PlayOrientation.request(gameId, smallestWidth)
    val activity = context.findActivity()
    SideEffect {
        if (activity != null && activity.requestedOrientation != request) {
            activity.requestedOrientation = request
        }
    }
    DisposableEffect(activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
