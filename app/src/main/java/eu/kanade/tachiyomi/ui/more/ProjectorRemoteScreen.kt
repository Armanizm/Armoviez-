package eu.kanade.tachiyomi.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.armsync.ArmCast
import eu.kanade.tachiyomi.data.armsync.ArmCastStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.Scaffold

/** Armoviez v1.6: the phone as a remote for what is playing on the projector. */
class ProjectorRemoteScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var st by remember { mutableStateOf<ArmCastStatus?>(null) }
        var fails by remember { mutableIntStateOf(0) }
        var everPlayed by remember { mutableStateOf(false) }
        var dragging by remember { mutableStateOf<Float?>(null) }
        val device = ArmCast.session.value

        fun upd(s: ArmCastStatus?) {
            if (s == null) { fails++ } else { fails = 0; st = s; if (s.playing) everPlayed = true }
        }
        fun send(cmd: String, v: Long = 0L) {
            scope.launch { upd(ArmCast.control(cmd, v)) }
        }

        LaunchedEffect(Unit) {
            while (true) {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) upd(ArmCast.control("status"))
                delay(1_000)
            }
        }

        Scaffold(topBar = { AppBar(title = "Projector remote", subtitle = device?.name, navigateUp = navigator::pop) }) { pad ->
            Column(
                Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val s = st
                when {
                    device == null -> Text("Not connected to a projector.")
                    fails >= 3 -> Text(
                        "Open Armoviez on the projector",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    s == null -> Text("Connecting…")
                    !s.playing -> Text(
                        if (everPlayed) "Playback stopped on the projector." else "Starting on the projector…",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                if (s != null && s.playing && fails < 3) {
                    Text(s.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    if (s.episode.isNotBlank()) {
                        Text(s.episode, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (s.loading) Text("Loading…", style = MaterialTheme.typography.bodySmall)
                    val dur = s.duration.coerceAtLeast(1f)
                    Slider(
                        value = (dragging ?: s.pos).coerceIn(0f, dur),
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let { v -> send("seekto", v.toLong()) }
                            dragging = null
                        },
                        valueRange = 0f..dur,
                        enabled = s.duration > 0f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmt(dragging ?: s.pos), style = MaterialTheme.typography.labelMedium)
                        Text(fmt(s.duration), style = MaterialTheme.typography.labelMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Btn(Icons.Filled.Replay10, "Back 10 seconds") { send("seek", -10) }
                        FilledIconButton(onClick = { send("toggle") }, modifier = Modifier.size(72.dp)) {
                            Icon(if (s.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (s.paused) "Play" else "Pause", Modifier.size(40.dp))
                        }
                        Btn(Icons.Filled.Forward10, "Forward 10 seconds") { send("seek", 10) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn(Icons.AutoMirrored.Filled.VolumeDown, "Volume down") { send("vol-") }
                        Text(if (s.maxVolume > 0) "Vol ${s.volume}/${s.maxVolume}" else "Vol", style = MaterialTheme.typography.labelMedium)
                        Btn(Icons.AutoMirrored.Filled.VolumeUp, "Volume up") { send("vol+") }
                        Spacer(Modifier.size(8.dp))
                        Btn(if (s.subs) Icons.Filled.Subtitles else Icons.Filled.SubtitlesOff, if (s.subs) "Subtitles off" else "Subtitles on") { send("sub") }
                        Btn(Icons.Filled.SkipNext, "Next episode", enabled = s.hasNext) { send("next") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { send("stop") }) {
                        Icon(Icons.Filled.Stop, null)
                        Text("  Stop")
                    }
                } else if (device != null) {
                    Button(onClick = { ArmCast.endSession(); navigator.pop() }) { Text("Close remote") }
                }
            }
        }
    }

    @Composable
    private fun Btn(icon: ImageVector, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(56.dp)) {
            Icon(icon, desc, Modifier.size(32.dp))
        }
    }

    private fun fmt(sec: Float): String {
        val t = sec.toLong().coerceAtLeast(0)
        val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
