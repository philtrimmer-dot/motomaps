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
import nz.motomaps.app.nav.StartFrom
import java.text.DateFormat
import java.util.Date

@Composable
fun RideScreen(
    ride: Ride,
    route: NavRoute?,
    busy: String?,
    message: String?,
    mapSaved: Boolean,
    /** Days of this ride already completed. */
    daysDone: Int,
    onBack: () -> Unit,
    onPrepare: () -> Unit,
    onStart: (StartFrom) -> Unit,
    onSimulate: (StartFrom) -> Unit,
    onStartOver: () -> Unit,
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
                val day = (daysDone + 1).coerceAtMost(ride.days)
                val dayStart = if (daysDone > 0) ride.wps.filterIndexed { i, w -> i > 0 && i < ride.wps.size - 1 && w.night }
                    .getOrNull(daysDone - 1)?.name ?: "tonight's stop" else null
                var choosing by remember { mutableStateOf(false) }
                Spacer(Modifier.height(10.dp))
                if (!choosing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { choosing = true }, colors = ButtonDefaults.buttonColors(containerColor = Mm.go, contentColor = Color.Black)) {
                            Text(if (daysDone > 0) "Start day $day" else "Start riding", fontWeight = FontWeight.Bold)
                        }
                        if (nz.motomaps.app.BuildConfig.SIMULATE) {
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = { onSimulate(if (daysDone > 0) StartFrom.Day(day) else StartFrom.Start) }) { Text("Simulate ride") }
                        }
                    }
                } else {
                    Text("Where are you starting from?", color = Mm.ink, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = { choosing = false; onStart(if (daysDone > 0) StartFrom.Day(day) else StartFrom.Start) },
                        colors = ButtonDefaults.buttonColors(containerColor = Mm.go, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (dayStart != null) "From $dayStart" else "From the start (${ride.wps.firstOrNull()?.name ?: "Start"})") }
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { choosing = false; onStart(StartFrom.Here) }, modifier = Modifier.fillMaxWidth()) {
                        Text("From where I am now")
                    }
                    Text("From where I am joins the route at the closest point and heads to the next waypoint, without sending you back to the start.",
                        color = Mm.mute, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    TextButton(onClick = { choosing = false }) { Text("Cancel", color = Mm.mute) }
                }
                if (daysDone > 0) TextButton(onClick = onStartOver) { Text("Start over from day 1", color = Mm.mute) }
                TextButton(onClick = onPrepare) { Text("Refresh directions") }
            }
            // A short summary instead of every waypoint
            val mids = ride.wps.drop(1).dropLast(1)
            val nights = mids.filter { it.night }.mapNotNull { it.name }
            val fuel = mids.count { it.fuel }
            Spacer(Modifier.height(14.dp))
            Text(
                "${ride.wps.firstOrNull()?.name ?: "Start"} to ${ride.wps.lastOrNull()?.name ?: "Finish"}",
                color = Mm.ink, fontWeight = FontWeight.SemiBold,
            )
            Text(
                listOfNotNull(
                    "${ride.wps.size} waypoints",
                    nights.takeIf { it.isNotEmpty() }?.let { "overnight at " + it.joinToString(", ") },
                    fuel.takeIf { it > 0 }?.let { "$it fuel stop" + if (it > 1) "s" else "" },
                ).joinToString(" · "),
                color = Mm.mute, fontSize = 14.sp,
            )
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
