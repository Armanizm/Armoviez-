package eu.kanade.tachiyomi.ui.discover

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import coil3.compose.AsyncImage
import tachiyomi.presentation.core.util.collectAsState
import eu.kanade.tachiyomi.util.tvFocus
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.GlobalAnimeSearchScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.Locale
import java.util.zip.GZIPInputStream

data class DTitle(
    val id: String,
    val series: Boolean,
    val title: String,
    val year: Int,
    val rating: Float,
    val votes: Int,
    val genres: List<String>,
    val countries: List<String>,
    val cert: String?,
    val directors: IntArray,
    val cast: IntArray,
)

enum class DSort { POPULAR, RATING, NEWEST, OLDEST }

data class DFilter(
    val query: String = "",
    val type: Int = 0, // 0 all, 1 movie, 2 series
    val genres: Set<String> = emptySet(),
    val countries: Set<String> = emptySet(),
    val certs: Set<String> = emptySet(),
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val minRating: Float = 0f,
    val sort: DSort = DSort.POPULAR,
    val person: Int? = null,
    val minVotes: Int = 0,
    val limit: Int = 0,
    val similarTo: String? = null,
    val listName: String? = null,
    val only: Int = 0, // 1 watchlist, 2 unwatched
    val forYou: Boolean = false,
)

data class DList(val en: String, val fa: String, val f: DFilter)

val readyLists: List<DList> = buildList {
    add(DList("For you", "مخصوص تو", DFilter(forYou = true)))
    add(DList("Top 250 movies", "۲۵۰ فیلم برتر", DFilter(type = 1, sort = DSort.RATING, minVotes = 25000, limit = 250)))
    add(DList("Top 100 series", "۱۰۰ سریال برتر", DFilter(type = 2, sort = DSort.RATING, minVotes = 15000, limit = 100)))
    add(DList("Most popular", "پربیننده‌ترین‌ها", DFilter(sort = DSort.POPULAR, limit = 200)))
    add(DList("Classics (before 1970)", "کلاسیک‌ها (قبل از ۱۹۷۰)", DFilter(type = 1, yearTo = 1969, sort = DSort.RATING, minVotes = 5000, limit = 200)))
    add(DList("Iranian cinema", "سینمای ایران", DFilter(countries = setOf("IR"), sort = DSort.RATING, minVotes = 500)))
    add(DList("New & good (last 3 years)", "تازه و خوب (۳ سال اخیر)", DFilter(yearFrom = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 3, minRating = 7f, minVotes = 2000, sort = DSort.POPULAR)))
    for (dec in listOf(1950, 1960, 1970, 1980, 1990, 2000, 2010, 2020)) {
        add(DList("Best of the ${dec}s", "بهترین‌های دهه‌ی ${dec}", DFilter(type = 1, yearFrom = dec, yearTo = dec + 9, sort = DSort.RATING, minVotes = 5000, limit = 100)))
    }
    for ((c, en, f) in listOf(Triple("FR", "French", "فرانسه"), Triple("IT", "Italian", "ایتالیا"), Triple("JP", "Japanese", "ژاپن"), Triple("KR", "Korean", "کره"), Triple("IN", "Indian", "هند"), Triple("TR", "Turkish", "ترکیه"), Triple("ES", "Spanish", "اسپانیا"), Triple("DE", "German", "آلمان"))) {
        add(DList("Best $en films", "بهترین فیلم‌های $f", DFilter(type = 1, countries = setOf(c), sort = DSort.RATING, minVotes = 3000, limit = 100)))
    }
}

object DiscoverData {
    @Volatile var all: List<DTitle>? = null
    var genres: List<String> = emptyList()
    var countries: List<String> = emptyList()
    var certs: List<String> = emptyList()
    var people: Array<String> = emptyArray()

