package eu.kanade.tachiyomi.ui.player

import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.zip.ZipInputStream

object AutoSubs {
    private val store by lazy { Injekt.get<PreferenceStore>() }
    val enabled by lazy { store.getBoolean("armoviez_autosubs", true) }
    val apiKey by lazy { store.getString("armoviez_subdl_key", "") }
    val langs by lazy { store.getString("armoviez_sub_langs", "FA,EN") }

    fun cleanTitle(t: String): Pair<String, Int?> {
        val year = Regex("""\b(19[0-9]{2}|20[0-9]{2})\b""").find(t)?.value?.toIntOrNull()
        val name = t.replace(Regex("""[\(\[].*?[\)\]]"""), " ")
            .replace(Regex("""\b(19|20)\d{2}\b"""), " ")
            .replace(Regex("""[._]"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        return name to year
    }

    /** Returns a local subtitle file path, or null. Blocking: call off the main thread. */
    fun fetch(context: Context, title: String, episode: Int?, isSeries: Boolean): Pair<String, String>? {
        val key = apiKey.get().trim()
        if (key.isEmpty() || !enabled.get()) return null
        val client = Injekt.get<NetworkHelper>().client
        val (name, year) = cleanTitle(title)
        if (name.isBlank()) return null
        val wanted = langs.get().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val url = "https://api.subdl.com/api/v1/subtitles".toHttpUrl().newBuilder()
            .addQueryParameter("api_key", key)
            .addQueryParameter("film_name", name)
            .addQueryParameter("languages", wanted.joinToString(","))
            .addQueryParameter("subs_per_page", "30")
            .addQueryParameter("client", "custom_integration")
            .apply {
                if (year != null && !isSeries) addQueryParameter("year", "$year")
                if (isSeries) {
                    addQueryParameter("type", "tv")
                    episode?.let { addQueryParameter("episode_number", "$it") }
                }
            }.build()
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
        val json = JSONObject(body)
        if (!json.optBoolean("status")) return null
        val subs = json.optJSONArray("subtitles") ?: return null
        val list = (0 until subs.length()).map { subs.getJSONObject(it) }
        val best = wanted.firstNotNullOfOrNull { l ->
            list.firstOrNull { it.optString("lang").uppercase().startsWith(l) || it.optString("language").uppercase() == l }
        } ?: list.firstOrNull() ?: return null
        val lang = best.optString("language", best.optString("lang", "sub"))
        val path = best.optString("url").takeIf { it.isNotEmpty() } ?: return null
        val dir = File(context.cacheDir, "autosubs").apply { mkdirs() }
        client.newCall(Request.Builder().url("https://dl.subdl.com$path").build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            ZipInputStream(resp.body.byteStream()).use { zip ->
                var e = zip.nextEntry
                val pickEp = episode?.let { Regex("""(?i)(e|ep|x)0*$it\b""") }
                var fallback: File? = null
                while (e != null) {
                    val n = e.name.lowercase()
                    if (!e.isDirectory && (n.endsWith(".srt") || n.endsWith(".ass") || n.endsWith(".ssa") || n.endsWith(".vtt"))) {
                        val out = File(dir, "${System.currentTimeMillis()}_${File(e.name).name}")
                        out.outputStream().use { zip.copyTo(it) }
                        if (!isSeries || pickEp == null || pickEp.containsMatchIn(n)) return out.absolutePath to lang
                        if (fallback == null) fallback = out
                    }
                    e = zip.nextEntry
                }
                return fallback?.let { it.absolutePath to lang }
            }
        }
    }
}
