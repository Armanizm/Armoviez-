package eu.kanade.tachiyomi.ui.discover

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.AdultPref
import eu.kanade.tachiyomi.util.KidsPref
import eu.kanade.tachiyomi.util.UserLists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Armoviez: "What to watch tonight?" — one random pick weighted by the For-you taste score.
 * Excludes watched titles and history, respects Kids mode and the adult switch, prefers IMDb >= 6.5.
 */
object Tonight {
    private var ranked: List<DTitle>? = null
    private var rankedKey = ""

    /** type: 0 any, 1 movie, 2 series. shown = ids already offered this session (avoid repeats). */
    suspend fun pick(ctx: Context, type: Int, shown: Set<String>): DTitle? {
        val hist = ForYou.history()
        return withContext(Dispatchers.Default) {
            val all = DiscoverData.load(ctx)
            val key = "${UserLists.watched.get().size}/${UserLists.watchlist.get().size}/${hist.size}/${AdultPref.enabled}/${KidsPref.active}/${KidsPref.maxAge.get()}"
            val pool0 = ranked?.takeIf { key == rankedKey } ?: run {
                // Taste-ranked candidates (already excludes watched/history, adult and kids filters).
                var r = ForYou.compute(all, hist, 400)
                if (r.isEmpty()) {
                    // No taste data yet: well-rated popular titles.
                    val seen = UserLists.watched.get()
                    val adult = AdultPref.enabled
                    r = all.asSequence()
                        .filter { it.id !in seen && it.votes >= 20000 && it.rating >= 7f }
                        .filter { adult || it.genres.none { g -> g in AdultPref.adultGenres } }
                        .filter { KidsPref.ok(it.cert) }
                        .sortedByDescending { it.votes }.take(400).toList()
                }
                ranked = r; rankedKey = key; r
            }
            val byType = pool0.filter { type == 0 || (type == 2) == it.series }
            val good = byType.filter { it.rating >= 6.5f }.ifEmpty { byType }
            val pool = good.filter { it.id !in shown }.ifEmpty { good }
            if (pool.isEmpty()) return@withContext null
            // Weighted random: higher-ranked titles are more likely, but anything in the pool can come up.
            val w = DoubleArray(pool.size) { i -> 1.0 / (1.0 + i / 25.0) * (0.6 + pool[i].rating / 10.0) }
            var x = Math.random() * w.sum()
            for (i in pool.indices) { x -= w[i]; if (x <= 0) return@withContext pool[i] }
            pool.last()
        }
    }
}

private val fa get() = java.util.Locale.getDefault().language == "fa"
private fun t(en: String, f: String) = if (fa) f else en

@Composable
fun TonightDialog(onDismiss: () -> Unit, onWatch: (DTitle) -> Unit, onAllSources: (DTitle) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var type by remember { mutableStateOf(0) }
    var roll by remember { mutableStateOf(0) }
    var cur by remember { mutableStateOf<DTitle?>(null) }
    var none by remember { mutableStateOf(false) }
    val shown = remember { HashSet<String>() }
    LaunchedEffect(type, roll) {
        val p = runCatching { Tonight.pick(ctx, type, shown) }.getOrNull()
        if (p != null) { shown.add(p.id); cur = p; none = false } else none = true
    }
    val d = cur
    if (d == null) {
        if (none) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(t("Nothing to suggest", "پیشنهادی پیدا نشد")) },
                text = { Text(t("No unwatched title matches. Try another type.", "عنوان ندیده‌ای پیدا نشد.")) },
                confirmButton = { androidx.compose.material3.TextButton(onDismiss) { Text(t("Close", "بستن")) } },
            )
        }
        return
    }
    DetailDialog(
        d,
        onDismiss = onDismiss,
        onPerson = null,
        onWatch = { onWatch(d) },
        onAllSources = { onAllSources(d) },
        onSimilar = null,
        header = {
            Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to t("Any", "همه"), 1 to t("Movie", "فیلم"), 2 to t("Series", "سریال")).forEach { (v, lab) ->
                    FilterChip(type == v, { if (type != v) type = v }, { Text(lab) })
                }
            }
        },
        onReroll = { roll++ },
    )
}
