package eu.kanade.tachiyomi.ui.discover

import android.content.Context
import android.content.Intent
import android.net.Uri
import eu.kanade.tachiyomi.util.AdultPref
import eu.kanade.tachiyomi.util.UserLists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tachiyomi.domain.history.anime.interactor.GetAnimeHistory
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.HttpURLConnection
import java.net.URL

/** Armoviez: "For you" picks, one-tap source memory and trailers. */
object ForYou {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** title (normalized) -> anime id of the last thing watched with that title in any source */
    suspend fun history(): Map<String, Long> = withContext(Dispatchers.IO) {
        try {
            Injekt.get<GetAnimeHistory>().subscribe("").first()
                .filter { it.seenAt != null }
                .associate { norm(it.title) to it.animeId }
        } catch (_: Exception) { emptyMap() }
    }

    suspend fun sourceFor(title: String): Long? = history()[norm(title)]

    fun compute(all: List<DTitle>, hist: Map<String, Long>, n: Int = 80): List<DTitle> {
        val liked = UserLists.watchlist.get() + UserLists.watched.get()
        val seeds = all.filter { it.id in liked || norm(it.title) in hist }
        if (seeds.isEmpty()) return emptyList()
        val gw = HashMap<String, Int>(); val pw = HashMap<Int, Int>(); val cw = HashMap<String, Int>()
        for (s in seeds) {
            s.genres.forEach { gw[it] = (gw[it] ?: 0) + 1 }
            s.directors.forEach { pw[it] = (pw[it] ?: 0) + 3 }
            s.cast.forEach { pw[it] = (pw[it] ?: 0) + 1 }
            s.countries.forEach { cw[it] = (cw[it] ?: 0) + 1 }
        }
        val seedIds = seeds.mapTo(HashSet()) { it.id }
        val watched = UserLists.watched.get()
        val adult = AdultPref.enabled
        val k = seeds.size.toDouble()
        return all.asSequence()
            .filter { it.id !in seedIds && it.id !in watched && it.votes >= 3000 && norm(it.title) !in hist }
            .filter { adult || it.genres.none { g -> g in AdultPref.adultGenres } }
            .filter { eu.kanade.tachiyomi.util.KidsPref.ok(it.cert) }
            .map { o ->
                val sc = 10.0 * o.genres.sumOf { gw[it] ?: 0 } / k +
                    3.0 * o.directors.sumOf { pw[it] ?: 0 } + o.cast.sumOf { pw[it] ?: 0 } +
                    2.0 * o.countries.sumOf { cw[it] ?: 0 } / k +
                    2.0 * o.rating + kotlin.math.ln(o.votes.toDouble())
                o to sc
            }
            .sortedByDescending { it.second }
            .map { it.first }.take(n).toList()
    }

    suspend fun trailer(id: String, series: Boolean): String? = withContext(Dispatchers.IO) {
        try {
            val c = URL("https://v3-cinemeta.strem.io/meta/${if (series) "series" else "movie"}/$id.json").openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            val meta = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONObject("meta")
            meta.optJSONArray("trailerStreams")?.optJSONObject(0)?.optString("ytId")?.takeIf { it.isNotBlank() }
                ?: meta.optJSONArray("trailers")?.optJSONObject(0)?.optString("source")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }

    fun openYoutube(ctx: Context, yt: String) {
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$yt")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(app) } catch (_: Exception) {
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$yt")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
    }
}
