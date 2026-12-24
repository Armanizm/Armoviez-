package eu.kanade.tachiyomi.source.anime.archive

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/** Built-in source for Internet Archive (archive.org) movies. */
class ArchiveOrgSource : AnimeHttpSource() {
    override val name = "Internet Archive"
    override val baseUrl = "https://archive.org"
    override val lang = "all"
    override val supportsLatest = true
    override val id: Long = ID

    private val erotic = "subject:(erotic OR erotica OR softcore OR sexploitation OR \"adult film\")"
    private val fields = listOf("identifier", "title", "year", "description", "subject", "creator")

    private fun searchUrl(q: String, sort: String, page: Int): Request {
        val b = "$baseUrl/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("rows", "40")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("sort[]", sort)
            .addQueryParameter("output", "json")
        fields.forEach { b.addQueryParameter("fl[]", it) }
        return GET(b.build(), headers)
    }

    private val films = "collection:(feature_films OR moviesandfilms OR classic_cinema)"
    private val adult get() = eu.kanade.tachiyomi.util.AdultPref.enabled
    private val home get() = if (adult) erotic else "$films AND NOT $erotic"
    override fun popularAnimeRequest(page: Int) = searchUrl("mediatype:movies AND $home", "downloads desc", page)
    override fun popularAnimeParse(response: Response) = parse(response)
    override fun latestUpdatesRequest(page: Int) = searchUrl("mediatype:movies AND $home", "addeddate desc", page)
    override fun latestUpdatesParse(response: Response) = parse(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val scope = filters.filterIsInstance<ScopeFilter>().firstOrNull()?.state ?: 0
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.state ?: 0
        val qq = query.replace("\"", "").replace("(", " ").replace(")", " ").trim()
        var q = "mediatype:movies"
        if (qq.isNotBlank()) q += " AND (title:($qq) OR subject:($qq))"
        q += when (scope) {
            0 -> if (adult) " AND $erotic" else " AND $films"
            1 -> " AND $films"
            else -> ""
        }
        if (!adult) q += " AND NOT $erotic"
        val dec = filters.filterIsInstance<DecadeFilter>().firstOrNull()?.state ?: 0
        if (dec == 1) q += " AND year:[1890 TO 1939]"
        if (dec >= 2) { val y = 1940 + (dec - 2) * 10; q += " AND year:[$y TO ${y + 9}]" }
        val lang = filters.filterIsInstance<LangFilter>().firstOrNull()?.state ?: 0
        if (lang > 0) q += " AND language:(${LANGS[lang].second})"
        val s = when (sort) { 1 -> "addeddate desc"; 2 -> "year desc"; 3 -> "avg_rating desc"; else -> "downloads desc" }
        return searchUrl(q, s, page)
    }
    override fun searchAnimeParse(response: Response) = parse(response)

    override fun getFilterList() = AnimeFilterList(ScopeFilter(), SortFilter(), DecadeFilter(), LangFilter())

    private class DecadeFilter : AnimeFilter.Select<String>(
        "Decade",
        arrayOf("Any", "Before 1940", "1940s", "1950s", "1960s", "1970s", "1980s", "1990s", "2000s", "2010s", "2020s"),
    )
    private class LangFilter : AnimeFilter.Select<String>("Language", LANGS.map { it.first }.toTypedArray())

    private class ScopeFilter : AnimeFilter.Select<String>("Scope", arrayOf("Erotic", "Feature films", "All movies"))
    private class SortFilter : AnimeFilter.Select<String>("Sort", arrayOf("Most viewed", "Newest added", "Year", "Rating"))

    private fun str(o: JSONObject, k: String): String? = when (val v = o.opt(k)) {
        is JSONArray -> (0 until v.length()).joinToString(", ") { v.optString(it) }
        null, JSONObject.NULL -> null
        else -> v.toString()
    }

    private fun parse(response: Response): AnimesPage {
        val r = JSONObject(response.body.string()).getJSONObject("response")
        val docs = r.getJSONArray("docs")
        val list = (0 until docs.length()).map { i ->
            val d = docs.getJSONObject(i)
            val idf = d.getString("identifier")
            SAnime.create().apply {
                url = idf
                title = str(d, "title") ?: idf
                thumbnail_url = "$baseUrl/services/img/$idf"
                author = str(d, "creator")
                description = listOfNotNull(str(d, "year"), str(d, "description")).joinToString("\n")
                genre = str(d, "subject")
                initialized = true
            }
        }
        val start = r.optInt("start")
        val found = r.optInt("numFound")
        return AnimesPage(list, start + docs.length() < found)
    }

    override fun getAnimeUrl(anime: SAnime) = "$baseUrl/details/${anime.url}"
    override suspend fun getAnimeDetails(anime: SAnime): SAnime = anime.apply { initialized = true }

    override fun episodeListRequest(anime: SAnime) = GET("$baseUrl/metadata/${anime.url}", headers)
    override fun episodeListParse(response: Response): List<SEpisode> {
        val o = JSONObject(response.body.string())
        val idf = o.getJSONObject("metadata").getString("identifier")
        val groups = videoFiles(o).map { it.first.substringBeforeLast('.') }.distinct()
        return groups.mapIndexed { i, base ->
            SEpisode.create().apply {
                url = "$idf|$base"
                name = if (groups.size == 1) "Movie" else base.substringAfterLast('/')
                episode_number = (i + 1).toFloat()
            }
        }.reversed()
    }

    private fun videoFiles(o: JSONObject): List<Pair<String, Long>> {
        val files = o.optJSONArray("files") ?: return emptyList()
        val exts = listOf(".mp4", ".mkv", ".webm", ".ogv", ".avi", ".mpeg", ".m4v")
        return (0 until files.length()).map { files.getJSONObject(it) }
            .filter { f -> val n = f.optString("name").lowercase(); exts.any { n.endsWith(it) } }
            .map { it.getString("name") to (it.optString("size", "0").toLongOrNull() ?: 0L) }
    }

    override fun videoListRequest(episode: SEpisode) = GET("$baseUrl/metadata/${episode.url.substringBefore('|')}", headers)
    override fun videoListParse(response: Response): List<Video> = throw UnsupportedOperationException()

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val idf = episode.url.substringBefore('|')
        val base = episode.url.substringAfter('|')
        val o = client.newCall(videoListRequest(episode)).execute().use { JSONObject(it.body.string()) }
        return videoFiles(o).filter { it.first.substringBeforeLast('.') == base }
            .sortedWith(compareBy({ !it.first.lowercase().endsWith(".mp4") }, { -it.second }))
            .map { (n, size) ->
                val enc = n.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                val direct = "$baseUrl/download/$idf/$enc"
                Video(direct, "${n.substringAfterLast('.').uppercase()} · ${size / 1_048_576} MB", direct)
            }
    }

    companion object { const val ID = 7_266_191_001L }

}

private val LANGS = listOf(
    "Any" to "",
    "English" to "eng OR English",
    "French" to "fre OR fra OR French",
    "Italian" to "ita OR Italian",
    "German" to "ger OR deu OR German",
    "Spanish" to "spa OR Spanish",
    "Persian" to "per OR fas OR Persian OR Farsi",
    "Japanese" to "jpn OR Japanese",
    "Russian" to "rus OR Russian",
    "Swedish" to "swe OR Swedish",
)
