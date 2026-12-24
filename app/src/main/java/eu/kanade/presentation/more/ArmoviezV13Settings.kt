package eu.kanade.presentation.more

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.util.KidsPref
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private suspend fun unlock(context: Context, title: String): Boolean {
    if (!context.isAuthenticationSupported()) return true
    val act = context as? FragmentActivity ?: return false
    return act.authenticate(title = title)
}

@Composable
fun ArmoviezKidsSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val on by KidsPref.on.collectAsState()
    val age by KidsPref.maxAge.collectAsState()
    Column {
        SwitchPreferenceWidget(
            title = "Kids mode",
            subtitle = if (on) "Discover and For you show only titles rated ${KidsPref.label(age)}" else "Show only age-rated titles suitable for kids",
            checked = on,
            onCheckedChanged = { v ->
                if (v) {
                    KidsPref.on.set(true)
                } else {
                    scope.launch { if (unlock(context, "Turn off Kids mode")) KidsPref.on.set(false) }
                }
            },
        )
        TextPreferenceWidget(
            title = "Kids max age",
            subtitle = KidsPref.label(age),
            onPreferenceClick = {
                val next = when (age) { 0 -> 7; 7 -> 12; else -> 0 }
                if (on && next > age) {
                    scope.launch { if (unlock(context, "Change Kids mode age")) KidsPref.maxAge.set(next) }
                } else {
                    KidsPref.maxAge.set(next)
                }
            },
        )
    }
}

@Composable
fun ArmoviezBackupSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val options = BackupOptions()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            BackupCreateJob.startNow(context, uri, options)
            context.toast("Exporting backup…")
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            BackupRestoreJob.start(context, uri, RestoreOptions())
            context.toast("Importing backup…")
        }
    }
    val name = "Armoviez_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date()) + ".tachibk"
    // TVs without a file picker: fall back to the app's storage folder (autobackup)
    fun backupDir() = runCatching { Injekt.get<StorageManager>().getAutomaticBackupsDirectory() }.getOrNull()
    Column {
        TextPreferenceWidget(
            title = "Export Armoviez backup",
            subtitle = "Library, history, watchlist, watched, settings, kids mode and extension repos in one file",
            onPreferenceClick = {
                try {
                    exporter.launch(name)
                } catch (_: ActivityNotFoundException) {
                    val f = backupDir()?.createFile(name)
                    if (f != null) {
                        BackupCreateJob.startNow(context, f.uri, options)
                        context.toast("Saving to storage folder / autobackup / $name", android.widget.Toast.LENGTH_LONG)
                    } else {
                        context.toast("No file picker or storage folder available")
                    }
                }
            },
        )
        TextPreferenceWidget(
            title = "Import Armoviez backup",
            subtitle = "Restore a backup made on another device",
            onPreferenceClick = {
                scope.launch {
                    if (KidsPref.active && !unlock(context, "Import backup")) return@launch
                    try {
                        importer.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        val f = backupDir()?.listFiles()?.filter { it.name.orEmpty().endsWith(".tachibk") }?.maxByOrNull { it.lastModified() }
                        if (f != null) {
                            BackupRestoreJob.start(context, f.uri, RestoreOptions())
                            context.toast("Importing ${f.name}…", android.widget.Toast.LENGTH_LONG)
                        } else {
                            context.toast("No file picker; put the backup in storage folder / autobackup")
                        }
                    }
                }
            },
        )
    }
}
