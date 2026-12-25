package nz.motomaps.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import nz.motomaps.app.nav.Maneuver
import nz.motomaps.app.nav.NavRoute
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin

/** What to draw for a maneuver. Angles in degrees: 0 straight on, negative left, positive right. */
sealed class TurnSign {
    data class Arrow(val angle: Double) : TurnSign()
    data class Roundabout(val angle: Double, val exit: Int?) : TurnSign()
    data class UTurn(val right: Boolean) : TurnSign()
    data object Arrive : TurnSign()
}

private fun typeAngle(type: Int): Double = when (type) {
    9 -> 40.0; 10 -> 90.0; 11 -> 135.0
    14 -> -135.0; 15 -> -90.0; 16 -> -40.0
    18 -> 30.0; 19 -> -30.0; 20 -> 35.0; 21 -> -35.0
    23 -> 25.0; 24 -> -25.0; 37 -> 25.0; 38 -> -25.0
    else -> 0.0
}

/** Picks the sign for a maneuver, using the shape of the road where it helps. */
fun turnSign(route: NavRoute, m: Maneuver?): TurnSign {
    if (m == null) return TurnSign.Arrow(0.0)
    return when (m.type) {
        4, 5, 6 -> TurnSign.Arrive
        12 -> TurnSign.UTurn(right = true)
        13 -> TurnSign.UTurn(right = false)
        26, 27 -> {
            // Show the whole roundabout, from entering to the exit you take.
            val enter = if (m.type == 26) m else route.maneuvers.lastOrNull { it.type == 26 && it.index <= m.index } ?: m
            TurnSign.Roundabout(route.turnAngle(enter), enter.exitCount)
        }
        else -> {
            val byType = typeAngle(m.type)
            val byRoad = route.turnAngle(m)
            val angle = when {
                byType == 0.0 -> byRoad.coerceIn(-20.0, 20.0)      // straight on: at most a slight lean
                sign(byRoad) == sign(byType) && abs(byRoad) > 15 -> byRoad.coerceIn(-160.0, 160.0)
                else -> byType
            }
            TurnSign.Arrow(angle)
        }
    }
}

private fun dir(deg: Double) = Offset(sin(Math.toRadians(deg)).toFloat(), -cos(Math.toRadians(deg)).toFloat())

private fun DrawScope.head(tip: Offset, deg: Double, size: Float, color: Color) {
    val d = dir(deg)
    val n = Offset(-d.y, d.x)
    val base = tip - d * size
    val p = Path().apply {
        moveTo(tip.x + d.x * size * 0.15f, tip.y + d.y * size * 0.15f)
        lineTo(base.x + n.x * size * 0.75f, base.y + n.y * size * 0.75f)
        lineTo(base.x - n.x * size * 0.75f, base.y - n.y * size * 0.75f)
        close()
    }
    drawPath(p, color)
}

