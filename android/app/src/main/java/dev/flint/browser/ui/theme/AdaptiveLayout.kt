package dev.flint.browser.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

/** Standard Material 3 Medium/Expanded breakpoint for tablets & foldables. */
private const val TABLET_MIN_WIDTH_DP = 600
private const val WIDE_TABLET_MIN_WIDTH_DP = 840

/** Comfortable maximum width for lists, settings, and prose on large screens. */
val TabletContentMaxWidth = 720.dp

/** Comfortable maximum width for grid-based surfaces (NewTabPage, TabGrid) on tablets. */
val TabletGridMaxWidth = 960.dp

@Composable
fun rememberIsTablet(): Boolean =
    LocalConfiguration.current.screenWidthDp >= TABLET_MIN_WIDTH_DP

@Composable
fun rememberIsWideTablet(): Boolean =
    LocalConfiguration.current.screenWidthDp >= WIDE_TABLET_MIN_WIDTH_DP
