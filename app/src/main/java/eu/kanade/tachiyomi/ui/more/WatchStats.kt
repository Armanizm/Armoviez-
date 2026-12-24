package eu.kanade.tachiyomi.ui.more

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.discover.DiscoverData
import eu.kanade.tachiyomi.util.AdultPref
import eu.kanade.tachiyomi.util.UserLists
import eu.kanade.tachiyomi.util.tvFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.domain.entries.anime.interactor.GetAnime
import tachiyomi.domain.history.anime.interactor.GetAnimeHistory
import tachiyomi.domain.items.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/** Armoviez: watch stats from the app's history (episodes + progress) and Discover watched marks. */
data class ArmStats(
    val totalSec: Long,
    val estimated: Boolean,
    val week: Pair<Int, Int>, // titles, episodes
    val month: Pair<Int, Int>,
    val all: Pair<Int, Int>,
    val marked: Int,
    val genres: List<Pair<String, Int>>,
    val topTitle: String?,
    val topEps: Int,
    val topSec: Long,
    val streak: Int,
)

object ArmStatsCalc {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    suspend fun compute(ctx: Context): ArmStats = withContext(Dispatchers.IO) {
        val getHist = Injekt.get<GetAnimeHistory>()
        val getEps = Injekt.get<GetEpisodesByAnimeId>()
        val getAnime = Injekt.get<GetAnime>()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val weekStart = today.with(TemporalAdjusters.previousOrSame(WeekFields.of(Locale.getDefault()).firstDayOfWeek))
        val monthStart = today.withDayOfMonth(1)

        data class HRow(val anime: Long, val day: LocalDate, val sec: Long) // sec < 0 = unknown duration
        val rows = ArrayList<HRow>()
        val titles = HashMap<Long, String>()
        val animes = runCatching { getHist.subscribe("").first() }.getOrDefault(emptyList()).distinctBy { it.animeId }
        for (a in animes) {
            titles[a.animeId] = a.title
            val eps = getEps.await(a.animeId).associateBy { it.id }
            for (h in runCatching { getHist.await(a.animeId) }.getOrDefault(emptyList())) {
                val at = h.seenAt?.time ?: 0L
                if (at <= 0L) continue
                val e = eps[h.episodeId]
                val ms = when {
                    e == null -> -1L
                    e.seen && e.totalSeconds > 0 -> e.totalSeconds
                    e.lastSecondSeen > 0 -> e.lastSecondSeen
                    e.seen -> -1L
                    else -> 0L
                }
                rows.add(HRow(a.animeId, Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), if (ms < 0) -1L else ms / 1000))
            }
        }
        val known = rows.filter { it.sec > 0 }
        val avg = if (known.isNotEmpty()) known.sumOf { it.sec } / known.size else 45L * 60
        val unknown = rows.count { it.sec < 0 }
        fun secOf(r: HRow) = if (r.sec < 0) avg else r.sec
        fun span(from: LocalDate?) = rows.filter { from == null || !it.day.isBefore(from) }.let { l -> l.map { it.anime }.toSet().size to l.size }

        // Genres: match history titles to the Discover catalog, else the source's own genre tags; plus watched marks.
        val all = runCatching { DiscoverData.load(ctx) }.getOrDefault(emptyList())
        val want = titles.values.mapTo(HashSet()) { norm(it) }
        val marked = UserLists.watched.get()
        val byNorm = HashMap<String, List<String>>()
        val markedGenres = ArrayList<List<String>>()
        val markedNorms = HashSet<String>()
        for (d in all) {
            val n = norm(d.title)
            if (n in want && n !in byNorm) byNorm[n] = d.genres
            if (d.id in marked) { markedGenres.add(d.genres); markedNorms.add(n) }
        }
        val gc = HashMap<String, Int>()
        fun addG(l: List<String>) = l.toSet().forEach { gc[it] = (gc[it] ?: 0) + 1 }
        for ((id, ti) in titles) {
            val g = byNorm[norm(ti)] ?: runCatching { getAnime.await(id)?.genre }.getOrNull().orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
            addG(g)
        }
        markedGenres.forEach { addG(it) }
        val adult = AdultPref.enabled
        val genres = gc.entries.filter { adult || it.key !in AdultPref.adultGenres }
            .sortedByDescending { it.value }.take(5).map { DiscoverData.genreLabel(it.key) to it.value }

        val per = rows.groupBy { it.anime }
        val top = per.maxByOrNull { (_, l) -> l.sumOf { secOf(it) } }

        val days = rows.mapTo(HashSet()) { it.day }
        var d = if (today in days) today else today.minusDays(1)
        var streak = 0
        while (d in days) { streak++; d = d.minusDays(1) }

        val histNorms = titles.values.mapTo(HashSet()) { norm(it) }
        val extraMarked = markedNorms.count { it !in histNorms }
        val allSpan = span(null)
        ArmStats(
            totalSec = rows.sumOf { secOf(it) },
            estimated = unknown > 0,
            week = span(weekStart),
            month = span(monthStart),
            all = (allSpan.first + extraMarked) to allSpan.second,
            marked = marked.size,
            genres = genres,
            topTitle = top?.let { titles[it.key] },
            topEps = top?.value?.size ?: 0,
            topSec = top?.value?.sumOf { secOf(it) } ?: 0L,
            streak = streak,
        )
    }

    fun dur(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60
        return when {
            h >= 48 -> "${h / 24} d ${h % 24} h"
            h > 0 -> "$h h $m min"
            else -> "$m min"
        }
    }
}

class WatchStatsScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val ctx = LocalContext.current.applicationContext
        var s by remember { mutableStateOf<ArmStats?>(null) }
        LaunchedEffect(Unit) { s = runCatching { ArmStatsCalc.compute(ctx) }.getOrNull() ?: ArmStats(0, false, 0 to 0, 0 to 0, 0 to 0, 0, emptyList(), null, 0, 0, 0) }
        Scaffold(topBar = { AppBar(title = "Watch stats", navigateUp = navigator::pop) }) { pad ->
            val st = s
            if (st == null) {
                Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                return@Scaffold
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    StatCard("Total watch time", (if (st.estimated) "≈ " else "") + ArmStatsCalc.dur(st.totalSec),
                        if (st.estimated) "Some episodes have no saved duration; their time is estimated." else null)
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(1f)) { StatCard("This week", "${st.week.first} titles", "${st.week.second} episodes") }
                        Box(Modifier.weight(1f)) { StatCard("This month", "${st.month.first} titles", "${st.month.second} episodes") }
                        Box(Modifier.weight(1f)) { StatCard("All time", "${st.all.first} titles", "${st.all.second} episodes") }
                    }
                }
                item {
                    StatCard("Current streak", if (st.streak == 1) "1 day" else "${st.streak} days", "Days in a row with something watched")
                }
                item {
                    StatCard("Most watched", st.topTitle ?: "—",
                        st.topTitle?.let { "${st.topEps} episodes · ${ArmStatsCalc.dur(st.topSec)}" })
                }
                item {
                    StatCard("Top genres",
                        if (st.genres.isEmpty()) "—" else st.genres.mapIndexed { i, (g, n) -> "${i + 1}. $g ($n)" }.joinToString("\n"),
                        null)
                }
                item {
                    StatCard("Marked watched in Discover", "${st.marked}", null)
                }
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, sub: String?) {
    Column(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .tvFocus().focusable()
            .padding(14.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 2.dp))
        sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