/** A bold sat-nav style arrow that reads at a glance. */
@Composable
fun TurnIcon(sign: TurnSign, modifier: Modifier, color: Color = Color.White) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        val s = minOf(size.width, size.height)
        val ox = (size.width - s) / 2
        val oy = (size.height - s) / 2
        fun at(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)
        val w = s * 0.12f
        val hs = s * 0.2f
        val stroke = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (sign) {
            is TurnSign.Arrow -> {
                val bottom = at(0.5f, 0.92f)
                val joint = if (abs(sign.angle) < 22) at(0.5f, 0.6f) else at(0.5f, 0.55f)
                val armLen = if (abs(sign.angle) < 22) s * 0.32f else s * 0.34f
                val tip = joint + dir(sign.angle) * armLen
                val path = Path().apply { moveTo(bottom.x, bottom.y); lineTo(joint.x, joint.y); lineTo(tip.x, tip.y) }
                drawPath(path, color, style = stroke)
                head(tip + dir(sign.angle) * (hs * 0.55f), sign.angle, hs, color)
            }
            is TurnSign.UTurn -> {
                val side = if (sign.right) 1f else -1f
                val x1 = 0.5f - side * 0.17f
                val x2 = 0.5f + side * 0.17f
                val path = Path().apply {
                    moveTo(at(x1, 0.92f).x, at(x1, 0.92f).y)
                    lineTo(at(x1, 0.4f).x, at(x1, 0.4f).y)
                    cubicTo(at(x1, 0.12f).x, at(x1, 0.12f).y, at(x2, 0.12f).x, at(x2, 0.12f).y, at(x2, 0.4f).x, at(x2, 0.4f).y)
                    lineTo(at(x2, 0.58f).x, at(x2, 0.58f).y)
                }
                drawPath(path, color, style = stroke)
                head(at(x2, 0.58f) + Offset(0f, hs * 0.55f), 180.0, hs, color)
            }
            is TurnSign.Roundabout -> {
                val c = at(0.5f, 0.55f)
                val r = s * 0.17f
                // NZ roundabouts go clockwise: from the bottom, round to the exit.
                var travel = ((sign.angle - 180 + 720) % 360)
                if (travel < 20) travel += 360.0
                drawCircle(color.copy(alpha = 0.35f), r, c, style = Stroke(width = w * 0.55f))
                val entry = at(0.5f, 0.95f)
                drawLine(color, entry, Offset(c.x, c.y + r), strokeWidth = w, cap = StrokeCap.Round)
                // arc: Compose measures from 3 o'clock, clockwise; the bottom is 90
                drawArc(
                    color, startAngle = 90f, sweepAngle = travel.toFloat(), useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r), size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
                    style = Stroke(width = w, cap = StrokeCap.Round),
                )
                val exitDeg = sign.angle
                val exitPt = c + dir(exitDeg) * r
                val tip = c + dir(exitDeg) * (r + s * 0.16f)
                drawLine(color, exitPt, tip, strokeWidth = w, cap = StrokeCap.Round)
                head(tip + dir(exitDeg) * (hs * 0.5f), exitDeg, hs * 0.9f, color)
                sign.exit?.let { n ->
                    val t = measurer.measure("$n", TextStyle(color = color, fontSize = (s * 0.15f / density).sp, fontWeight = FontWeight.Bold))
                    drawText(t, topLeft = Offset(c.x - t.size.width / 2f, c.y - t.size.height / 2f))
                }
            }
            TurnSign.Arrive -> chequeredFlag(at(0.18f, 0.08f), s * 0.7f, color)
        }
    }
}

private fun laneAngle(d: String): Double = when (d) {
    "left" -> -90.0; "slight left" -> -45.0; "sharp left" -> -135.0
    "right" -> 90.0; "slight right" -> 45.0; "sharp right" -> 135.0
    "uturn" -> -180.0
    else -> 0.0   // straight, none
}

/**
 * The lanes at the next junction, left to right, like a sat nav: lanes you can
 * use in white, the others faded.
 */
@Composable
fun LaneRow(lanes: List<nz.motomaps.app.nav.Lane>, modifier: Modifier) {
    Canvas(modifier) {
        val n = lanes.size
        val cell = minOf(size.width / n, size.height * 0.9f)
        val left = (size.width - cell * n) / 2
        val faded = Color.White.copy(alpha = 0.3f)
        lanes.forEachIndexed { i, lane ->
            val cx = left + cell * (i + 0.5f)
            val bottom = size.height * 0.92f
            val stem = cell * 0.42f
            val w = cell * 0.11f
            // the lane's arrows: faded ones first, the one to take on top
            val order = lane.dirs.sortedBy { if (it == lane.use) 1 else 0 }
            for (d in order) {
                val c = if (lane.use != null && d == lane.use) Color.White else faded
                val a = laneAngle(d)
                val joint = Offset(cx, bottom - stem)
                drawLine(c, Offset(cx, bottom), joint, w, StrokeCap.Butt)
                val tip = if (a == 0.0) Offset(cx, bottom - stem * 1.75f) else joint + dir(a) * (cell * 0.26f)
                drawLine(c, joint, tip, w, StrokeCap.Round)
                head(tip, a, cell * 0.16f, c)
            }
            // a thin divider between lanes
            if (i > 0) drawLine(faded, Offset(left + cell * i, bottom), Offset(left + cell * i, bottom - stem * 1.6f), cell * 0.025f)
        }
    }
}

