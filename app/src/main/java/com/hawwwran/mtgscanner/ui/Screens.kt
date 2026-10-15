package com.hawwwran.mtgscanner.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hawwwran.mtgscanner.AppContainer
import com.hawwwran.mtgscanner.MtgScannerApp

@Composable
fun rememberContainer(): AppContainer {
    val context = LocalContext.current
    return remember { (context.applicationContext as MtgScannerApp).container }
}

/**
 * Whether this screen is still the one shown: work finishing in the background navigates only
 * then. A screen just left stays composed through the exit animation, and navigating from it
 * would pop or push once more.
 */
@Composable
fun rememberIsShown(): () -> Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(lifecycle) { { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) } }
}
