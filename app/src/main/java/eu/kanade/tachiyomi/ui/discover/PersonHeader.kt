package eu.kanade.tachiyomi.ui.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URLEncoder

private val cache = HashMap<String, Pair<String?, String?>>()

@Composable
fun PersonHeader(name: String, count: Int) {
    var info by remember(name) { mutableStateOf(cache[name]) }
    LaunchedEffect(name) {
        if (info != null) return@LaunchedEffect
        info = withContext(Dispatchers.IO) {
            runCatching {
                val lang = if (java.util.Locale.getDefault().language == "fa") "fa" else "en"
                fun get(l: String): Pair<String?, String?>? {
                    val u = "https://$l.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(name.replace(' ', '_'), "UTF-8")
                    val body = Injekt.get<NetworkHelper>().client.newCall(Request.Builder().url(u).header("User-Agent", "Armoviez").build())
                        .execute().use { if (it.isSuccessful) it.body.string() else return null }
                    val j = JSONObject(body)
                    if (j.optString("type") == "disambiguation") return null
                    return j.optJSONObject("thumbnail")?.optString("source") to j.optString("extract").takeIf { it.isNotBlank() }
                }
                get("en")?.let { en -> if (lang == "fa") (en.first to (get("fa")?.second ?: en.second)) else en }
            }.getOrNull() ?: (null to null)
        }.also { cache[name] = it }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = info?.first,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(84.dp).clip(CircleShape),
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(name, style = MaterialTheme.typography.titleLarge)
            Text(
                if (java.util.Locale.getDefault().language == "fa") "$count عنوان در کاتالوگ" else "$count titles in the catalog",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            info?.second?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
