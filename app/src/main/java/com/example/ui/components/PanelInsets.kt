package com.example.ui.components

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The part of the screen (top and bottom, in screen pixels) where the app may put controls:
 * its own window minus the status and navigation bars. Read outside a dialog.
 *
 * With targetSdk 35+ dialog windows are drawn edge to edge, but Compose inside a Dialog gets no
 * insets, and where the system places the dialog window differs between devices (on some it
 * starts below the status bar yet is as tall as the screen). So the panel is placed by comparing
 * its real position on screen with this area ([SafePanelBox]).
 */
@Composable
fun rememberHostSafeArea(): IntArray {
    val view = LocalView.current
    return remember(view) {
        val root = view.rootView
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val ins = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        fun res(name: String): Int {
            val id = view.resources.getIdentifier(name, "dimen", "android")
            return if (id != 0) view.resources.getDimensionPixelSize(id) else 0
        }
        val top = loc[1] + (ins?.top ?: res("status_bar_height"))
        val bottom = loc[1] + root.height - (ins?.bottom ?: res("navigation_bar_height"))
        intArrayOf(top, bottom)
    }
}

/**
 * Full-size box inside a dialog whose content stays within [safe] (from [rememberHostSafeArea]):
 * it measures where it really is on screen and pads itself out of the bars.
 */
@Composable
fun SafePanelBox(safe: IntArray, content: @Composable BoxWithConstraintsScope.() -> Unit) {
    val view = LocalView.current
    val density = LocalDensity.current
    var padTop by remember { mutableIntStateOf(0) }
    var padBottom by remember { mutableIntStateOf(0) }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .onGloballyPositioned { c ->
                val loc = IntArray(2)
                view.rootView.getLocationOnScreen(loc)
                val top = loc[1] + c.positionInWindow().y.roundToInt()
                val bottom = top + c.size.height
                padTop = (safe[0] - top).coerceAtLeast(0)
                padBottom = (bottom - safe[1]).coerceAtLeast(0)
            }
            .padding(top = with(density) { padTop.toDp() }, bottom = with(density) { padBottom.toDp() }),
        contentAlignment = Alignment.BottomCenter,
        content = content
    )
}

/**
 * Height of the navigation bar of the app's window, for popups (menus) that are drawn under it
 * with targetSdk 35+ but get no insets: their last items need this much room to scroll clear.
 */
@Composable
fun rememberNavBarHeight(): androidx.compose.ui.unit.Dp {
    val view = LocalView.current
    val density = LocalDensity.current
    return remember(view, density) {
        val ins = ViewCompat.getRootWindowInsets(view.rootView)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
        val px = ins?.bottom ?: run {
            val id = view.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (id != 0) view.resources.getDimensionPixelSize(id) else 0
        }
        with(density) { px.toDp() }
    }
}

/** Makes the dialog window holding [dialogView] full screen and leaves the canvas undimmed. */
fun fullScreenUndimmed(dialogView: View) {
    val window = (dialogView.parent as? DialogWindowProvider)?.window ?: return
    window.setDimAmount(0f)
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
