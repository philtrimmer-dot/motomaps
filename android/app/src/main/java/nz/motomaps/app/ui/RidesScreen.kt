package nz.motomaps.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.motomaps.app.Format
import nz.motomaps.app.data.CompletedRide
import nz.motomaps.app.data.Ride
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.Polyline
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import java.text.DateFormat
import java.util.Date

@Composable
fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .background(Mm.panel, RoundedCornerShape(14.dp)).padding(14.dp),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RidesScreen(
    rides: List<Ride>,
    readyIds: Set<String>,
    /** The line to draw for each ride: the saved offline route if there is one. */
    lines: Map<String, List<LatLng>>,
    daysDone: Map<String, Int>,
    completed: List<CompletedRide>,
    account: String?,
    busy: String?,
    message: String?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefresh: () -> Unit,
    onOpenGpx: () -> Unit,
    onOpen: (Ride) -> Unit,
    onSample: () -> Unit,
    /** Swipe down: get the latest rides (when signed in) and check for an app update. */
    refreshing: Boolean = false,
    onPull: () -> Unit = {},
    /** Offline detours: the NZ road data on the phone. */
    routing: RoutingStatus = RoutingStatus(),
    onRoutingDownload: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onPull, modifier = Modifier.fillMaxSize().background(Mm.bg).statusBarsPadding()) {
    LazyColumn(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 14.dp)) {
        item {
            Text("MotoMaps", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Mm.ink, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
            message?.let { Text(it, color = Mm.stop, modifier = Modifier.padding(vertical = 4.dp)) }
            busy?.let {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(it, color = Mm.mute)
                }
            }
        }
        item {
            Card {
                Text("Your rides", fontWeight = FontWeight.Bold, color = Mm.ink)
                if (account == null) {
                    Text("Sign in with the Google account you use on the MotoMaps website to get your planned rides.", color = Mm.mute, fontSize = 14.sp)
                    Row(Modifier.padding(top = 8.dp)) {
                        Button(onClick = onSignIn, enabled = busy == null) { Text("Sign in with Google") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onOpenGpx) { Text("Open GPX file") }
                    }
                } else {
                    Text("Signed in as $account", color = Mm.mute, fontSize = 14.sp)
                    Row(Modifier.padding(top = 8.dp)) {
                        Button(onClick = onRefresh, enabled = busy == null) { Text("Get latest rides") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onOpenGpx) { Text("Open GPX file") }
                    }
                    TextButton(onClick = onSignOut) { Text("Sign out", color = Mm.mute) }
                }
            }
        }
        item {
            Card {
                Text("Offline detours", fontWeight = FontWeight.Bold, color = Mm.ink)
                val p = routing.progress
                when {
                    p != null -> {
                        Text("Downloading New Zealand's road data… ${(p * 100).toInt()}%", color = Mm.mute, fontSize = 14.sp)
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text("Keep MotoMaps open until it finishes.", color = Mm.mute, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    routing.installedBuilt != null -> {
                        Text("Ready. The app can plan detours and directions anywhere in New Zealand with no signal. Road data from ${routing.installedBuilt}.", color = Mm.mute, fontSize = 14.sp)
                        if (routing.updateAvailable) Button(onClick = onRoutingDownload, modifier = Modifier.padding(top = 8.dp)) {
                            Text("Update road data" + (routing.sizeMb?.let { " ($it MB)" } ?: ""))
                        }
                    }
                    else -> {
                        Text("Download New Zealand's road data once so the app can plan detours and directions with no signal. Best on wifi.", color = Mm.mute, fontSize = 14.sp)
                        Button(onClick = onRoutingDownload, modifier = Modifier.padding(top = 8.dp)) {
                            Text("Download road data" + (routing.sizeMb?.let { " ($it MB)" } ?: ""))
                        }
                    }
                }
                routing.error?.let { Text(it, color = Mm.stop, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        item {
            TabRow(selectedTabIndex = tab, containerColor = Mm.bg, contentColor = Mm.ink, modifier = Modifier.padding(vertical = 6.dp)) {
                Tab(tab == 0, onClick = { tab = 0 }, text = { Text("Planned (${rides.size})") })
                Tab(tab == 1, onClick = { tab = 1 }, text = { Text("Completed (${completed.size})") })
            }
        }
        if (tab == 0) {
            if (rides.isEmpty()) item {
                Text("No rides yet. Plan one on the website and save it, then tap Get latest rides.", color = Mm.mute, modifier = Modifier.padding(top = 16.dp))
            }
            if (rides.none { it.id == "sample-wairarapa" }) item {
                TextButton(onClick = onSample) { Text("Add a sample ride to try the app") }
            }
            items(rides, key = { it.id }) { r ->
                RideCard(
                    key = r.id, line = lines[r.id] ?: r.referenceLine(), colour = "ff4d3d", title = r.name,
                    bits = buildList {
                        if (r.dist > 0) add(Format.distance(r.dist))
                        if (r.days > 1) add("${r.days} days")
                        if (r.from == "gpx") add("GPX")
                    },
                    status = when {
                        (daysDone[r.id] ?: 0) > 0 -> "Day ${(daysDone[r.id] ?: 0)} of ${r.days} done" to Mm.night
                        r.id in readyIds -> "Ready to ride offline" to Mm.go
                        else -> null
                    },
                    onClick = { onOpen(r) },
                )
            }
        } else {
            if (completed.isEmpty()) item {
                Text("No completed rides yet. When you reach the end of a ride, tap End ride to save it here.", color = Mm.mute, modifier = Modifier.padding(top = 16.dp))
            }
            items(completed, key = { it.id }) { c ->
                val line = remember(c.line) { Polyline.decode(c.line, 5) }
                RideCard(
                    key = "done-" + c.id, line = line, colour = "2f7bff", title = c.name,
                    bits = buildList {
                        add(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(c.date)))
                        add(Format.distance(c.dist))
                        c.stats.moving?.let { add(Format.duration(it) + " riding") }
                    },
                    status = if (account != null && !c.synced) "Not saved to your account yet" to Mm.mute else null,
                    onClick = null,
                )
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    }
}

@Composable
private fun RideCard(
    key: String,
    line: List<LatLng>,
    colour: String,
    title: String,
    bits: List<String>,
    status: Pair<String, androidx.compose.ui.graphics.Color>?,
    onClick: (() -> Unit)?,
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp))
            .background(Mm.panel).let { if (onClick != null) it.clickable { onClick() } else it }
    ) {
        MapPreview(key, line, colour, Modifier.fillMaxWidth().aspectRatio(640f / 240f))
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Mm.ink, fontSize = 17.sp)
            if (bits.isNotEmpty()) Text(bits.joinToString(" · "), color = Mm.mute, fontSize = 14.sp)
            status?.let { (t, c) -> Text(t, color = c, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

/** What the rides list shows about the offline road data. */
data class RoutingStatus(
    val installedBuilt: String? = null,
    val progress: Float? = null,
    val sizeMb: Int? = null,
    val updateAvailable: Boolean = false,
    val error: String? = null,
)
