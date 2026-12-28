package com.raival.compose.file.explorer.common.ui

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** Sets the status bar color/icon appearance, restoring the previous values on dispose. */
@Composable
fun StatusBarColorEffect(color: Color, darkIcons: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, color, darkIcons) {
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: (view.context as? Activity)?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            @Suppress("DEPRECATION")
            val previousColor = window.statusBarColor
            val previousLight = controller.isAppearanceLightStatusBars
            @Suppress("DEPRECATION")
            window.statusBarColor = color.toArgb()
            controller.isAppearanceLightStatusBars = darkIcons
            onDispose {
                @Suppress("DEPRECATION")
                window.statusBarColor = previousColor
                controller.isAppearanceLightStatusBars = previousLight
            }
        }
    }
}
