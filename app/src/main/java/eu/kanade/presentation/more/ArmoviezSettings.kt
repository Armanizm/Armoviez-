package eu.kanade.presentation.more

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.ui.player.AutoSubs
import eu.kanade.tachiyomi.ui.player.loader.QualityPref
import tachiyomi.presentation.core.util.collectAsState

private val fa get() = java.util.Locale.getDefault().language == "fa"
private fun t(en: String, f: String) = if (fa) f else en

@Composable
fun ArmoviezPlaybackSettings() {
    var dialog by remember { mutableStateOf<String?>(null) }
    val q by QualityPref.pref.collectAsState()
    val subsOn by AutoSubs.enabled.collectAsState()
    val key by AutoSubs.apiKey.collectAsState()
    val langs by AutoSubs.langs.collectAsState()
    val labels = if (fa) QualityPref.labelsFa else QualityPref.labels
    Column {
        TextPreferenceWidget(
            title = t("Video quality", "کیفیت ویدیو"),
            subtitle = labels.getOrElse(q) { labels[0] },
            onPreferenceClick = { dialog = "q" },
        )
        SwitchPreferenceWidget(
            title = t("Automatic subtitles", "زیرنویس خودکار"),
            subtitle = if (key.isBlank()) t("Needs a free SubDL API key", "به کلید رایگان SubDL نیاز داره") else t("Languages: ", "زبان‌ها: ") + langs,
            checked = subsOn,
            onCheckedChanged = { AutoSubs.enabled.set(it) },
        )
        TextPreferenceWidget(
            title = t("SubDL API key", "کلید SubDL"),
            subtitle = if (key.isBlank()) t("Not set (subdl.com → Panel → API)", "تنظیم نشده (subdl.com ← پنل ← API)") else "••••" + key.takeLast(4),
            onPreferenceClick = { dialog = "key" },
        )
        TextPreferenceWidget(
            title = t("Subtitle languages", "زبان زیرنویس"),
            subtitle = langs,
            onPreferenceClick = { dialog = "langs" },
        )
    }
    when (dialog) {
        "q" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(t("Video quality", "کیفیت ویدیو")) },
            text = {
                Column {
                    labels.forEachIndexed { i, l ->
                        Row(
                            Modifier.fillMaxWidth().clickable { QualityPref.pref.set(i); dialog = null },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = q == i, onClick = { QualityPref.pref.set(i); dialog = null })
                            Text(l, Modifier.padding(start = 4.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton({ dialog = null }) { Text(t("Close", "بستن")) } },
        )
        "key", "langs" -> {
            val pref = if (dialog == "key") AutoSubs.apiKey else AutoSubs.langs
            var v by remember(dialog) { mutableStateOf(pref.get()) }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(if (dialog == "key") t("SubDL API key", "کلید SubDL") else t("Subtitle languages (e.g. FA,EN)", "زبان زیرنویس (مثلا FA,EN)")) },
                text = { OutlinedTextField(v, { v = it }, singleLine = true) },
                confirmButton = { TextButton({ pref.set(v.trim()); dialog = null }) { Text(t("Save", "ذخیره")) } },
                dismissButton = { TextButton({ dialog = null }) { Text(t("Cancel", "انصراف")) } },
            )
        }
    }
}
