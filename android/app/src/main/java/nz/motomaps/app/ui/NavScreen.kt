package nz.motomaps.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.motomaps.app.Format
import nz.motomaps.app.nav.Maneuver
import nz.motomaps.app.nav.NavRoute
import nz.motomaps.app.nav.NavState
import nz.motomaps.app.nav.Simulator

fun arrow(m: Maneuver?): String = when (m?.type) {
    9, 18, 20, 23, 37 -> "↗"
    10 -> "↱"
    11 -> "↘"
    12, 13 -> "↶"
    14 -> "↙"
    15 -> "↰"
    16, 19, 21, 24, 38 -> "↖"
    26, 27 -> "⟳"
    28, 29 -> "⛴"
    4, 5, 6 -> "⚑"
    else -> "↑"
}

@Composable
fun NavScreen(route: NavRoute, state: NavState?, sim: Simulator?, voiceOn: Boolean, onVoice: (Boolean) -> Unit, onEnd: () -> Unit) {
    var recenter by remember { mutableIntStateOf(0) }
    var simSpeed by remember(sim) { mutableDoubleStateOf(1.0) }
    var simOff by remember(sim) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Mm.bg)) {
        RideMap(
            route, state?.fix, follow = true, modifier = Modifier.fillMaxSize(), recenter = recenter,
            snap = state?.takeIf { !it.offRoute && it.distanceToLine < 30 }?.snapped,
        )

        // Next instruction
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp)) {
            val boxMod = Modifier.fillMaxWidth().background(Color(0xEE0F2A33), RoundedCornerShape(16.dp)).padding(14.dp)
            when {
                state == null -> Row(boxMod, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Finding GPS… go outside with a clear view of the sky.", color = Mm.ink, fontSize = 17.sp)
                }
                state.finished -> Text("You've reached the end of the ride.", boxMod, color = Mm.go, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                state.offRoute -> Row(boxMod.background(Color(0xEEB3261E), RoundedCornerShape(16.dp)), verticalAlignment = Alignment.CenterVertically) {
                    Text("↑", fontSize = 44.sp, color = Color.White, modifier = Modifier.rotate(
                        ((state.bearingToLine ?: 0.0) - (state.fix?.bearing ?: 0.0)).toFloat()))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Off the planned route", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("The route is ${Format.distance(state.distanceToLine)} away", color = Color.White, fontSize = 15.sp)
                    }
                }
                !route.hasTurns -> Row(boxMod, verticalAlignment = Alignment.CenterVertically) {
                    Text("Follow the red line", color = Mm.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                else -> Row(boxMod, verticalAlignment = Alignment.CenterVertically) {
                    Text(arrow(state.next), fontSize = 48.sp, color = Mm.ink, modifier = Modifier.width(56.dp))
                    Column(Modifier.weight(1f)) {
                        Text(Format.distance(state.distanceToNext), color = Mm.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text(state.next?.text ?: "Continue to the finish", color = Mm.ink, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        state.then?.let { Text("Then ${arrow(it)} ${it.street ?: it.text}", color = Mm.mute, fontSize = 14.sp, maxLines = 1) }
                    }
                }
            }
        }

        // Ride info
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(10.dp)) {
            if (sim != null) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0xEE123540), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Simulated ride", color = Mm.stop, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    for (x in listOf(1.0, 4.0, 10.0)) {
                        TextButton(onClick = { simSpeed = x; sim.speedUp = x }) {
                            Text("${x.toInt()}×", color = if (simSpeed == x) Mm.accent else Mm.mute, fontWeight = FontWeight.Bold)
                        }
                    }
                    TextButton(onClick = { simOff = !simOff; sim.sideways = if (simOff) 250.0 else 0.0 }) {
                        Text(if (simOff) "Rejoin route" else "Leave route", color = Mm.ink)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmallFloatingActionButton(onClick = { recenter++ }, containerColor = Mm.panel) { Text("◎", fontSize = 20.sp, color = Mm.ink) }
                Spacer(Modifier.width(8.dp))
                SmallFloatingActionButton(onClick = { onVoice(!voiceOn) }, containerColor = Mm.panel) {
                    Text(if (voiceOn) "🔊" else "🔇", fontSize = 18.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().background(Color(0xEE0F2A33), RoundedCornerShape(16.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
                    Text(Format.speed(state?.fix?.speed), color = Mm.ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text("km/h", color = Mm.mute, fontSize = 12.sp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (state != null) {
                        Text("${Format.distance(state.remaining)} to go · ${Format.duration(state.remainingTime)}", color = Mm.ink, fontSize = 15.sp)
                        state.nextStop?.let {
                            Text(
                                (if (it.night) "☾ " else if (it.fuel) "⛽ " else "") + "${it.name} in ${Format.distance(state.distanceToStop)}",
                                color = if (it.night) Mm.night else Mm.mute, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (route.stops.count { it.night } > 0) Text("Day ${state.day}", color = Mm.mute, fontSize = 13.sp)
                    } else Text(route.rideName, color = Mm.ink)
                }
                var sure by remember { mutableStateOf(false) }
                LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(4000); sure = false } }
                Button(
                    onClick = { if (sure) onEnd() else sure = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5484D)),
                ) { Text(if (sure) "Tap to end" else "End ride") }
            }
        }
    }
}
