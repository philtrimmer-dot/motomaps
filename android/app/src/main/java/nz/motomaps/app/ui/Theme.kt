package nz.motomaps.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The website's colours. */
object Mm {
    val bg = Color(0xFF0F2A33)
    val panel = Color(0xFF123540)
    val line = Color(0xFF24505C)
    val ink = Color(0xFFF2F5F3)
    val mute = Color(0xFF9FB8BD)
    val accent = Color(0xFFFF4D3D)
    val go = Color(0xFF3DDC97)
    val stop = Color(0xFFFFB020)
    val night = Color(0xFFB48CFF)
}

@Composable
fun MotoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Mm.accent, onPrimary = Color.White,
            secondary = Mm.go, background = Mm.bg, surface = Mm.panel,
            onBackground = Mm.ink, onSurface = Mm.ink, surfaceVariant = Mm.line, onSurfaceVariant = Mm.mute,
        ),
        content = content,
    )
}
