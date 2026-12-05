package com.example.ui.components

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The status / navigation bar sizes of the app's own window, read before a dialog opens.
 *
 * With targetSdk 35+ dialog windows are drawn edge to edge, under the bars, but Compose inside a
 * Dialog does not receive their insets (systemBarsPadding there is 0), so a bottom panel ended
 * under the navigation buttons. The activity's window does know them: call this outside the
 * Dialog and pad the panel with the result.
 */
@Composable
fun rememberHostBarsPadding(): PaddingValues {
    val view = LocalView.current
    val density = LocalDensity.current
    return remember(view, density) {
        val ins = ViewCompat.getRootWindowInsets(view)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        fun res(name: String): Int {
            val id = view.resources.getIdentifier(name, "dimen", "android")
            return if (id != 0) view.resources.getDimensionPixelSize(id) else 0
        }
        // Without insets (not attached yet): the platform's bar sizes.
        val top = ins?.top ?: res("status_bar_height")
        val bottom = ins?.bottom ?: res("navigation_bar_height")
        with(density) { PaddingValues(top = top.toDp(), bottom = bottom.toDp().coerceAtLeast(0.dp)) }
    }
}

/** Makes the dialog window holding [dialogView] full screen and leaves the canvas undimmed. */
fun fullScreenUndimmed(dialogView: View) {
    val window = (dialogView.parent as? DialogWindowProvider)?.window ?: return
    window.setDimAmount(0f)
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
