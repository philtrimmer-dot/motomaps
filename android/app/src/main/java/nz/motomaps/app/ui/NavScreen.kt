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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.TextAutoSize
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

/** No joined-up letters (the font joins "fi", which hides the dot on the i). */
private val noLigatures = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "liga 0, clig 0")

/** Thin lines between the parts of the riding panel. */
@Composable private fun HDivider() = Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(1.dp).background(Mm.line))
@Composable private fun VDivider() = Box(Modifier.fillMaxHeight().padding(vertical = 10.dp).width(1.dp).background(Mm.line))

/** One small swipeable box. Swipe sideways (or tap) for the next option. */
@Composable
private fun InfoBox(kind: InfoKind, other: InfoKind, value: InfoValue?, onChange: (InfoKind) -> Unit, modifier: Modifier) {
    var drag by remember { mutableFloatStateOf(0f) }
    Row(
        modifier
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
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // faint arrows: swipe (or tap) for something else
        Text("‹", color = Mm.line, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Text(
                    value?.value ?: "–", color = Mm.ink, fontWeight = FontWeight.ExtraBold, maxLines = 1, textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 30.sp), style = noLigatures,
                    modifier = Modifier.weight(1f, fill = false).wrapContentHeight(Alignment.CenterVertically),
                )
                // the next via point's number (or a flag for the finish), like a map pin
                value?.pin?.let { ViaPin(it, Modifier.padding(start = 8.dp).size(width = 24.dp, height = 30.dp), Mm.ink) }
            }
            Text(
                (value?.label ?: kind.label).uppercase(), color = Mm.ink.copy(alpha = 0.8f), fontWeight = FontWeight.Bold, maxLines = 1, textAlign = TextAlign.Center,
                letterSpacing = 0.5.sp, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 11.sp), style = noLigatures,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
        }
        Text("›", color = Mm.line, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/** The next turn: a big arrow and how far, centred and sized to fill the box. */
@Composable
private fun TurnBox(route: NavRoute, state: NavState?, detour: NavRoute?, modifier: Modifier) {
    val off = state?.offRoute == true && !state.viaDetour
    val small = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 36.sp)
    Column(
        (if (off) modifier.background(Color(0xF2B3261E)) else modifier).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val (sign, rotate, words) = when {
            state == null -> Triple(TurnSign.Arrow(0.0), 0f, "Finding GPS")
            state.finished -> Triple(TurnSign.Arrive, 0f, "Finished")
            off -> {
                // no directions (no signal): point straight at the waypoint you still need to reach,
                // named by its number on the map (S, 1, 2 … finish)
                val name = state.target?.let { t ->
                    when (t) { 0 -> "the start"; route.stops.size - 1 -> "the finish"; else -> "point $t" }
                }
                val brg = state.bearingToTarget ?: state.bearingToLine ?: 0.0
                Triple(TurnSign.Arrow(0.0), (brg - (state.fix?.bearing ?: 0.0)).toFloat(),
                    if (state.wrongWay) "Turn around" else name?.let { "${Format.distance(state.distanceToTarget)} to $it" } ?: "Back to route")
            }
            state.viaDetour && detour != null -> {
                val t = turnSign(detour, state.next)
                val dist = if (state.distanceToNext < 50) "now" else Format.distance(state.distanceToNext)
                Triple(t, 0f, (t as? TurnSign.Roundabout)?.exit?.let { "Exit $it · $dist" } ?: dist)
            }
            !route.hasTurns -> Triple(TurnSign.Arrow(0.0), 0f, "Follow the line")
            else -> {
                val t = turnSign(route, state.next)
                val dist = if (state.distanceToNext < 50) "now" else Format.distance(state.distanceToNext)
                // roundabouts say which exit, e.g. "Exit 2 · 400 m"
                Triple(t, 0f, (t as? TurnSign.Roundabout)?.exit?.let { "Exit $it · $dist" } ?: dist)
            }
        }
        TurnIcon(
            sign, Modifier.fillMaxWidth().weight(1f).padding(vertical = 4.dp).rotate(rotate),
            color = if (state == null) Color.White.copy(alpha = 0.4f) else Color.White,
        )
        // lane arrows for the next junction, once it's within 2 km
        val lanes = state?.takeIf { !off && it.distanceToNext < 2000 }?.next?.lanes
        if (lanes != null && lanes.size > 1 && lanes.any { it.use != null }) {
            LaneRow(lanes, Modifier.fillMaxWidth().height(34.dp).padding(bottom = 2.dp))
        }
        Text(
            words, color = Color.White, fontWeight = FontWeight.ExtraBold, maxLines = 1, textAlign = TextAlign.Center, autoSize = small, style = noLigatures,
            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
        )
    }
}