    fun load(context: Context): List<DTitle> {
        all?.let { return it }
        val g = HashMap<String, Int>()
        val c = HashMap<String, Int>()
        val r = HashMap<String, Int>()
        val list: ArrayList<DTitle>
        java.io.DataInputStream(java.io.BufferedInputStream(GZIPInputStream(context.assets.open("discover.bin"), 65536), 65536)).use { inp ->
            val buf = ByteArray(65536)
            fun str(): String { val n = inp.readUnsignedShort(); inp.readFully(buf, 0, n); return String(buf, 0, n, Charsets.UTF_8) }
            check(inp.readInt() == 0x41524D31)
            val gs = Array(inp.readUnsignedShort()) { str() }
            val cs = Array(inp.readUnsignedShort()) { str() }
            val rs = Array(inp.readUnsignedShort()) { str() }
            people = Array(inp.readInt()) { str() }
            val n = inp.readInt()
            list = ArrayList(n + 2000)
            repeat(n) {
                val id = str(); val series = inp.readByte().toInt() == 1; val title = str()
                val year = inp.readShort().toInt(); val rating = inp.readFloat(); val votes = inp.readInt()
                val gl = List(inp.readUnsignedByte()) { gs[inp.readUnsignedByte()] }
                val cl = List(inp.readUnsignedByte()) { cs[inp.readUnsignedByte()] }
                val ri = inp.readUnsignedByte()
                val cert = if (ri == 0) null else rs[ri - 1]
                val dirs = IntArray(inp.readUnsignedByte()) { inp.readInt() }
                val cast = IntArray(inp.readUnsignedByte()) { inp.readInt() }
                gl.forEach { g[it] = (g[it] ?: 0) + 1 }
                cl.forEach { c[it] = (c[it] ?: 0) + 1 }
                cert?.let { r[it] = (r[it] ?: 0) + 1 }
                list.add(DTitle(id, series, title, year, rating, votes, gl, cl, cert, dirs, cast))
            }
        }
        val ids = HashSet<String>(list.size * 2).apply { list.forEach { add(it.id) } }
        DiscoverUpdater.readExtra(context)?.let { ex ->
            for (i in 0 until ex.length()) {
                val a = ex.optJSONArray(i) ?: continue
                if (!ids.add(a.getString(0))) continue
                val gl = a.getJSONArray(6).let { j -> List(j.length()) { j.getString(it) } }
                val cl = a.getJSONArray(7).let { j -> List(j.length()) { j.getString(it) } }
                gl.forEach { g[it] = (g[it] ?: 0) + 1 }
                cl.forEach { c[it] = (c[it] ?: 0) + 1 }
                list.add(
                    DTitle(
                        id = a.getString(0), series = a.getInt(1) == 1, title = a.getString(2),
                        year = a.optInt(3, 0), rating = a.getDouble(4).toFloat(), votes = a.getInt(5),
                        genres = gl, countries = cl, cert = null, directors = IntArray(0), cast = IntArray(0),
                    ),
                )
            }
        }
        genres = g.keys.sortedBy { genreLabel(it) }
        countries = c.entries.sortedByDescending { it.value }.map { it.key }
        certs = listOf("0", "7", "12", "16", "18").filter { it in r }
        all = list
        return list
    }

    private val fa get() = Locale.getDefault().language == "fa"
    private val genreFa = mapOf(
        "Action" to "اکشن", "Adventure" to "ماجراجویی", "Animation" to "انیمیشن", "Biography" to "زندگی‌نامه",
        "Comedy" to "کمدی", "Crime" to "جنایی", "Documentary" to "مستند", "Drama" to "درام", "Family" to "خانوادگی",
        "Fantasy" to "فانتزی", "Film-Noir" to "نوآر", "History" to "تاریخی", "Horror" to "ترسناک", "Music" to "موسیقی",
        "Musical" to "موزیکال", "Mystery" to "معمایی", "Romance" to "عاشقانه", "Sci-Fi" to "علمی‌تخیلی", "Sport" to "ورزشی",
        "Thriller" to "هیجانی", "War" to "جنگی", "Western" to "وسترن", "Reality-TV" to "واقع‌نما", "Talk-Show" to "گفتگو",
        "Game-Show" to "مسابقه", "News" to "خبری", "Short" to "کوتاه", "Adult" to "بزرگسال", "Erotic" to "اروتیک",
    )
    fun genreLabel(g: String) = if (fa) genreFa[g] ?: g else g
    fun countryLabel(c: String): String = Locale("", c).getDisplayCountry(Locale.getDefault()).ifBlank { c }
}

