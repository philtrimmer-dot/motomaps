package nz.motomaps.app.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import nz.motomaps.app.Format
import nz.motomaps.app.nav.*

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

private val panel = Color(0xF20F2A33)

/** One small swipeable box. Swipe sideways (or tap) for the next option. */
@Composable
private fun InfoBox(kind: InfoKind, other: InfoKind, value: InfoValue?, onChange: (InfoKind) -> Unit, modifier: Modifier) {
    var drag by remember { mutableFloatStateOf(0f) }
    Column(
        modifier
            .background(panel, RoundedCornerShape(14.dp))
            .pointerInput(kind, other) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = {
                        if (drag < -40) onChange(RideInfo.cycle(kind, other, +1))
                        else if (drag > 40) onChange(RideInfo.cycle(kind, other, -1))
                    },
                ) { _, dx -> drag += dx }
            }
            .clickable { onChange(RideInfo.cycle(kind, other, +1)) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(value?.value ?: "–", color = Mm.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(
            (value?.label ?: kind.label).uppercase(), color = Mm.mute, fontSize = 11.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, letterSpacing = 0.5.sp,
        )
        Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            InfoKind.entries.filter { it != other }.forEach {
                Box(Modifier.size(5.dp).background(if (it == kind) Mm.ink else Mm.line, CircleShape))
            }
        }
    }
}

private fun prefs(context: Context) = context.getSharedPreferences("riding-screen", Context.MODE_PRIVATE)

