package eu.kanade.tachiyomi.ui.more

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.armsync.ArmDevice
import eu.kanade.tachiyomi.data.armsync.ArmSync
import eu.kanade.tachiyomi.util.tvFocus
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState

/** Armoviez: pair devices on the same Wi-Fi and sync lists, library and playback progress. */
class SyncDevicesScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val devices by ArmSync.devices.collectAsState()
        val peers by ArmSync.peers.collectAsState()
        val incoming by ArmSync.incoming.collectAsState()
        val status by ArmSync.status.collectAsState()
        val busy by ArmSync.busy.collectAsState()
        val last by ArmSync.lastSync.collectPrefAsState()
        var codeFor by remember { mutableStateOf<ArmDevice?>(null) }
        var pairing by remember { mutableStateOf(false) }

        DisposableEffect(Unit) {
            ArmSync.screenOpen = true
            ArmSync.onForeground(context)
            ArmSync.refreshDiscovery()
            onDispose { ArmSync.screenOpen = false }
        }

        fun toast(s: String) = Toast.makeText(context, s, Toast.LENGTH_LONG).show()
        fun ago(t: Long) = if (t <= 0L) "never" else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

        Scaffold(topBar = { AppBar(title = "Sync devices", navigateUp = navigator::pop) }) { pad ->
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Card(Modifier.fillMaxWidth().tvFocus().focusable()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("This device: ${ArmSync.myName}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Syncs watchlist, watched marks, library, episode progress and history with your other devices on the same Wi-Fi. " +
                                    "Keep Armoviez open on both. Kids mode and app lock stay separate.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.padding(4.dp))
                            Text("Last sync: ${ago(last)}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { scope.launch { ArmSync.syncAll() } },
                            enabled = !busy && peers.isNotEmpty(),
                            modifier = Modifier.tvFocus(),
                        ) { Text("Sync now") }
                        Spacer(Modifier.width(12.dp))
                        OutlinedButton(onClick = { ArmSync.refreshDiscovery() }, modifier = Modifier.tvFocus()) { Text("Search again") }
                        if (busy) {
                            Spacer(Modifier.width(12.dp))
                            CircularProgressIndicator(Modifier.padding(4.dp))
                        }
                    }
                }
                if (status.isNotBlank()) {
                    item { Text(status, style = MaterialTheme.typography.bodyMedium) }
                }
                item { Text("Paired devices", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
                if (peers.isEmpty()) {
                    item {
                        Text(
                            "None yet. Open More → Sync devices on the other device too, then press Pair below.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.focusable(),
                        )
                    }
                }
                items(peers, key = { "p" + it.id }) { p ->
                    val dev = devices[p.id]
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    (if (dev != null) "Online" else "Not found on this Wi-Fi") + " · last synced ${ago(p.last)}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (dev != null) {
                                TextButton(
                                    onClick = { scope.launch { runCatching { ArmSync.syncWith(dev) } } },
                                    enabled = !busy,
                                    modifier = Modifier.tvFocus(),
                                ) { Text("Sync") }
                            }
                            TextButton(onClick = { ArmSync.unpair(p.id) }, modifier = Modifier.tvFocus()) { Text("Unpair") }
                        }
                    }
                }
                item { Text("Devices on this Wi-Fi", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
                val others = devices.values.filter { d -> peers.none { it.id == d.id } }
                if (others.isEmpty()) {
                    item {
                        Text(
                            "Searching… Make sure Armoviez is open on the other device and both are on the same Wi-Fi.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.focusable(),
                        )
                    }
                }
                items(others, key = { "d" + it.id }) { d ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(d.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Button(
                                onClick = {
                                    pairing = true
                                    scope.launch {
                                        when (ArmSync.pairStart(d)) {
                                            ArmSync.S_OK -> codeFor = d
                                            ArmSync.S_NEED_SCREEN -> toast("Open More → Sync devices on ${d.name}, then press Pair again")
                                            else -> toast("Couldn't reach ${d.name}")
                                        }
                                        pairing = false
                                    }
                                },
                                enabled = !pairing,
                                modifier = Modifier.tvFocus(),
                            ) { Text("Pair") }
                        }
                    }
                }
            }
        }

        // this device shows the code
        incoming?.let { req ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Pair with ${req.fromName}") },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("Enter this code on ${req.fromName}:")
                        Text(req.code, fontSize = 56.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(12.dp))
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { ArmSync.cancelIncoming() }, modifier = Modifier.tvFocus()) { Text("Cancel") }
                },
            )
        }

        // the other device shows the code; type it here
        codeFor?.let { d ->
            var code by remember(d.id) { mutableStateOf("") }
            var wrong by remember(d.id) { mutableStateOf(false) }
            var sending by remember(d.id) { mutableStateOf(false) }
            val submit: () -> Unit = {
                if (code.length == 4 && !sending) {
                    sending = true
                    scope.launch {
                        when (ArmSync.pairFinish(d, code)) {
                            ArmSync.S_OK -> {
                                codeFor = null
                                toast("Paired with ${d.name}. Syncing…")
                                runCatching { ArmSync.syncWith(d) }
                            }
                            ArmSync.S_BAD_CODE -> { wrong = true; code = "" }
                            else -> { codeFor = null; toast("Pairing failed. Try again.") }
                        }
                        sending = false
                    }
                }
            }
            AlertDialog(
                onDismissRequest = { codeFor = null },
                title = { Text("Enter code") },
                text = {
                    Column {
                        Text("Type the 4-digit code shown on ${d.name}.")
                        OutlinedTextField(
                            value = code,
                            onValueChange = { v -> code = v.filter { it.isDigit() }.take(4); wrong = false },
                            singleLine = true,
                            isError = wrong,
                            supportingText = { if (wrong) Text("Wrong code") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.padding(top = 8.dp).tvFocus(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = submit, enabled = code.length == 4 && !sending, modifier = Modifier.tvFocus()) { Text("Pair") }
                },
                dismissButton = {
                    TextButton(onClick = { codeFor = null }, modifier = Modifier.tvFocus()) { Text("Cancel") }
                },
            )
        }
    }
}