class DiscoverScreenModel(private val context: Context) : StateScreenModel<DiscoverScreenModel.State>(State()) {
    data class State(
        val loading: Boolean = true,
        val filter: DFilter = DFilter(),
        val results: List<DTitle> = emptyList(),
        val total: Int = 0,
    )

    private var job: Job? = null

    init {
        screenModelScope.launch {
            withContext(Dispatchers.IO) { DiscoverData.load(context) }
            applyFilter(state.value.filter)
            val updated = withContext(Dispatchers.IO) {
                try {
                    DiscoverData.all?.let { all -> DiscoverUpdater.refreshIfStale(context, all.mapTo(HashSet()) { it.id }) } ?: false
                } catch (_: Exception) { false }
            }
            if (updated) {
                DiscoverData.all = null
                withContext(Dispatchers.IO) { DiscoverData.load(context) }
                applyFilter(state.value.filter)
            }
        }
    }

    fun update(f: (DFilter) -> DFilter) = applyFilter(f(state.value.filter))

    private fun applyFilter(filter: DFilter) {
        mutableState.update { it.copy(filter = filter) }
        val all = (DiscoverData.all ?: return).let { a ->
            if (eu.kanade.tachiyomi.util.KidsPref.active) a.filter { eu.kanade.tachiyomi.util.KidsPref.ok(it.cert) } else a
        }
        job?.cancel()
        job = screenModelScope.launch {
            val hist = if (filter.forYou) ForYou.history() else emptyMap()
            val res = withContext(Dispatchers.Default) {
                if (filter.forYou) return@withContext ForYou.compute(all, hist)
                val q = filter.query.trim().lowercase()
                val adult = eu.kanade.tachiyomi.util.AdultPref.enabled
                val target = filter.similarTo?.let { id -> all.firstOrNull { it.id == id } }
                if (target != null) {
                    val tg = target.genres.toSet(); val td = target.directors.toSet(); val tc = target.cast.toSet(); val tco = target.countries.toSet()
                    val scored = all.asSequence().filter { it.id != target.id && (adult || it.genres.none { g -> g in eu.kanade.tachiyomi.util.AdultPref.adultGenres }) }
                        .map { o ->
                            var sc = 3 * o.genres.count { it in tg } + 5 * o.directors.count { it in td } + 2 * o.cast.count { it in tc } + (if (o.countries.any { it in tco }) 1 else 0)
                            if (tg.isNotEmpty() && o.genres.toSet() == tg) sc += 3
                            if (o.series == target.series) sc += 1
                            if (target.year > 0 && o.year > 0 && kotlin.math.abs(o.year - target.year) <= 10) sc += 1
                            o to sc
                        }
                        .filter { it.second >= 7 && it.first.votes >= 1000 }
                        .sortedByDescending { it.second * 100.0 + it.first.rating * 5 + kotlin.math.ln(it.first.votes.toDouble()) }
                        .map { it.first }.take(60).toList()
                    return@withContext scored
                }
                val wl = eu.kanade.tachiyomi.util.UserLists.watchlist.get()
                val seen = eu.kanade.tachiyomi.util.UserLists.watched.get()
                var s = all.asSequence().filter { t ->
                    (filter.only != 1 || t.id in wl) && (filter.only != 2 || t.id !in seen) &&
                    t.votes >= filter.minVotes &&
                    (adult || t.genres.none { it in eu.kanade.tachiyomi.util.AdultPref.adultGenres }) &&
                    (filter.type == 0 || (filter.type == 2) == t.series) &&
                        (q.isEmpty() || t.title.lowercase().contains(q)) &&
                        (filter.genres.isEmpty() || t.genres.any { it in filter.genres }) &&
                        (filter.countries.isEmpty() || t.countries.any { it in filter.countries }) &&
                        (filter.certs.isEmpty() || t.cert in filter.certs) &&
                        (filter.yearFrom == null || t.year >= filter.yearFrom) &&
                        (filter.yearTo == null || (t.year in 1..filter.yearTo)) &&
                        t.rating >= filter.minRating &&
                        (filter.person == null || filter.person in t.directors || filter.person in t.cast)
                }
                s = when (filter.sort) {
                    DSort.POPULAR -> s.sortedByDescending { it.votes }
                    DSort.RATING -> s.sortedByDescending { it.rating * 1000 + minOf(it.votes, 999999) / 1000 }
                    DSort.NEWEST -> s.sortedByDescending { it.year * 10_000_000L + it.votes }
                    DSort.OLDEST -> s.sortedBy { it.year * 10_000_000L - it.votes }
                }
                if (filter.limit > 0) s.take(filter.limit).toList() else s.toList()
            }
            mutableState.update { it.copy(loading = false, results = res.take(600), total = res.size) }
        }
    }
}

