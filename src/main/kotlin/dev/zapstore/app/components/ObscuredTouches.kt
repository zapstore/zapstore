package dev.zapstore.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * Drops touches that reach the surrounding window while another app's window covers part of it, for as
 * long as this is in the composition. Put it in the sheet of an action that spends sats or changes the
 * device key, so an overlay cannot tap through to it. A bottom sheet is its own window, so the flag
 * lands on the sheet and the rest of the app keeps working under a screen dimmer.
 */
@Composable
internal fun RejectObscuredTouches() {
    val view = LocalView.current
    DisposableEffect(view) {
        val before = view.filterTouchesWhenObscured
        view.filterTouchesWhenObscured = true
        onDispose { view.filterTouchesWhenObscured = before }
    }
}
