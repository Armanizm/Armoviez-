package eu.kanade.tachiyomi.ui.discover

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

/** Adds newly released titles to Discover from Cinemeta (no key), at most once a week. */
object DiscoverUpdater {
    private const val BASE = "https://v3-cinemeta.strem.io/catalog"
    private const val WEEK = 7L * 24 * 60 * 60 * 1000

    fun file(ctx: Context) = File(ctx.filesDir, "discover_new.json")

    fun readExtra(ctx: Context): JSONArray? = try {
        file(ctx).takeIf { it.exists() }?.readText()?.let { JSONObject(it).getJSONArray("t") }
    } catch (_: Exception) { null }

    fun lastUpdate(ctx: Context): Long = try {
        file(ctx).takeIf { it.exists() }?.readText()?.let { JSONObject(it).optLong("at", 0) } ?: 0
    } catch (_: Exception) { 0 }

    private fun get(url: String): JSONArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "Armoviez")
        c.inputStream.bufferedReader().use { JSONObject(it.readText()).optJSONArray("metas") }
    } catch (_: Exception) { null }

    private val countryCodes: Map<String, String> by lazy {
        Locale.getISOCountries().associateBy { Locale("", it).getDisplayCountry(Locale.ENGLISH).lowercase() } +
            mapOf("united states" to "US", "usa" to "US", "uk" to "GB", "united kingdom" to "GB", "south korea" to "KR", "russia" to "RU", "iran" to "IR", "taiwan" to "TW", "vietnam" to "VN", "czech republic" to "CZ")
    }

    /** Returns true when new titles were saved. */
    fun refreshIfStale(ctx: Context, known: Set<String>, force: Boolean = false): Boolean {
        if (!force && System.currentTimeMillis() - lastUpdate(ctx) < WEEK) return false
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val urls = buildList {
            for (type in listOf("movie", "series")) {
                for (y in listOf(year, year - 1)) for (skip in listOf(0, 50, 100, 150)) add("$BASE/$type/year/genre=$y/skip=$skip.json")
                add("$BASE/$type/top.json")
            }
        }
        val out = JSONArray()
        val seen = HashSet<String>()
        var anyOk = false
        for (u in urls) {
            val metas = get(u) ?: continue
            anyOk = true
            for (i in 0 until metas.length()) {
                val m = metas.optJSONObject(i) ?: continue
                val id = m.optString("imdb_id").ifBlank { m.optString("id") }
                if (!id.startsWith("tt") || id in known || !seen.add(id)) continue
                val rating = m.optString("imdbRating").toFloatOrNull() ?: continue
                val y = m.optString("year").take(4).toIntOrNull() ?: m.optString("releaseInfo").take(4).toIntOrNull() ?: 0
                val genres = JSONArray()
                m.optJSONArray("genres")?.let { g -> for (k in 0 until g.length()) genres.put(g.getString(k)) }
                val countries = JSONArray()
                m.optString("country").split(",").map { it.trim().lowercase() }.mapNotNull { countryCodes[it] }.distinct().forEach { countries.put(it) }
                val pop = m.optDouble("popularity", 0.0)
                val votes = (1000 + pop * 20000).toInt().coerceAtMost(200000)
                out.put(JSONArray().put(id).put(if (m.optString("type") == "series") 1 else 0).put(m.optString("name"))
                    .put(y).put(rating.toDouble()).put(votes).put(genres).put(countries).put(JSONObject.NULL).put(JSONArray()).put(JSONArray()))
            }
        }
        if (!anyOk) return false
        // keep earlier additions too
        readExtra(ctx)?.let { old -> for (i in 0 until old.length()) { val a = old.getJSONArray(i); if (seen.add(a.getString(0))) out.put(a) } }
        file(ctx).writeText(JSONObject().put("at", System.currentTimeMillis()).put("t", out).toString())
        return true
    }
}
