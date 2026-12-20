package nz.motomaps.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "New version available", shown at the bottom of the rides screens, never while riding. */
@Composable
fun UpdateBanner(version: String, progress: Float?, error: String?, onUpdate: () -> Unit, onLater: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)
            .background(Color(0xFF1B4B59), RoundedCornerShape(14.dp)).padding(14.dp)
    ) {
        Text("New version available", color = Mm.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(
            error ?: if (progress != null) "Downloading version $version…" else "Version $version is ready to download. Android will ask you to confirm the install.",
            color = if (error != null) Mm.stop else Mm.mute, fontSize = 14.sp,
        )
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        } else {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onUpdate) { Text("Update") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onLater) { Text("Later", color = Mm.mute) }
            }
        }
    }
}
