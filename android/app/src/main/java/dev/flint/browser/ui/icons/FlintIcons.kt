package dev.flint.browser.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Apple SF Symbols–inspired vector icon set for Flint.
 *
 * Uses a uniform 24×24 viewport, balanced 1.85f optical stroke weight,
 * and rounded caps/joins for a crisp iOS / macOS aesthetic.
 */
object FlintIcons {

    private val Ink = SolidColor(Color.Black)
    private const val STROKE = 1.85f

    private fun sfIcon(
        name: String,
        autoMirror: Boolean = false,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply(block).build()

    private fun ImageVector.Builder.strokePath(
        strokeWidth: Float = STROKE,
        pathData: PathBuilder.() -> Unit,
    ) {
        path(
            fill = null,
            stroke = Ink,
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = pathData,
        )
    }

    private fun ImageVector.Builder.fillPath(
        pathFillType: PathFillType = PathFillType.NonZero,
        pathData: PathBuilder.() -> Unit,
    ) {
        path(
            fill = Ink,
            pathFillType = pathFillType,
            pathBuilder = pathData,
        )
    }

    // ── Navigation & Chevrons ──────────────────────────────────────────────

    val Back: ImageVector by lazy {
        sfIcon("Back", autoMirror = true) {
            strokePath(strokeWidth = 2.0f) {
                moveTo(15f, 5f)
                lineTo(8.2f, 11.8f)
                curveTo(8.08f, 11.92f, 8.08f, 12.08f, 8.2f, 12.2f)
                lineTo(15f, 19f)
            }
        }
    }

    val Forward: ImageVector by lazy {
        sfIcon("Forward", autoMirror = true) {
            strokePath(strokeWidth = 2.0f) {
                moveTo(9f, 5f)
                lineTo(15.8f, 11.8f)
                curveTo(15.92f, 11.92f, 15.92f, 12.08f, 15.8f, 12.2f)
                lineTo(9f, 19f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        sfIcon("ChevronRight", autoMirror = true) {
            strokePath(strokeWidth = 2.0f) {
                moveTo(9.5f, 6.5f)
                lineTo(15f, 12f)
                lineTo(9.5f, 17.5f)
            }
        }
    }

    val ChevronUp: ImageVector by lazy {
        sfIcon("ChevronUp") {
            strokePath(strokeWidth = 2.0f) {
                moveTo(6.5f, 14.5f)
                lineTo(12f, 9f)
                lineTo(17.5f, 14.5f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        sfIcon("ChevronDown") {
            strokePath(strokeWidth = 2.0f) {
                moveTo(6.5f, 9.5f)
                lineTo(12f, 15f)
                lineTo(17.5f, 9.5f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        sfIcon("Refresh") {
            // Open clockwise arc (~300 deg)
            strokePath {
                moveTo(19.2f, 10.5f)
                arcTo(7.4f, 7.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.2f, 7.3f)
                arcTo(7.4f, 7.4f, 0f, isMoreThanHalf = true, isPositiveArc = false, 19.1f, 14.5f)
            }
            // Crisp arrowhead at top-right
            strokePath {
                moveTo(19.5f, 6.2f)
                lineTo(19.5f, 10.7f)
                lineTo(15.0f, 10.7f)
            }
        }
    }

    val Close: ImageVector by lazy {
        sfIcon("Close") {
            strokePath(strokeWidth = 2.0f) {
                moveTo(6.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                lineTo(6.5f, 17.5f)
            }
        }
    }

    val Add: ImageVector by lazy {
        sfIcon("Add") {
            strokePath(strokeWidth = 2.0f) {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val Remove: ImageVector by lazy {
        sfIcon("Remove") {
            strokePath(strokeWidth = 2.0f) {
                moveTo(5.5f, 12f)
                lineTo(18.5f, 12f)
            }
        }
    }

    val Check: ImageVector by lazy {
        sfIcon("Check") {
            strokePath(strokeWidth = 2.1f) {
                moveTo(5.5f, 12.5f)
                lineTo(10f, 17f)
                lineTo(18.8f, 7.2f)
            }
        }
    }

    val MoreHoriz: ImageVector by lazy {
        sfIcon("MoreHoriz") {
            fillPath {
                // Three balanced Apple-style dots
                moveTo(5.6f, 12f); arcTo(1.5f, 1.5f, 0f, true, true, 5.6f, 11.99f); close()
                moveTo(12f, 12f); arcTo(1.5f, 1.5f, 0f, true, true, 12f, 11.99f); close()
                moveTo(18.4f, 12f); arcTo(1.5f, 1.5f, 0f, true, true, 18.4f, 11.99f); close()
            }
        }
    }

    val NorthWest: ImageVector by lazy {
        sfIcon("NorthWest", autoMirror = true) {
            strokePath {
                moveTo(17.5f, 17.5f)
                lineTo(7f, 7f)
                moveTo(7f, 14.5f)
                lineTo(7f, 7f)
                lineTo(14.5f, 7f)
            }
        }
    }

    // ── Browser Core ───────────────────────────────────────────────────────

    val Home: ImageVector by lazy {
        sfIcon("Home") {
            strokePath {
                moveTo(4f, 10.6f)
                lineTo(11.3f, 4.4f)
                curveTo(11.7f, 4.05f, 12.3f, 4.05f, 12.7f, 4.4f)
                lineTo(20f, 10.6f)
                moveTo(6f, 9.2f)
                lineTo(6f, 18.5f)
                curveTo(6f, 19.33f, 6.67f, 20f, 7.5f, 20f)
                lineTo(16.5f, 20f)
                curveTo(17.33f, 20f, 18f, 19.33f, 18f, 18.5f)
                lineTo(18f, 9.2f)
            }
        }
    }

    val Search: ImageVector by lazy {
        sfIcon("Search") {
            strokePath {
                moveTo(10.5f, 4.2f)
                arcTo(6.3f, 6.3f, 0f, true, true, 10.49f, 4.2f)
                close()
                moveTo(15.2f, 15.2f)
                lineTo(19.8f, 19.8f)
            }
        }
    }

    val ZoomIn: ImageVector by lazy {
        sfIcon("ZoomIn") {
            strokePath {
                moveTo(10.5f, 4.2f)
                arcTo(6.3f, 6.3f, 0f, true, true, 10.49f, 4.2f)
                close()
                moveTo(15.2f, 15.2f)
                lineTo(19.8f, 19.8f)
                moveTo(10.5f, 8f)
                lineTo(10.5f, 13f)
                moveTo(8f, 10.5f)
                lineTo(13f, 10.5f)
            }
        }
    }

    val FindInPage: ImageVector by lazy {
        sfIcon("FindInPage") {
            strokePath {
                moveTo(14f, 3.5f)
                lineTo(7f, 3.5f)
                curveTo(5.9f, 3.5f, 5f, 4.4f, 5f, 5.5f)
                lineTo(5f, 18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                lineTo(17f, 20.5f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                lineTo(19f, 8.5f)
                lineTo(14f, 3.5f)
                close()
                moveTo(11.5f, 10f)
                arcTo(2.7f, 2.7f, 0f, true, true, 11.49f, 10f)
                close()
                moveTo(13.6f, 14.8f)
                lineTo(15.8f, 17f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        sfIcon("Lock") {
            strokePath {
                // Rounded body
                moveTo(6.5f, 10.5f)
                lineTo(17.5f, 10.5f)
                curveTo(18.33f, 10.5f, 19f, 11.17f, 19f, 12f)
                lineTo(19f, 18.5f)
                curveTo(19f, 19.6f, 18.1f, 20.5f, 17f, 20.5f)
                lineTo(7f, 20.5f)
                curveTo(5.9f, 20.5f, 5f, 19.6f, 5f, 18.5f)
                lineTo(5f, 12f)
                curveTo(5f, 11.17f, 5.67f, 10.5f, 6.5f, 10.5f)
                close()
                // Shackle
                moveTo(8.3f, 10.5f)
                lineTo(8.3f, 7.2f)
                curveTo(8.3f, 5.15f, 9.95f, 3.5f, 12f, 3.5f)
                curveTo(14.05f, 3.5f, 15.7f, 5.15f, 15.7f, 7.2f)
                lineTo(15.7f, 10.5f)
            }
        }
    }

    val LockOpen: ImageVector by lazy {
        sfIcon("LockOpen") {
            strokePath {
                moveTo(6.5f, 10.5f)
                lineTo(17.5f, 10.5f)
                curveTo(18.33f, 10.5f, 19f, 11.17f, 19f, 12f)
                lineTo(19f, 18.5f)
                curveTo(19f, 19.6f, 18.1f, 20.5f, 17f, 20.5f)
                lineTo(7f, 20.5f)
                curveTo(5.9f, 20.5f, 5f, 19.6f, 5f, 18.5f)
                lineTo(5f, 12f)
                curveTo(5f, 11.17f, 5.67f, 10.5f, 6.5f, 10.5f)
                close()
                moveTo(8.3f, 10.5f)
                lineTo(8.3f, 7.2f)
                curveTo(8.3f, 5.15f, 9.95f, 3.5f, 12f, 3.5f)
                curveTo(13.7f, 3.5f, 15.1f, 4.65f, 15.55f, 6.2f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        sfIcon("Shield") {
            strokePath {
                moveTo(12f, 3.3f)
                lineTo(19f, 6.1f)
                lineTo(19f, 11.4f)
                curveTo(19f, 16.0f, 16.0f, 19.4f, 12f, 20.8f)
                curveTo(8.0f, 19.4f, 5f, 16.0f, 5f, 11.4f)
                lineTo(5f, 6.1f)
                close()
            }
        }
    }

    val Https: ImageVector by lazy {
        sfIcon("Https") {
            strokePath {
                moveTo(12f, 3.3f)
                lineTo(19f, 6.1f)
                lineTo(19f, 11.4f)
                curveTo(19f, 16.0f, 16.0f, 19.4f, 12f, 20.8f)
                curveTo(8.0f, 19.4f, 5f, 16.0f, 5f, 11.4f)
                lineTo(5f, 6.1f)
                close()
                // Inner checkmark
                moveTo(9.2f, 12.2f)
                lineTo(11.1f, 14.1f)
                lineTo(15f, 9.8f)
            }
        }
    }

    val Share: ImageVector by lazy {
        sfIcon("Share") {
            // Authentic iOS Share sheet icon (square.and.arrow.up)
            strokePath {
                moveTo(12f, 3.5f)
                lineTo(12f, 14.5f)
                moveTo(8.2f, 7.3f)
                lineTo(12f, 3.5f)
                lineTo(15.8f, 7.3f)
                moveTo(8.5f, 10f)
                lineTo(6.5f, 10f)
                curveTo(5.4f, 10f, 4.5f, 10.9f, 4.5f, 12f)
                lineTo(4.5f, 18.5f)
                curveTo(4.5f, 19.6f, 5.4f, 20.5f, 6.5f, 20.5f)
                lineTo(17.5f, 20.5f)
                curveTo(18.6f, 20.5f, 19.5f, 19.6f, 19.5f, 18.5f)
                lineTo(19.5f, 12f)
                curveTo(19.5f, 10.9f, 18.6f, 10f, 17.5f, 10f)
                lineTo(15.5f, 10f)
            }
        }
    }

    val ContentCopy: ImageVector by lazy {
        sfIcon("ContentCopy") {
            // Apple doc.on.doc
            strokePath {
                moveTo(8.5f, 7.5f)
                lineTo(16.5f, 7.5f)
                curveTo(17.6f, 7.5f, 18.5f, 8.4f, 18.5f, 9.5f)
                lineTo(18.5f, 18.5f)
                curveTo(18.5f, 19.6f, 17.6f, 20.5f, 16.5f, 20.5f)
                lineTo(8.5f, 20.5f)
                curveTo(7.4f, 20.5f, 6.5f, 19.6f, 6.5f, 18.5f)
                lineTo(6.5f, 9.5f)
                curveTo(6.5f, 8.4f, 7.4f, 7.5f, 8.5f, 7.5f)
                close()
                moveTo(5.5f, 15.5f)
                curveTo(4.67f, 15.5f, 4f, 14.83f, 4f, 14f)
                lineTo(4f, 5.5f)
                curveTo(4f, 4.4f, 4.9f, 3.5f, 6f, 3.5f)
                lineTo(13.5f, 3.5f)
                curveTo(14.33f, 3.5f, 15f, 4.17f, 15f, 5f)
            }
        }
    }

    val OpenInNew: ImageVector by lazy {
        sfIcon("OpenInNew", autoMirror = true) {
            strokePath {
                moveTo(13f, 4.5f)
                lineTo(19.5f, 4.5f)
                lineTo(19.5f, 11f)
                moveTo(19.2f, 4.8f)
                lineTo(11f, 13f)
                moveTo(10.5f, 5.5f)
                lineTo(6.5f, 5.5f)
                curveTo(5.4f, 5.5f, 4.5f, 6.4f, 4.5f, 7.5f)
                lineTo(4.5f, 17.5f)
                curveTo(4.5f, 18.6f, 5.4f, 19.5f, 6.5f, 19.5f)
                lineTo(16.5f, 19.5f)
                curveTo(17.6f, 19.5f, 18.5f, 18.6f, 18.5f, 17.5f)
                lineTo(18.5f, 13.5f)
            }
        }
    }

    val Star: ImageVector by lazy {
        sfIcon("Star") {
            fillPath {
                moveTo(12f, 2.9f)
                lineTo(14.7f, 8.6f)
                lineTo(20.9f, 9.4f)
                lineTo(16.3f, 13.7f)
                lineTo(17.5f, 19.9f)
                lineTo(12f, 16.9f)
                lineTo(6.5f, 19.9f)
                lineTo(7.7f, 13.7f)
                lineTo(3.1f, 9.4f)
                lineTo(9.3f, 8.6f)
                close()
            }
        }
    }

    val StarOutline: ImageVector by lazy {
        sfIcon("StarOutline") {
            strokePath {
                moveTo(12f, 3.3f)
                lineTo(14.55f, 8.65f)
                lineTo(20.4f, 9.45f)
                lineTo(16.1f, 13.55f)
                lineTo(17.2f, 19.35f)
                lineTo(12f, 16.55f)
                lineTo(6.8f, 19.35f)
                lineTo(7.9f, 13.55f)
                lineTo(3.6f, 9.45f)
                lineTo(9.45f, 8.65f)
                close()
            }
        }
    }

    val Bookmark: ImageVector by lazy {
        sfIcon("Bookmark") {
            strokePath {
                moveTo(6.5f, 5.5f)
                curveTo(6.5f, 4.4f, 7.4f, 3.5f, 8.5f, 3.5f)
                lineTo(15.5f, 3.5f)
                curveTo(16.6f, 3.5f, 17.5f, 4.4f, 17.5f, 5.5f)
                lineTo(17.5f, 20.2f)
                lineTo(12f, 16.3f)
                lineTo(6.5f, 20.2f)
                close()
            }
        }
    }

    val Bookmarks: ImageVector by lazy {
        sfIcon("Bookmarks") {
            // Apple book.closed / dual bookmark
            strokePath {
                moveTo(5.5f, 6.5f)
                curveTo(5.5f, 5.4f, 6.4f, 4.5f, 7.5f, 4.5f)
                lineTo(14.5f, 4.5f)
                curveTo(15.6f, 4.5f, 16.5f, 5.4f, 16.5f, 6.5f)
                lineTo(16.5f, 20.2f)
                lineTo(11f, 16.5f)
                lineTo(5.5f, 20.2f)
                close()
                moveTo(19f, 17f)
                lineTo(19f, 4.5f)
                curveTo(19f, 3.4f, 18.1f, 2.5f, 17f, 2.5f)
                lineTo(9.5f, 2.5f)
            }
        }
    }

    val History: ImageVector by lazy {
        sfIcon("History") {
            strokePath {
                moveTo(4.6f, 10.5f)
                arcTo(7.6f, 7.6f, 0f, true, true, 5.8f, 16.4f)
                moveTo(4.5f, 6.2f)
                lineTo(4.5f, 10.6f)
                lineTo(8.9f, 10.6f)
                moveTo(12f, 8f)
                lineTo(12f, 12.2f)
                lineTo(14.8f, 14.2f)
            }
        }
    }

    val Download: ImageVector by lazy {
        sfIcon("Download") {
            strokePath {
                moveTo(12f, 3.8f)
                lineTo(12f, 14.5f)
                moveTo(8.2f, 10.8f)
                lineTo(12f, 14.6f)
                lineTo(15.8f, 10.8f)
                moveTo(5f, 16.2f)
                lineTo(5f, 18.2f)
                curveTo(5f, 19.3f, 5.9f, 20.2f, 7f, 20.2f)
                lineTo(17f, 20.2f)
                curveTo(18.1f, 20.2f, 19f, 19.3f, 19f, 18.2f)
                lineTo(19f, 16.2f)
            }
        }
    }

    val Tab: ImageVector by lazy {
        sfIcon("Tab") {
            // Safari overlapping square tabs
            strokePath {
                moveTo(4.5f, 9f)
                curveTo(4.5f, 7.9f, 5.4f, 7f, 6.5f, 7f)
                lineTo(14.5f, 7f)
                curveTo(15.6f, 7f, 16.5f, 7.9f, 16.5f, 9f)
                lineTo(16.5f, 17f)
                curveTo(16.5f, 18.1f, 15.6f, 19f, 14.5f, 19f)
                lineTo(6.5f, 19f)
                curveTo(5.4f, 19f, 4.5f, 18.1f, 4.5f, 17f)
                close()
                moveTo(8.5f, 4.5f)
                lineTo(17.5f, 4.5f)
                curveTo(18.6f, 4.5f, 19.5f, 5.4f, 19.5f, 6.5f)
                lineTo(19.5f, 15.5f)
            }
        }
    }

    val VisibilityOff: ImageVector by lazy {
        sfIcon("VisibilityOff") {
            // Apple eye.slash
            strokePath {
                moveTo(3.5f, 12f)
                curveTo(5.5f, 8.2f, 8.5f, 6.5f, 12f, 6.5f)
                curveTo(15.5f, 6.5f, 18.5f, 8.2f, 20.5f, 12f)
                curveTo(18.5f, 15.8f, 15.5f, 17.5f, 12f, 17.5f)
                curveTo(8.5f, 17.5f, 5.5f, 15.8f, 3.5f, 12f)
                close()
                moveTo(4.5f, 4.5f)
                lineTo(19.5f, 19.5f)
            }
        }
    }

    val ReaderMode: ImageVector by lazy {
        sfIcon("ReaderMode", autoMirror = true) {
            // Safari Reader document lines
            strokePath {
                moveTo(6f, 4f)
                lineTo(18f, 4f)
                curveTo(19.1f, 4f, 20f, 4.9f, 20f, 6f)
                lineTo(20f, 18f)
                curveTo(20f, 19.1f, 19.1f, 20f, 18f, 20f)
                lineTo(6f, 20f)
                curveTo(4.9f, 20f, 4f, 19.1f, 4f, 18f)
                lineTo(4f, 6f)
                curveTo(4f, 4.9f, 4.9f, 4f, 6f, 4f)
                close()
                moveTo(8f, 8.5f); lineTo(16f, 8.5f)
                moveTo(8f, 12f); lineTo(16f, 12f)
                moveTo(8f, 15.5f); lineTo(13f, 15.5f)
            }
        }
    }

    val DesktopWindows: ImageVector by lazy {
        sfIcon("DesktopWindows") {
            // Apple desktopcomputer
            strokePath {
                moveTo(5f, 4.5f)
                lineTo(19f, 4.5f)
                curveTo(20.1f, 4.5f, 21f, 5.4f, 21f, 6.5f)
                lineTo(21f, 14.5f)
                curveTo(21f, 15.6f, 20.1f, 16.5f, 19f, 16.5f)
                lineTo(5f, 16.5f)
                curveTo(3.9f, 16.5f, 3f, 15.6f, 3f, 14.5f)
                lineTo(3f, 6.5f)
                curveTo(3f, 5.4f, 3.9f, 4.5f, 5f, 4.5f)
                close()
                moveTo(12f, 16.5f); lineTo(12f, 19.8f)
                moveTo(8.5f, 19.8f); lineTo(15.5f, 19.8f)
            }
        }
    }

    val DarkMode: ImageVector by lazy {
        sfIcon("DarkMode") {
            // Sleek crescent moon
            strokePath {
                moveTo(19.3f, 14.4f)
                arcTo(7.5f, 7.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 9.6f, 4.7f)
                arcTo(5.8f, 5.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 19.3f, 14.4f)
                close()
            }
        }
    }

    val Public: ImageVector by lazy {
        sfIcon("Public") {
            // Apple globe
            strokePath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
                close()
                moveTo(3.8f, 12f); lineTo(20.2f, 12f)
                moveTo(12f, 3.5f)
                curveTo(14.8f, 6.2f, 14.8f, 17.8f, 12f, 20.5f)
                moveTo(12f, 3.5f)
                curveTo(9.2f, 6.2f, 9.2f, 17.8f, 12f, 20.5f)
            }
        }
    }

    // ── Settings & Controls ────────────────────────────────────────────────

    val Settings: ImageVector by lazy {
        sfIcon("Settings") {
            // Clean Apple gearshape
            strokePath {
                moveTo(12f, 8.7f)
                arcTo(3.3f, 3.3f, 0f, true, true, 11.99f, 8.7f)
                close()
                moveTo(12f, 3.2f); lineTo(13.1f, 5.3f); lineTo(15.4f, 4.6f)
                lineTo(15.6f, 7f); lineTo(18f, 7.3f); lineTo(17.1f, 9.5f)
                lineTo(19.2f, 10.9f); lineTo(17.5f, 12.6f); lineTo(18.6f, 14.8f)
                lineTo(16.3f, 15.6f); lineTo(16.2f, 18f); lineTo(13.9f, 17.6f)
                lineTo(12.6f, 19.7f); lineTo(10.7f, 18.2f); lineTo(8.6f, 19.4f)
                lineTo(7.7f, 17.2f); lineTo(5.3f, 17.2f); lineTo(5.6f, 14.8f)
                lineTo(3.5f, 13.5f); lineTo(4.9f, 11.5f); lineTo(3.7f, 9.4f)
                lineTo(5.9f, 8.5f); lineTo(5.9f, 6.1f); lineTo(8.3f, 6.4f)
                lineTo(9.5f, 4.3f); lineTo(11.4f, 5.6f); close()
            }
        }
    }

    val Tune: ImageVector by lazy {
        sfIcon("Tune") {
            // Apple slider.horizontal.3
            strokePath {
                moveTo(4f, 7f); lineTo(9f, 7f)
                moveTo(13f, 7f); lineTo(20f, 7f)
                moveTo(11f, 5f); arcTo(2f, 2f, 0f, true, true, 10.99f, 5f); close()

                moveTo(4f, 12f); lineTo(13f, 12f)
                moveTo(17f, 12f); lineTo(20f, 12f)
                moveTo(15f, 10f); arcTo(2f, 2f, 0f, true, true, 14.99f, 10f); close()

                moveTo(4f, 17f); lineTo(7f, 17f)
                moveTo(11f, 17f); lineTo(20f, 17f)
                moveTo(9f, 15f); arcTo(2f, 2f, 0f, true, true, 8.99f, 15f); close()
            }
        }
    }

    val Palette: ImageVector by lazy {
        sfIcon("Palette") {
            strokePath {
                moveTo(12f, 3.5f)
                curveTo(16.7f, 3.5f, 20.5f, 6.9f, 20.5f, 11.2f)
                curveTo(20.5f, 13.7f, 18.7f, 15.2f, 16.5f, 15.2f)
                lineTo(14.6f, 15.2f)
                curveTo(13.6f, 15.2f, 12.9f, 16f, 13.1f, 17f)
                curveTo(13.3f, 18.1f, 14f, 18.7f, 13.6f, 19.6f)
                curveTo(13.2f, 20.3f, 12.4f, 20.5f, 11.5f, 20.5f)
                curveTo(6.9f, 20.5f, 3.5f, 16.7f, 3.5f, 12f)
                curveTo(3.5f, 7.3f, 7.3f, 3.5f, 12f, 3.5f)
                close()
            }
            fillPath {
                moveTo(8f, 10.5f); arcTo(1.2f, 1.2f, 0f, true, true, 8f, 10.49f); close()
                moveTo(11.5f, 7.5f); arcTo(1.2f, 1.2f, 0f, true, true, 11.5f, 7.49f); close()
                moveTo(15.5f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 15.5f, 8.99f); close()
            }
        }
    }

    val Contrast: ImageVector by lazy {
        sfIcon("Contrast") {
            // Apple circle.lefthalf.filled
            strokePath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
                close()
            }
            fillPath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, false, 12f, 20.5f)
                close()
            }
        }
    }

    val ViewDay: ImageVector by lazy {
        sfIcon("ViewDay") {
            // Apple dock.rectangle
            strokePath {
                moveTo(5.5f, 4.5f)
                lineTo(18.5f, 4.5f)
                curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
                lineTo(20.5f, 17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                lineTo(3.5f, 6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                close()
                moveTo(3.5f, 15f); lineTo(20.5f, 15f)
            }
        }
    }

    val FormatSize: ImageVector by lazy {
        sfIcon("FormatSize") {
            // Apple textformat.size (aA)
            strokePath {
                // Big A
                moveTo(11f, 17.5f); lineTo(15f, 6.5f); lineTo(19f, 17.5f)
                moveTo(12.3f, 14f); lineTo(17.7f, 14f)
                // Small a
                moveTo(4f, 17.5f); lineTo(6.3f, 11f); lineTo(8.6f, 17.5f)
                moveTo(4.8f, 15.3f); lineTo(7.8f, 15.3f)
            }
        }
    }

    val Memory: ImageVector by lazy {
        sfIcon("Memory") {
            // Apple cpu
            strokePath {
                moveTo(7.5f, 6.5f); lineTo(16.5f, 6.5f)
                curveTo(17.05f, 6.5f, 17.5f, 6.95f, 17.5f, 7.5f)
                lineTo(17.5f, 16.5f)
                curveTo(17.5f, 17.05f, 17.05f, 17.5f, 16.5f, 17.5f)
                lineTo(7.5f, 17.5f)
                curveTo(6.95f, 17.5f, 6.5f, 17.05f, 6.5f, 16.5f)
                lineTo(6.5f, 7.5f)
                curveTo(6.5f, 6.95f, 6.95f, 6.5f, 7.5f, 6.5f)
                close()
                moveTo(10f, 10f); lineTo(14f, 10f); lineTo(14f, 14f); lineTo(10f, 14f); close()
                // Pins
                moveTo(9.5f, 3.5f); lineTo(9.5f, 6.5f)
                moveTo(14.5f, 3.5f); lineTo(14.5f, 6.5f)
                moveTo(9.5f, 17.5f); lineTo(9.5f, 20.5f)
                moveTo(14.5f, 17.5f); lineTo(14.5f, 20.5f)
                moveTo(3.5f, 9.5f); lineTo(6.5f, 9.5f)
                moveTo(3.5f, 14.5f); lineTo(6.5f, 14.5f)
                moveTo(17.5f, 9.5f); lineTo(20.5f, 9.5f)
                moveTo(17.5f, 14.5f); lineTo(20.5f, 14.5f)
            }
        }
    }

    val Extension: ImageVector by lazy {
        sfIcon("Extension") {
            // Apple puzzlepiece.extension
            strokePath {
                moveTo(5.5f, 7.5f)
                lineTo(9.5f, 7.5f)
                curveTo(9.5f, 5.5f, 11f, 4.2f, 12.2f, 4.2f)
                curveTo(13.4f, 4.2f, 14.8f, 5.5f, 14.8f, 7.5f)
                lineTo(18f, 7.5f)
                curveTo(18.8f, 7.5f, 19.5f, 8.2f, 19.5f, 9f)
                lineTo(19.5f, 12f)
                curveTo(17.5f, 12f, 16.5f, 13.3f, 16.5f, 14.5f)
                curveTo(16.5f, 15.7f, 17.5f, 17f, 19.5f, 17f)
                lineTo(19.5f, 19f)
                curveTo(19.5f, 19.8f, 18.8f, 20.5f, 18f, 20.5f)
                lineTo(5.5f, 20.5f)
                curveTo(4.7f, 20.5f, 4f, 19.8f, 4f, 19f)
                lineTo(4f, 9f)
                curveTo(4f, 8.2f, 4.7f, 7.5f, 5.5f, 7.5f)
                close()
            }
        }
    }

    val Info: ImageVector by lazy {
        sfIcon("Info") {
            strokePath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
                close()
                moveTo(12f, 11.5f); lineTo(12f, 16.5f)
            }
            fillPath {
                moveTo(12f, 8.2f); arcTo(1.1f, 1.1f, 0f, true, true, 12f, 8.19f); close()
            }
        }
    }

    val Bolt: ImageVector by lazy {
        sfIcon("Bolt") {
            strokePath {
                moveTo(13.2f, 3.5f)
                lineTo(5.8f, 13.2f)
                lineTo(11.6f, 13.2f)
                lineTo(10.8f, 20.5f)
                lineTo(18.2f, 10.8f)
                lineTo(12.4f, 10.8f)
                close()
            }
        }
    }

    val Warning: ImageVector by lazy {
        sfIcon("Warning") {
            strokePath {
                moveTo(11.1f, 4.4f)
                lineTo(3.4f, 18.2f)
                curveTo(3.0f, 18.9f, 3.5f, 19.8f, 4.3f, 19.8f)
                lineTo(19.7f, 19.8f)
                curveTo(20.5f, 19.8f, 21.0f, 18.9f, 20.6f, 18.2f)
                lineTo(12.9f, 4.4f)
                curveTo(12.5f, 3.7f, 11.5f, 3.7f, 11.1f, 4.4f)
                close()
                moveTo(12f, 9.5f); lineTo(12f, 13.8f)
            }
            fillPath {
                moveTo(12f, 16.8f); arcTo(1.05f, 1.05f, 0f, true, true, 12f, 16.79f); close()
            }
        }
    }

    val AutoAwesome: ImageVector by lazy {
        sfIcon("AutoAwesome") {
            // Apple sparkles
            strokePath {
                moveTo(11f, 3.5f)
                curveTo(11.8f, 8.2f, 13.8f, 10.2f, 18.5f, 11f)
                curveTo(13.8f, 11.8f, 11.8f, 13.8f, 11f, 18.5f)
                curveTo(10.2f, 13.8f, 8.2f, 11.8f, 3.5f, 11f)
                curveTo(8.2f, 10.2f, 10.2f, 8.2f, 11f, 3.5f)
                close()
                moveTo(18f, 15.5f); lineTo(18f, 20.5f)
                moveTo(15.5f, 18f); lineTo(20.5f, 18f)
            }
        }
    }

    val Block: ImageVector by lazy {
        sfIcon("Block") {
            // Apple nosign
            strokePath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
                close()
                moveTo(6.2f, 6.2f)
                lineTo(17.8f, 17.8f)
            }
        }
    }

    val Cookie: ImageVector by lazy {
        sfIcon("Cookie") {
            strokePath {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, false, 20.5f, 12f)
                curveTo(18.5f, 12f, 17.2f, 10.8f, 17.2f, 9f)
                curveTo(15.2f, 9f, 14f, 7.6f, 14f, 5.8f)
                curveTo(14f, 4.6f, 13.1f, 3.5f, 12f, 3.5f)
                close()
            }
            fillPath {
                moveTo(9f, 10f); arcTo(1.1f, 1.1f, 0f, true, true, 9f, 9.99f); close()
                moveTo(9.5f, 15.2f); arcTo(1.1f, 1.1f, 0f, true, true, 9.5f, 15.19f); close()
                moveTo(14.5f, 14.5f); arcTo(1.1f, 1.1f, 0f, true, true, 14.5f, 14.49f); close()
            }
        }
    }

    val PrivacyTip: ImageVector by lazy {
        sfIcon("PrivacyTip") {
            // Apple hand.raised
            strokePath {
                moveTo(7.5f, 13.5f)
                lineTo(7.5f, 6.5f); arcTo(1.2f, 1.2f, 0f, true, true, 9.9f, 6.5f)
                lineTo(9.9f, 11.5f)
                lineTo(9.9f, 4.8f); arcTo(1.2f, 1.2f, 0f, true, true, 12.3f, 4.8f)
                lineTo(12.3f, 11.5f)
                lineTo(12.3f, 5.6f); arcTo(1.2f, 1.2f, 0f, true, true, 14.7f, 5.6f)
                lineTo(14.7f, 12f)
                lineTo(14.7f, 7.8f); arcTo(1.2f, 1.2f, 0f, true, true, 17.1f, 7.8f)
                lineTo(17.1f, 15.5f)
                curveTo(17.1f, 18.5f, 14.8f, 20.5f, 11.8f, 20.5f)
                curveTo(9.2f, 20.5f, 7.3f, 18.8f, 5.8f, 15.5f)
                lineTo(4.7f, 13f); arcTo(1.2f, 1.2f, 0f, true, true, 6.9f, 12f)
                lineTo(7.5f, 13.5f)
            }
        }
    }

    val DeleteOutline: ImageVector by lazy {
        sfIcon("DeleteOutline") {
            // Apple trash
            strokePath {
                moveTo(4.5f, 6.5f); lineTo(19.5f, 6.5f)
                moveTo(9f, 6.5f); lineTo(9.6f, 4.2f); lineTo(14.4f, 4.2f); lineTo(15f, 6.5f)
                moveTo(6.5f, 6.5f); lineTo(7.4f, 18.6f)
                curveTo(7.5f, 19.6f, 8.3f, 20.3f, 9.3f, 20.3f)
                lineTo(14.7f, 20.3f)
                curveTo(15.7f, 20.3f, 16.5f, 19.6f, 16.6f, 18.6f)
                lineTo(17.5f, 6.5f)
                moveTo(10.3f, 10.2f); lineTo(10.6f, 16.8f)
                moveTo(13.7f, 10.2f); lineTo(13.4f, 16.8f)
            }
        }
    }

    // ── Media, Files & Downloads ───────────────────────────────────────────

    val VideoLibrary: ImageVector by lazy {
        sfIcon("VideoLibrary") {
            strokePath {
                moveTo(5.5f, 6.5f); lineTo(18.5f, 6.5f)
                curveTo(19.6f, 6.5f, 20.5f, 7.4f, 20.5f, 8.5f)
                lineTo(20.5f, 17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                lineTo(3.5f, 8.5f)
                curveTo(3.5f, 7.4f, 4.4f, 6.5f, 5.5f, 6.5f)
                close()
                moveTo(7f, 3.8f); lineTo(17f, 3.8f)
                moveTo(10.3f, 10.2f); lineTo(15.2f, 13f); lineTo(10.3f, 15.8f); close()
            }
        }
    }

    val Movie: ImageVector by lazy { VideoLibrary }

    val VideoFile: ImageVector by lazy {
        sfIcon("VideoFile") {
            strokePath {
                moveTo(14f, 3.5f); lineTo(7f, 3.5f)
                curveTo(5.9f, 3.5f, 5f, 4.4f, 5f, 5.5f)
                lineTo(5f, 18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                lineTo(17f, 20.5f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                lineTo(19f, 8.5f); close()
                moveTo(10.5f, 11f); lineTo(14.8f, 13.5f); lineTo(10.5f, 16f); close()
            }
        }
    }

    val AudioFile: ImageVector by lazy {
        sfIcon("AudioFile") {
            // Apple music.note
            strokePath {
                moveTo(9.5f, 17.2f); arcTo(2.3f, 2.3f, 0f, true, true, 9.49f, 17.2f); close()
                moveTo(11.8f, 17.2f); lineTo(11.8f, 5.2f); lineTo(18.5f, 3.8f); lineTo(18.5f, 7.6f); lineTo(11.8f, 9f)
            }
        }
    }

    val Image: ImageVector by lazy {
        sfIcon("Image") {
            // Apple photo
            strokePath {
                moveTo(5.5f, 4.5f); lineTo(18.5f, 4.5f)
                curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
                lineTo(20.5f, 17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                lineTo(3.5f, 6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                close()
                moveTo(4.5f, 16.5f); lineTo(9.5f, 11.5f); lineTo(13.5f, 15.5f)
                lineTo(15.8f, 13.2f); lineTo(19.5f, 16.8f)
            }
            fillPath {
                moveTo(15.5f, 8.8f); arcTo(1.2f, 1.2f, 0f, true, true, 15.5f, 8.79f); close()
            }
        }
    }

    val Description: ImageVector by lazy {
        sfIcon("Description") {
            strokePath {
                moveTo(14f, 3.5f); lineTo(7f, 3.5f)
                curveTo(5.9f, 3.5f, 5f, 4.4f, 5f, 5.5f)
                lineTo(5f, 18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                lineTo(17f, 20.5f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                lineTo(19f, 8.5f); close()
                moveTo(8.5f, 11.5f); lineTo(15.5f, 11.5f)
                moveTo(8.5f, 15f); lineTo(13.5f, 15f)
            }
        }
    }

    val InsertDriveFile: ImageVector by lazy {
        sfIcon("InsertDriveFile", autoMirror = true) {
            strokePath {
                moveTo(14f, 3.5f); lineTo(7f, 3.5f)
                curveTo(5.9f, 3.5f, 5f, 4.4f, 5f, 5.5f)
                lineTo(5f, 18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                lineTo(17f, 20.5f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                lineTo(19f, 8.5f); close()
                moveTo(14f, 3.5f); lineTo(14f, 8.5f); lineTo(19f, 8.5f)
            }
        }
    }

    val UploadFile: ImageVector by lazy {
        sfIcon("UploadFile") {
            strokePath {
                moveTo(14f, 3.5f); lineTo(7f, 3.5f)
                curveTo(5.9f, 3.5f, 5f, 4.4f, 5f, 5.5f)
                lineTo(5f, 18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                lineTo(17f, 20.5f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                lineTo(19f, 8.5f); close()
                moveTo(12f, 16.5f); lineTo(12f, 10.5f)
                moveTo(9.5f, 13f); lineTo(12f, 10.5f); lineTo(14.5f, 13f)
            }
        }
    }

    val FolderOpen: ImageVector by lazy {
        sfIcon("FolderOpen") {
            strokePath {
                moveTo(3.5f, 6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                lineTo(9.5f, 4.5f)
                lineTo(11.3f, 6.8f)
                lineTo(18.5f, 6.8f)
                curveTo(19.6f, 6.8f, 20.5f, 7.7f, 20.5f, 8.8f)
                lineTo(20.5f, 17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                close()
            }
        }
    }

    val FolderZip: ImageVector by lazy {
        sfIcon("FolderZip") {
            strokePath {
                moveTo(5.5f, 4.5f); lineTo(18.5f, 4.5f)
                curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
                lineTo(20.5f, 17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                lineTo(3.5f, 6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                close()
                moveTo(12f, 5f); lineTo(12f, 15f)
                moveTo(10.5f, 8f); lineTo(13.5f, 8f)
                moveTo(10.5f, 11.5f); lineTo(13.5f, 11.5f)
            }
        }
    }

    val Code: ImageVector by lazy {
        sfIcon("Code") {
            strokePath {
                moveTo(8f, 8f); lineTo(4f, 12f); lineTo(8f, 16f)
                moveTo(16f, 8f); lineTo(20f, 12f); lineTo(16f, 16f)
                moveTo(13.5f, 5.5f); lineTo(10.5f, 18.5f)
            }
        }
    }

    val Android: ImageVector by lazy {
        sfIcon("Android") {
            // Clean rounded app-package cube
            strokePath {
                moveTo(12f, 3.5f)
                lineTo(19.5f, 7.8f)
                lineTo(19.5f, 16.2f)
                lineTo(12f, 20.5f)
                lineTo(4.5f, 16.2f)
                lineTo(4.5f, 7.8f)
                close()
                moveTo(4.5f, 7.8f); lineTo(12f, 12.1f); lineTo(19.5f, 7.8f)
                moveTo(12f, 12.1f); lineTo(12f, 20.5f)
            }
        }
    }

    val PlayArrow: ImageVector by lazy {
        sfIcon("PlayArrow") {
            fillPath {
                moveTo(7.5f, 5.2f)
                curveTo(7.5f, 4.4f, 8.4f, 3.9f, 9.1f, 4.3f)
                lineTo(19.1f, 10.9f)
                curveTo(19.8f, 11.4f, 19.8f, 12.6f, 19.1f, 13.1f)
                lineTo(9.1f, 19.7f)
                curveTo(8.4f, 20.1f, 7.5f, 19.6f, 7.5f, 18.8f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        sfIcon("Pause") {
            fillPath {
                moveTo(7f, 5.2f); curveTo(7f, 4.5f, 7.5f, 4f, 8.2f, 4f)
                lineTo(9.8f, 4f); curveTo(10.5f, 4f, 11f, 4.5f, 11f, 5.2f)
                lineTo(11f, 18.8f); curveTo(11f, 19.5f, 10.5f, 20f, 9.8f, 20f)
                lineTo(8.2f, 20f); curveTo(7.5f, 20f, 7f, 19.5f, 7f, 18.8f); close()

                moveTo(13f, 5.2f); curveTo(13f, 4.5f, 13.5f, 4f, 14.2f, 4f)
                lineTo(15.8f, 4f); curveTo(16.5f, 4f, 17f, 4.5f, 17f, 5.2f)
                lineTo(17f, 18.8f); curveTo(17f, 19.5f, 16.5f, 20f, 15.8f, 20f)
                lineTo(14.2f, 20f); curveTo(13.5f, 20f, 13f, 19.5f, 13f, 18.8f); close()
            }
        }
    }
}
