package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePanelTest {
    @After fun restoreTheme() { KTheme.palette = KPalette.Dark }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test
    fun quietWatchStatusRemainsReadableOnCharcoalViewerInBothThemes() {
        val line = LiveLine("워치 연결 안 됨", "watch-panel-connection").apply {
            setTextColor(0xFF8F8B82.toInt())
        }
        KTheme.palette = KPalette.Dark
        assertEquals(KPalette.Dark.soft, line.color)
        assertTrue(contrast(line.color, KColors.Viewer) >= 4.5)

        KTheme.palette = KPalette.Light
        assertEquals(KPalette.Light.stageSoft, line.color)
        assertTrue(contrast(line.color, KColors.Viewer) >= 4.5)
    }

    @Test
    fun accentWatchStatusKeepsThemeStageAccent() {
        val line = LiveLine("워치 연결됨", "watch-panel-connection").apply {
            setTextColor(KPalette.Dark.accent.toArgb())
        }
        KTheme.palette = KPalette.Dark
        assertEquals(KPalette.Dark.accent, line.color)

        KTheme.palette = KPalette.Light
        assertEquals(KPalette.Light.stageAccent, line.color)
    }
}