private fun prefs(context: Context) = context.getSharedPreferences("riding-screen", Context.MODE_PRIVATE)

private val CONTROL_H = 60.dp

@Composable
fun NavScreen(
    route: NavRoute, state: NavState?, sim: Simulator?, voiceOn: Boolean, detour: NavRoute?,
    onVoice: (Boolean) -> Unit,
    onSkip: () -> Unit,
    onEndDay: () -> Unit,
    /** Ends the ride; true saves it to Completed rides. */
    onEnd: (Boolean) -> Unit,
) {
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

    @Composable
    fun BoxA(m: Modifier) = InfoBox(boxA, boxB, state?.let { RideInfo.value(boxA, route, it, now) },
        onChange = { boxA = it; prefs(context).edit().putString("a", it.name).apply() }, modifier = m)

    @Composable
    fun BoxB(m: Modifier) = InfoBox(boxB, boxA, state?.let { RideInfo.value(boxB, route, it, now) },
        onChange = { boxB = it; prefs(context).edit().putString("b", it.name).apply() }, modifier = m)

    val finished = state?.finished == true

    var menu by remember { mutableStateOf(false) }

    /** Menu, re-centre and voice: fixed-size buttons in the bottom-left corner (same shape in portrait and landscape). */
    @Composable
    fun Controls(m: Modifier) {
        @Composable
        fun Btn(desc: String, onClick: () -> Unit, content: @Composable () -> Unit) = Box(
            Modifier.size(CONTROL_H).background(panel, RoundedCornerShape(16.dp)).clickable(onClick = onClick)
                .semantics { contentDescription = desc },
            contentAlignment = Alignment.Center,
        ) { content() }
        Row(m, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Menu", { menu = true }) { MenuIcon(Modifier.size(28.dp), Mm.ink) }
            Btn("Re-centre", { recenter++ }) { RecenterIcon(Modifier.size(30.dp), Mm.ink) }
            Btn("Voice", { onVoice(!voiceOn) }) { Text(if (voiceOn) "🔊" else "🔇", fontSize = 24.sp) }
        }
    }

    /** Full-screen menu with big buttons that are easy to hit with gloves on. */
    @Composable
    fun Menu() {
        val s = state
        val skipTo = s?.target?.takeIf { it in 1 until route.stops.size - 1 }
        val skipName = skipTo?.let { route.stops[it].name }
        var sure by remember { mutableStateOf(false) }
        LaunchedEffect(sure) { if (sure) { delay(10_000); sure = false } }
        @Composable
        fun ColumnScope.Big(label: String, colour: Color, dark: Boolean = false, sub: String? = null, enabled: Boolean = true, onClick: () -> Unit) = Column(
            Modifier.fillMaxWidth().weight(1f)
                .background(if (enabled) colour else colour.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val ink = if (dark) Color.Black else Color.White
            Text(label, color = ink, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 26.sp))
            if (sub != null) Text(sub, color = ink.copy(alpha = 0.85f), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(
            Modifier.fillMaxSize().background(Color(0xF70B1F26)).clickable(enabled = false) {}
                .systemBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(if (landscape) 8.dp else 14.dp),
        ) {
            Big("Skip next via point", Mm.stop, dark = true, sub = skipName ?: "No via point to skip", enabled = skipTo != null) {
                onSkip(); menu = false
            }
            if (s?.dayEnded != null && !finished) Big("End day ${s.dayEnded}", Mm.go, dark = true, sub = "Saves today's riding") {
                menu = false; onEndDay()
            }
            // second tap stops recording and saves the ride to Completed rides
            Big(if (sure) "Tap again to end ride" else "End ride", Color(0xFFE5484D),
                sub = if (sure) "Saves it to Completed rides" else "Stops recording and saves the ride") {
                if (sure) { menu = false; onEnd(true) } else sure = true
            }
            Big("Back to the map", Mm.line) { menu = false }
        }
    }

    /**
     * One full-width button under the panel when it's needed: save the ride at the
     * finish, or end the day at an overnight stop. Skipping a via point is in the menu.
     */
    @Composable
    fun ActionBar(m: Modifier) {
        val s = state ?: return
        @Composable
        fun Act(title: String, sub: String, colour: Color, onClick: () -> Unit) = Column(
            m.heightIn(min = 64.dp).background(colour, RoundedCornerShape(16.dp)).clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(title, color = Color.Black, fontWeight = FontWeight.ExtraBold, maxLines = 1, textAlign = TextAlign.Center,
                autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 22.sp), style = noLigatures)
            Text(sub, color = Color.Black.copy(alpha = 0.75f), fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        when {
            finished -> Act("Save ride", "You've arrived", Mm.go) { onEnd(true) }
            s.dayEnded != null -> Act("End day ${s.dayEnded}", "Tonight's stop reached", Mm.go) { onEndDay() }
        }
    }

    /** Only shown in Simulate ride. */
    @Composable
    fun SimBar(m: Modifier) {
        if (sim == null) return
        Row(
            m.background(Color(0xEE123540), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Simulated", color = Mm.stop, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
            for (x in listOf(1.0, 4.0, 10.0, 50.0)) {
                TextButton(onClick = { simSpeed = x; sim.speedUp = x }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("${x.toInt()}×", color = if (simSpeed == x) Mm.accent else Mm.mute, fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = { simOff = !simOff; sim.sideways = if (simOff) 250.0 else 0.0 }) {
                Text(if (simOff) "Rejoin route" else "Leave route", color = Mm.ink)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Mm.bg)) {
        RideMap(
            route, state?.fix, follow = true, modifier = Modifier.fillMaxSize(), recenter = recenter,
            snap = state?.takeIf { !it.offRoute && it.distanceToLine < 30 }?.snapped,
            reached = state?.reached ?: emptySet(),
            // only while you're following it: once you leave it, fresh directions are on their way
            detour = detour?.takeIf { state?.viaDetour == true },
            detourRidden = state?.takeIf { it.viaDetour && detour != null && detour.length > 0 }?.let { it.detourProgress / detour!!.length },
            // closer in before a turn and in town, further out on the open road
            nextTurn = state?.takeIf { !it.offRoute || it.viaDetour }?.distanceToNext,
            // keep the rider clear of the panels and show more road ahead
            // the rider sits low on the screen so you see more of the road ahead
            insets = if (landscape) Insets(top = 0.45, right = 0.36, bottom = 0.08) else Insets(top = 0.62, right = 0.0, bottom = 0.12),
            ridden = state?.let { if (route.length > 0) it.progress / route.length else 0.0 },
        )
        if (landscape) {
            // The panel runs the full height on the right; the buttons sit bottom left
            Column(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.34f).systemBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)).background(panel)) {
                    TurnBox(route, state, detour, Modifier.fillMaxWidth().weight(2.2f))
                    HDivider()
                    BoxA(Modifier.fillMaxWidth().weight(1f))
                    HDivider()
                    BoxB(Modifier.fillMaxWidth().weight(1f))
                }
                ActionBar(Modifier.fillMaxWidth())
            }
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth(0.6f).systemBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SimBar(Modifier.fillMaxWidth())
                Controls(Modifier)
            }
        } else {
            // Top: the turn with the two boxes beside it
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(20.dp)).background(panel)) {
                    TurnBox(route, state, detour, Modifier.weight(1.25f).fillMaxHeight())
                    VDivider()
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        BoxA(Modifier.fillMaxWidth().weight(1f))
                        HDivider()
                        BoxB(Modifier.fillMaxWidth().weight(1f))
                    }
                }
                ActionBar(Modifier.fillMaxWidth())
            }
            // Bottom left: menu, re-centre and voice (with the test-only simulation bar above them)
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().navigationBarsPadding().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SimBar(Modifier.fillMaxWidth())
                Controls(Modifier)
            }
        }
        if (menu) Menu()
    }
}
