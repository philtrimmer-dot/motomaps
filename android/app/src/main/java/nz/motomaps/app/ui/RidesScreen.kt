package nz.motomaps.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import nz.motomaps.app.data.MapFile
import nz.motomaps.app.data.Ride

@Composable
fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .background(Mm.panel, RoundedCornerShape(14.dp)).padding(14.dp),
        content = content,
    )
}

@Composable
fun RidesScreen(
    rides: List<Ride>,
    readyIds: Set<String>,
    account: String?,
    busy: String?,
    message: String?,
    map: MapFile.Status?,
    mapReady: Boolean,
    mapMobileData: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefresh: () -> Unit,
    onOpenGpx: () -> Unit,
    onOpen: (Ride) -> Unit,
    onMapDownload: () -> Unit,
    onMapCancel: () -> Unit,
    onMapDelete: () -> Unit,
    onMapMobileData: (Boolean) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().background(Mm.bg).statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp)) {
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
                Text("Offline map of New Zealand", fontWeight = FontWeight.Bold, color = Mm.ink)
                when {
                    map != null && map.running -> {
                        val pct = if (map.total > 0) map.done.toFloat() / map.total else 0f
                        Text(
                            if (map.paused) "Waiting for ${if (mapMobileData) "a connection" else "wifi"}… ${Format.bytes(map.done)}"
                            else "Downloading… ${Format.bytes(map.done)}${if (map.total > 0) " of ${Format.bytes(map.total)}" else ""}",
                            color = Mm.mute, fontSize = 14.sp,
                        )
                        LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        TextButton(onClick = onMapCancel) { Text("Cancel") }
                    }
                    mapReady -> {
                        Text("Saved on this phone. The map works anywhere in New Zealand with no signal.", color = Mm.mute, fontSize = 14.sp)
                        Row {
                            TextButton(onClick = onMapDownload) { Text("Update map") }
                            TextButton(onClick = onMapDelete) { Text("Remove", color = Mm.mute) }
                        }
                    }
                    else -> {
                        if (map?.failed == true) Text("The download stopped. Try again.", color = Mm.stop, fontSize = 14.sp)
                        Text("Download it once, on wifi, so the map works with no signal. Until then the map needs a connection.", color = Mm.mute, fontSize = 14.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = mapMobileData, onCheckedChange = onMapMobileData)
                            Text("Also use mobile data", color = Mm.mute, fontSize = 14.sp)
                        }
                        Button(onClick = onMapDownload) { Text("Download NZ map") }
                    }
                }
            }
        }
        if (rides.isEmpty()) item {
            Text("No rides yet. Plan one on the website and save it, then tap Get latest rides.", color = Mm.mute, modifier = Modifier.padding(vertical = 16.dp))
        }
        items(rides, key = { it.id }) { r ->
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    .background(Mm.panel, RoundedCornerShape(12.dp)).clickable { onOpen(r) }.padding(14.dp)
            ) {
                Text(r.name, fontWeight = FontWeight.SemiBold, color = Mm.ink, fontSize = 17.sp)
                val bits = buildList {
                    if (r.dist > 0) add(Format.distance(r.dist))
                    if (r.days > 1) add("${r.days} days")
                    add("${r.wps.size} points")
                    if (r.from == "gpx") add("GPX")
                }
                Text(bits.joinToString(" · "), color = Mm.mute, fontSize = 14.sp)
                if (r.id in readyIds) Text("Ready to ride offline", color = Mm.go, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