@Composable
fun NavScreen(route: NavRoute, state: NavState?, sim: Simulator?, voiceOn: Boolean, onVoice: (Boolean) -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    var recenter by remember { mutableIntStateOf(0) }
    var simSpeed by remember(sim) { mutableDoubleStateOf(1.0) }
    var simOff by remember(sim) { mutableStateOf(false) }
    // The two boxes remember what you chose, and never show the same thing.
    var boxA by remember { mutableStateOf(runCatching { InfoKind.valueOf(prefs(context).getString("a", null)!!) }.getOrDefault(InfoKind.NEXT_STOP_KM)) }
    var boxB by remember { mutableStateOf(runCatching { InfoKind.valueOf(prefs(context).getString("b", null)!!) }.getOrDefault(InfoKind.DAY_END_ARRIVAL)) }
    if (boxA == boxB) boxB = RideInfo.cycle(boxB, boxA, +1)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val boxA_ = boxA
    val boxB_ = boxB

    @Composable
    fun Instruction(modifier: Modifier) {
        val boxMod = modifier.background(panel, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp)
        when {
            state == null -> Row(boxMod, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Finding GPS… go outside with a clear view of the sky.", color = Mm.ink, fontSize = 16.sp)
            }
            state.finished -> Text("You've reached the end of the ride.", boxMod, color = Mm.go, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            state.offRoute -> Column(modifier.background(Color(0xF2B3261E), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text("Off the planned route", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("The route is ${Format.distance(state.distanceToLine)} away", color = Color.White, fontSize = 15.sp)
            }
            !route.hasTurns -> Text("Follow the red line", boxMod, color = Mm.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            else -> Column(boxMod) {
                Text(state.next?.text ?: "Continue to the finish", color = Mm.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                state.then?.let { Text("Then ${arrow(it)} ${it.street ?: it.text}", color = Mm.mute, fontSize = 14.sp, maxLines = 1) }
            }
        }
    }

    @Composable
    fun TurnBox(modifier: Modifier) {
        Column(
            modifier.background(if (state?.offRoute == true) Color(0xF2B3261E) else panel, RoundedCornerShape(16.dp)).padding(14.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                state == null -> Text("…", color = Mm.ink, fontSize = 40.sp)
                state.offRoute -> {
                    Text("↑", fontSize = 60.sp, color = Color.White, fontWeight = FontWeight.Bold, lineHeight = 62.sp, modifier = Modifier.rotate(
                        ((state.bearingToLine ?: 0.0) - (state.fix?.bearing ?: 0.0)).toFloat()))
                    Text("back to route", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                !route.hasTurns -> {
                    Text("↑", fontSize = 60.sp, color = Mm.ink, fontWeight = FontWeight.Bold, lineHeight = 62.sp)
                    Text("follow the line", color = Mm.ink, fontSize = 18.sp)
                }
                else -> {
                    Text(arrow(state.next), fontSize = 60.sp, color = Mm.ink, fontWeight = FontWeight.Bold, lineHeight = 62.sp)
                    Text(
                        if (state.distanceToNext < 50) "now" else "in ${Format.distance(state.distanceToNext)}",
                        color = Mm.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }

    /** Next turn, big, with the two swipeable boxes beside it. */
    @Composable
    fun InfoPanel(modifier: Modifier) {
        Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TurnBox(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoBox(boxA_, boxB_, state?.let { RideInfo.value(boxA_, route, it, now) },
                    onChange = { boxA = it; prefs(context).edit().putString("a", it.name).apply() },
                    modifier = Modifier.fillMaxWidth())
                InfoBox(boxB_, boxA_, state?.let { RideInfo.value(boxB_, route, it, now) },
                    onChange = { boxB = it; prefs(context).edit().putString("b", it.name).apply() },
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }

    @Composable
    fun SimBar(modifier: Modifier) {
        if (sim == null) return
        Row(
            modifier.background(Color(0xEE123540), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Simulated", color = Mm.stop, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
            for (x in listOf(1.0, 4.0, 10.0)) {
                TextButton(onClick = { simSpeed = x; sim.speedUp = x }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("${x.toInt()}×", color = if (simSpeed == x) Mm.accent else Mm.mute, fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = { simOff = !simOff; sim.sideways = if (simOff) 250.0 else 0.0 }) {
                Text(if (simOff) "Rejoin route" else "Leave route", color = Mm.ink)
            }
        }
    }

    @Composable
    fun Buttons(modifier: Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            var sure by remember { mutableStateOf(false) }
            LaunchedEffect(sure) { if (sure) { delay(4000); sure = false } }
            Button(
                onClick = { if (sure) onEnd() else sure = true },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5484D)),
            ) { Text(if (sure) "Tap to end" else "End ride") }
            Spacer(Modifier.weight(1f))
            SmallFloatingActionButton(onClick = { recenter++ }, containerColor = Mm.panel) { Text("◎", fontSize = 20.sp, color = Mm.ink) }
            Spacer(Modifier.width(8.dp))
            SmallFloatingActionButton(onClick = { onVoice(!voiceOn) }, containerColor = Mm.panel) {
                Text(if (voiceOn) "🔊" else "🔇", fontSize = 18.sp)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Mm.bg)) {
        RideMap(
            route, state?.fix, follow = true, modifier = Modifier.fillMaxSize(), recenter = recenter,
            snap = state?.takeIf { !it.offRoute && it.distanceToLine < 30 }?.snapped,
            // keep the rider clear of the panels and show more road ahead
            insets = if (landscape) Insets(top = 0.30, right = 0.42, bottom = 0.15) else Insets(top = 0.42, right = 0.0, bottom = 0.08),
        )
        if (landscape) {
            // Turn and info on the right; ride controls bottom left, over the map
            Column(
                Modifier.align(Alignment.TopEnd).fillMaxWidth(0.42f)
                    .systemBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InfoPanel(Modifier.fillMaxWidth())
                Instruction(Modifier.fillMaxWidth())
            }
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth(0.56f).systemBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SimBar(Modifier.fillMaxWidth())
                Buttons(Modifier.fillMaxWidth())
            }
        } else {
            // Top: next turn and info boxes, with the instruction in words under them
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoPanel(Modifier.fillMaxWidth())
                Instruction(Modifier.fillMaxWidth())
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SimBar(Modifier.fillMaxWidth())
                Buttons(Modifier.fillMaxWidth())
            }
        }
    }
}
