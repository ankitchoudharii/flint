package dev.flint.browser.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.FrameLayout
import android.view.ViewGroup
import dev.flint.browser.web.TabManager

/**
 * Hosts the active tab's [android.webkit.WebView] inside Compose.
 *
 * The [AndroidView] creates a single [FrameLayout] container once; on every
 * recomposition triggered by a tab change we attach the newly-active WebView into
 * it (detaching the old one). WebViews are owned by [TabManager], so this never
 * destroys them — it only moves which one is visible. That is what lets tabs stay
 * warm (or be slept) independently of the UI.
 */
@Composable
fun WebViewContainer(
    tabManager: TabManager,
    activeTabId: Long,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            FrameLayout(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        update = { container ->
            val web = tabManager.activeWebView
            val current = container.getChildAt(0)
            when {
                web != null && current !== web -> {
                    container.removeAllViews()
                    container.addView(
                        web,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                web == null && container.childCount > 0 -> container.removeAllViews()
            }
        },
    )
}