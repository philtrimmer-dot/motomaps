package nz.motomaps.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.motomaps.app.Format
import nz.motomaps.app.data.Ride
import nz.motomaps.app.data.RouteBuilder
import nz.motomaps.app.nav.NavRoute
import java.text.DateFormat
import java.util.Date

@Composable
fun RideScreen(
    ride: Ride,
    route: NavRoute?,
    busy: String?,
    message: String?,
    mapSaved: Boolean,
    onBack: () -> Unit,
    onPrepare: () -> Unit,
    onStart: () -> Unit,
    onSimulate: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val preview = remember(ride, route) {
        route ?: ride.referenceLine().takeIf { it.size >= 2 }?.let { RouteBuilder.lineOnly(ride, it) }
    }
    Column(Modifier.fillMaxSize().background(Mm.bg)) {
        Box(Modifier.fillMaxWidth().weight(0.45f)) {
            RideMap(preview, null, follow = false, modifier = Modifier.fillMaxSize())
            FilledTonalButton(onClick = onBack, modifier = Modifier.statusBarsPadding().padding(10.dp)) { Text("‹ Rides") }
        }
        Column(
            Modifier.fillMaxWidth().weight(0.55f).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(16.dp)
        ) {
            Text(ride.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Mm.ink)
            val dist = route?.distance ?: ride.dist
            val time = route?.duration ?: ride.time
            Text(
                listOfNotNull(
                    dist.takeIf { it > 0 }?.let { Format.distance(it) },
                    time.takeIf { it > 0 }?.let { "about " + Format.duration(it) + " riding" },
                    if (ride.days > 1) "${ride.days} days" else null,
                ).joinToString(" · "),
                color = Mm.mute,
            )
            Spacer(Modifier.height(12.dp))
            message?.let { Text(it, color = Mm.stop, modifier = Modifier.padding(bottom = 8.dp)) }
            if (busy != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(busy, color = Mm.mute)
                }
            } else if (route == null) {
                Text("Get this ride ready while you're on wifi. It saves the turn-by-turn directions and the map along the route on the phone.", color = Mm.mute, fontSize = 14.sp)
                Button(onClick = onPrepare, modifier = Modifier.padding(top = 8.dp)) { Text("Get ready for offline") }
            } else {
                val note = when {
                    route.hasTurns -> "Ready offline with turn-by-turn directions" +
                        (route.mode?.takeIf { ride.mode == null || it == "line" }?.let { if (it == "line") " following your line" else " (matched ${styleName(it)})" } ?: "") + "."
                    else -> "Ready offline. The route server's directions didn't match your planned line" +
                        " (${(route.match * 100).toInt()}% the same), so the app will follow your line without spoken turns."
                }
                Text(note, color = if (route.hasTurns) Mm.go else Mm.stop, fontSize = 14.sp)
                Text("Saved " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(route.builtAt)), color = Mm.mute, fontSize = 13.sp)
                if (!mapSaved) Text("The map along this ride isn't saved yet. Tap Refresh directions on wifi, or the map may be blank without signal.", color = Mm.stop, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.padding(top = 10.dp)) {
                    Button(onClick = onStart, colors = ButtonDefaults.buttonColors(containerColor = Mm.go, contentColor = Color.Black)) { Text("Start riding") }
                    if (nz.motomaps.app.BuildConfig.SIMULATE) {
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onSimulate) { Text("Simulate ride") }
                    }
                }
                TextButton(onClick = onPrepare) { Text("Refresh directions") }
            }
            Spacer(Modifier.height(16.dp))
            Text("Route", fontWeight = FontWeight.Bold, color = Mm.ink)
            var day = 1
            ride.wps.forEachIndexed { i, w ->
                val last = i == ride.wps.size - 1
                val colour = when { i == 0 -> Mm.go; last -> Color(0xFFE5484D); w.night -> Mm.night; w.fuel -> Mm.stop; else -> Color(0xFF5AB8FF) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Box(Modifier.size(12.dp).background(colour, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Text(w.name ?: "Point ${i + 1}", color = Mm.ink, modifier = Modifier.weight(1f))
                    if (w.fuel) Text("⛽", modifier = Modifier.padding(start = 4.dp))
                    if (w.night && !last && i > 0) Text("☾ end of day $day", color = Mm.night, fontSize = 13.sp)
                }
                if (w.night && !last && i > 0) day++
            }
            onDelete?.let {
                Spacer(Modifier.height(16.dp))
                var sure by remember { mutableStateOf(false) }
                TextButton(onClick = { if (sure) it() else sure = true }) {
                    Text(if (sure) "Tap again to remove from phone" else "Remove from phone", color = Mm.mute)
                }
            }
        }
    }
}

fun styleName(mode: String) = when (mode) {
    "fast" -> "Fastest"; "short" -> "Shortest"; "nohwy" -> "No highways"; "twisty" -> "Twisty"; "line" -> "following your line"; else -> mode
}