private val fa get() = Locale.getDefault().language == "fa"
private fun t(en: String, f: String) = if (fa) f else en

data object DiscoverTab : Tab {
    override val options: TabOptions
        @Composable
        get() = TabOptions(index = 1u, title = t("Discover", "کشف"), icon = rememberVectorPainter(Icons.Outlined.Explore))

    @Composable
    override fun Content() {
        val context = LocalContext.current.applicationContext
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { DiscoverScreenModel(context) }
        val state by model.state.collectAsState()
        var dialog by remember { mutableStateOf<String?>(null) }
        var detail by remember { mutableStateOf<DTitle?>(null) }
        val f = state.filter
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val wlSet by eu.kanade.tachiyomi.util.UserLists.watchlist.collectAsState()
        val seenSet by eu.kanade.tachiyomi.util.UserLists.watched.collectAsState()
        androidx.compose.runtime.LaunchedEffect(wlSet, seenSet) { if (f.only != 0) model.update { it } }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            eu.kanade.tachiyomi.util.AdultPref.pref.changes().collect { model.update { it } }
        }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            kotlinx.coroutines.flow.merge(eu.kanade.tachiyomi.util.KidsPref.on.changes(), eu.kanade.tachiyomi.util.KidsPref.maxAge.changes())
                .collect { model.update { it } }
        }

        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            OutlinedTextField(
                value = f.query,
                onValueChange = { v -> model.update { it.copy(query = v) } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                placeholder = { Text(t("Search titles", "جستجوی فیلم و سریال")) },
                shape = RoundedCornerShape(24.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val typeLabel = when (f.type) { 1 -> t("Movies", "فیلم"); 2 -> t("Series", "سریال"); else -> t("All", "همه") }
                FilterChip(f.listName != null, { dialog = "lists" }, { Text(f.listName ?: t("Lists", "لیست‌ها")) })
                if (f.listName != null) {
                    TextButton({ model.update { DFilter(query = it.query) } }) { Text("✕") }
                }
                f.person?.let { pi ->
                    FilterChip(true, { model.update { it.copy(person = null) } }, { Text(DiscoverData.people[pi] + "  ✕") })
                }
                FilterChip(f.only == 1, { model.update { it.copy(only = if (it.only == 1) 0 else 1) } }, { Text(t("My watchlist", "می‌خوام ببینم") + " (${wlSet.size})") })
                FilterChip(f.only == 2, { model.update { it.copy(only = if (it.only == 2) 0 else 2) } }, { Text(t("Unwatched", "ندیده‌ها")) })
                FilterChip(f.type != 0, { model.update { it.copy(type = (it.type + 1) % 3) } }, { Text(typeLabel) })
                FilterChip(f.genres.isNotEmpty(), { dialog = "genre" }, { Text(t("Genre", "ژانر") + count(f.genres)) })
                FilterChip(f.yearFrom != null || f.yearTo != null, { dialog = "year" }, {
                    Text(if (f.yearFrom == null && f.yearTo == null) t("Year", "سال") else "${f.yearFrom ?: "…"}–${f.yearTo ?: "…"}")
                })
                FilterChip(f.countries.isNotEmpty(), { dialog = "country" }, { Text(t("Country", "کشور") + count(f.countries)) })
                FilterChip(f.certs.isNotEmpty(), { dialog = "cert" }, { Text(t("Age rating", "رده سنی") + count(f.certs)) })
                FilterChip(f.minRating > 0f, { dialog = "rating" }, {
                    Text(if (f.minRating > 0f) "IMDb ≥ ${"%.1f".format(f.minRating)}" else t("IMDb rating", "امتیاز IMDb"))
                })
                FilterChip(f.sort != DSort.POPULAR, { dialog = "sort" }, { Text(t("Sort", "مرتب‌سازی")) })
                if (f != DFilter(query = f.query)) {
                    TextButton({ model.update { DFilter(query = it.query) } }) { Text(t("Clear", "پاک کردن")) }
                }
            }
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                f.person?.let { PersonHeader(DiscoverData.people[it], state.total) }
                Text(
                    t("${state.total} titles", "${state.total} عنوان"),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(108.dp),
                    contentPadding = PaddingValues(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.results, key = { it.id }) { item ->
                        Column(Modifier.tvFocus().clickable { detail = item }) {
                          Box {
                            AsyncImage(
                                model = "https://images.metahub.space/poster/small/${item.id}/img",
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                                alpha = if (item.id in seenSet) 0.45f else 1f,
                            )
                            val badge = (if (item.id in seenSet) "✓" else "") + (if (item.id in wlSet) "★" else "")
                            if (badge.isNotEmpty()) {
                                Text(
                                    badge,
                                    color = androidx.compose.ui.graphics.Color.Black,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                                        .background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                          }
                            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            Text(
                                "★ ${"%.1f".format(item.rating)}  ·  ${if (item.year > 0) item.year else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        detail?.let { d ->
            DetailDialog(
                d,
                onDismiss = { detail = null },
                onPerson = { pi -> detail = null; model.update { DFilter(person = pi, sort = DSort.NEWEST) } },
                onWatch = {
                    detail = null
                    scope.launch {
                        val id = ForYou.sourceFor(d.title)
                        navigator.push(if (id != null) eu.kanade.tachiyomi.ui.entries.anime.AnimeScreen(id) else GlobalAnimeSearchScreen(d.title))
                    }
                },
                onAllSources = { detail = null; navigator.push(GlobalAnimeSearchScreen(d.title)) },
                onSimilar = { detail = null; model.update { DFilter(similarTo = d.id, listName = t("Similar: ", "مشابه: ") + d.title) } },
            )
        }
        when (dialog) {
            "genre" -> MultiDialog(t("Genre", "ژانر"), DiscoverData.genres.filter { eu.kanade.tachiyomi.util.AdultPref.enabled || it !in eu.kanade.tachiyomi.util.AdultPref.adultGenres }, f.genres, DiscoverData::genreLabel, { dialog = null }) { v -> model.update { it.copy(genres = v) } }
            "country" -> MultiDialog(t("Country", "کشور"), DiscoverData.countries, f.countries, DiscoverData::countryLabel, { dialog = null }) { v -> model.update { it.copy(countries = v) } }
            "cert" -> MultiDialog(t("Age rating", "رده سنی"), DiscoverData.certs, f.certs, { certLabel(it) }, { dialog = null }) { v -> model.update { it.copy(certs = v) } }
            "year" -> YearDialog(f, { dialog = null }) { a, b -> model.update { it.copy(yearFrom = a, yearTo = b) } }
            "rating" -> RatingDialog(f.minRating, { dialog = null }) { v -> model.update { it.copy(minRating = v) } }
            "lists" -> androidx.compose.material3.AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(t("Ready-made lists", "لیست‌های آماده")) },
                text = {
                    LazyColumn(Modifier.heightIn(max = 480.dp)) {
                        items(readyLists.size) { i ->
                            val l = readyLists[i]
                            val name = t(l.en, l.fa)
                            Text(
                                name,
                                modifier = Modifier.fillMaxWidth().clickable { dialog = null; model.update { _ -> l.f.copy(listName = name) } }.padding(vertical = 12.dp),
                            )
                        }
                    }
                },
                confirmButton = { TextButton({ dialog = null }) { Text(t("Close", "بستن")) } },
            )
            "sort" -> SortDialog(f.sort, { dialog = null }) { v -> model.update { it.copy(sort = v) } }
        }
    }
}

private fun count(s: Set<*>) = if (s.isEmpty()) "" else " (${s.size})"

private fun certLabel(c: String) = when (c) {
    "0" -> t("All ages", "همه سنین")
    "7" -> "7+"
    "12" -> "12+"
    "16" -> "16+"
    "18" -> "18+"
    "G" -> t("G · all ages", "G · همه سنین")
    "PG" -> t("PG · parental guidance", "PG · با نظارت والدین")
    "PG-13" -> "PG-13 · +13"
    "R" -> "R · +17"
    "NC-17" -> "NC-17 · +18"
    "TV-Y", "TV-Y7", "TV-G", "TV-PG", "TV-14", "TV-MA" -> c
    else -> c
}

@Composable
private fun MultiDialog(
    title: String,
    options: List<String>,
    selected: Set<String>,
    label: (String) -> String,
    onDismiss: () -> Unit,
    onApply: (Set<String>) -> Unit,
) {
    var sel by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(options) { o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { sel = if (o in sel) sel - o else sel + o },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(o in sel, { sel = if (o in sel) sel - o else sel + o })
                        Text(label(o))
                    }
                }
            }
        },
        confirmButton = { TextButton({ onApply(sel); onDismiss() }) { Text(t("Apply", "اعمال")) } },
        dismissButton = { TextButton({ onApply(emptySet()); onDismiss() }) { Text(t("Clear", "پاک کردن")) } },
    )
}

