package com.hoiekim.turnip.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The app's content: the root pager. The app is black-on-dark throughout; `TurnipTheme`, which `MainActivity` wraps
 * this in, forces the dark appearance everywhere rather than letting system controls and surfaces adapt to a light
 * system setting.
 */
@Composable
fun ContentView(modifier: Modifier = Modifier) {
    RootTabView(modifier)
}