/** Re-centre: a dot inside a crosshair, like "my location" in other map apps. */
@Composable
fun RecenterIcon(modifier: Modifier, color: Color = Color.White) {
    Canvas(modifier) {
        val s = minOf(size.width, size.height)
        val c = Offset(size.width / 2, size.height / 2)
        val stroke = s * 0.09f
        drawCircle(color, radius = s * 0.3f, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke))
        drawCircle(color, radius = s * 0.13f, center = c)
        val cap = androidx.compose.ui.graphics.StrokeCap.Round
        for ((dx, dy) in listOf(0f to -1f, 0f to 1f, -1f to 0f, 1f to 0f)) {
            drawLine(color, Offset(c.x + dx * s * 0.3f, c.y + dy * s * 0.3f), Offset(c.x + dx * s * 0.48f, c.y + dy * s * 0.48f), strokeWidth = stroke, cap = cap)
        }
    }
}

/** Menu: three bold lines (a "hamburger"). */
@Composable
fun MenuIcon(modifier: Modifier, color: Color = Color.White) {
    Canvas(modifier) {
        val s = minOf(size.width, size.height)
        val w = s * 0.8f; val x0 = (size.width - w) / 2
        val stroke = s * 0.13f
        for (k in -1..1) {
            val y = size.height / 2 + k * s * 0.3f
            drawLine(color, Offset(x0, y), Offset(x0 + w, y), strokeWidth = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

/** A chequered flag in a box [s] wide with its top-left at [o]: a pole and a 4 x 3 chequered cloth. */
private fun DrawScope.chequeredFlag(o: Offset, s: Float, color: Color) {
    val pole = s * 0.09f
    drawLine(color, Offset(o.x + pole / 2, o.y), Offset(o.x + pole / 2, o.y + s * 1.2f), strokeWidth = pole, cap = StrokeCap.Round)
    val left = o.x + pole * 1.4f
    val cw = (s - pole * 1.4f) / 4
    val ch = s * 0.6f / 3
    drawRect(color, Offset(left, o.y), androidx.compose.ui.geometry.Size(cw * 4, ch * 3), style = Stroke(width = pole * 0.45f))
    for (r in 0 until 3) for (c in 0 until 4) if ((r + c) % 2 == 0)
        drawRect(color, Offset(left + c * cw, o.y + r * ch), androidx.compose.ui.geometry.Size(cw, ch))
}

/**
 * The pin beside "next via point": an outlined map pin with the via point's number in
 * it, or a small chequered flag when the next one is the finish.
 */
@Composable
fun ViaPin(label: String, modifier: Modifier, color: Color = Color.White) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        val h = size.height
        val w = minOf(size.width, h * 0.8f)
        val ox = (size.width - w) / 2
        if (label == "flag") {
            chequeredFlag(Offset(ox + w * 0.1f, h * 0.12f), w * 0.8f, color)
            return@Canvas
        }
        val r = w / 2 * 0.92f
        val cx = ox + w / 2
        val cy = r + h * 0.04f
        val pin = Path().apply {
            moveTo(cx, h * 0.96f)
            // the two sides of the point meet the round head
            lineTo(cx - r * 0.72f, cy + r * 0.7f)
            arcTo(androidx.compose.ui.geometry.Rect(cx - r, cy - r, cx + r, cy + r), 135f, 270f, false)
            close()
        }
        drawPath(pin, color, style = Stroke(width = w * 0.09f, join = StrokeJoin.Round))
        val t = measurer.measure(label, TextStyle(color = color, fontSize = (r * 1.05f / density).sp, fontWeight = FontWeight.Bold))
        drawText(t, topLeft = Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
    }
}