@Composable
private fun YearDialog(f: DFilter, onDismiss: () -> Unit, onApply: (Int?, Int?) -> Unit) {
    var a by remember { mutableStateOf(f.yearFrom?.toString() ?: "") }
    var b by remember { mutableStateOf(f.yearTo?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Year", "سال")) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(a, { a = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text(t("From", "از")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                OutlinedTextField(b, { b = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text(t("To", "تا")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            }
        },
        confirmButton = { TextButton({ onApply(a.toIntOrNull(), b.toIntOrNull()); onDismiss() }) { Text(t("Apply", "اعمال")) } },
        dismissButton = { TextButton({ onApply(null, null); onDismiss() }) { Text(t("Clear", "پاک کردن")) } },
    )
}

@Composable
private fun RatingDialog(v0: Float, onDismiss: () -> Unit, onApply: (Float) -> Unit) {
    var v by remember { mutableStateOf(v0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("IMDb ≥ ${"%.1f".format(v)}") },
        text = { Slider(v, { v = (it * 2).toInt() / 2f }, valueRange = 0f..9.5f) },
        confirmButton = { TextButton({ onApply(v); onDismiss() }) { Text(t("Apply", "اعمال")) } },
    )
}

@Composable
private fun SortDialog(cur: DSort, onDismiss: () -> Unit, onApply: (DSort) -> Unit) {
    val labels = mapOf(
        DSort.POPULAR to t("Most popular", "محبوب‌ترین"),
        DSort.RATING to t("Highest rated", "بالاترین امتیاز"),
        DSort.NEWEST to t("Newest", "جدیدترین"),
        DSort.OLDEST to t("Oldest", "قدیمی‌ترین"),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Sort", "مرتب‌سازی")) },
        text = {
            Column {
                DSort.entries.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { onApply(s); onDismiss() }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(s == cur, { onApply(s); onDismiss() })
                        Text(labels[s]!!)
                    }
                }
            }
        },
        confirmButton = {},
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun DetailDialog(
    d: DTitle,
    onDismiss: () -> Unit,
    onPerson: ((Int) -> Unit)?,
    onWatch: () -> Unit,
    onAllSources: () -> Unit,
    onSimilar: (() -> Unit)?,
    header: (@Composable () -> Unit)? = null,
    onReroll: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val dscope = androidx.compose.runtime.rememberCoroutineScope()
    var noTrailer by remember(d.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(d.title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                header?.let { h -> item { h() } }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AsyncImage(
                            model = "https://images.metahub.space/poster/medium/${d.id}/img",
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.weight(0.42f).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                        )
                        Column(Modifier.weight(0.58f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text((if (d.series) t("Series", "سریال") else t("Movie", "فیلم")) + (if (d.year > 0) " · ${d.year}" else ""))
                            Text("IMDb ★ ${"%.1f".format(d.rating)}  (${d.votes})")
                            if (d.genres.isNotEmpty()) Text(d.genres.joinToString("، ") { DiscoverData.genreLabel(it) })
                            if (d.countries.isNotEmpty()) Text(d.countries.joinToString("، ") { DiscoverData.countryLabel(it) })
                            d.cert?.let { Text(certLabel(it)) }
                        }
                    }
                }
                item {
                    val wl by eu.kanade.tachiyomi.util.UserLists.watchlist.collectAsState()
                    val seen by eu.kanade.tachiyomi.util.UserLists.watched.collectAsState()
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(d.id in wl, { eu.kanade.tachiyomi.util.UserLists.toggle(eu.kanade.tachiyomi.util.UserLists.watchlist, d.id) }, {
                            Text(if (d.id in wl) t("★ In watchlist", "★ تو لیستمه") else t("+ Watchlist", "+ می‌خوام ببینم"))
                        })
                        FilterChip(d.id in seen, { eu.kanade.tachiyomi.util.UserLists.toggle(eu.kanade.tachiyomi.util.UserLists.watched, d.id) }, {
                            Text(if (d.id in seen) t("✓ Watched", "✓ دیده‌ام") else t("Mark watched", "دیده‌ام"))
                        })
                    }
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(false, {
                            dscope.launch {
                                val yt = ForYou.trailer(d.id, d.series)
                                if (yt != null) ForYou.openYoutube(ctx, yt) else noTrailer = true
                            }
                        }, { Text(if (noTrailer) t("No trailer", "تریلر نداره") else t("▶ Trailer", "▶ تریلر")) })
                        FilterChip(false, onAllSources, { Text(t("All sources", "همه‌ی منابع")) })
                    }
                    val castDev by eu.kanade.tachiyomi.data.armsync.ArmCast.available.collectAsState()
                    if (castDev != null) {
                        val castNav = cafe.adriel.voyager.navigator.LocalNavigator.current
                        Row(Modifier.padding(top = 4.dp)) {
                            FilterChip(false, {
                                dscope.launch {
                                    val id = ForYou.sourceFor(d.title)
                                    if (id == null) {
                                        android.widget.Toast.makeText(ctx, "Watch it once on this phone first (Find in my sources)", android.widget.Toast.LENGTH_LONG).show()
                                    } else {
                                        eu.kanade.tachiyomi.data.armsync.ArmCast.castAnime(ctx, id) {
                                            onDismiss()
                                            castNav?.push(eu.kanade.tachiyomi.ui.more.ProjectorRemoteScreen())
                                        }
                                    }
                                }
                            }, { Text("📽 Play on projector") })
                        }
                    }
                }
                if (d.directors.isNotEmpty()) {
                    item { Text(t("Director", "کارگردان"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
                    item { androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { d.directors.forEach { pi -> FilterChip(false, { onPerson?.invoke(pi) }, { Text(DiscoverData.people[pi]) }) } } }
                }
                if (d.cast.isNotEmpty()) {
                    item { Text(t("Cast", "بازیگران"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                    item { androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { d.cast.forEach { pi -> FilterChip(false, { onPerson?.invoke(pi) }, { Text(DiscoverData.people[pi]) }) } } }
                }
            }
        },
        confirmButton = { TextButton(onWatch) { Text(t("Find in my sources", "پیدا کن تو منابعم")) } },
        dismissButton = {
            Row {
                if (onReroll != null) {
                    TextButton(onReroll) { Text(t("Another one", "یکی دیگه")) }
                } else if (onSimilar != null) {
                    TextButton(onSimilar) { Text(t("Similar", "مشابه")) }
                }
                TextButton(onDismiss) { Text(t("Close", "بستن")) }
            }
        },
    )
}
