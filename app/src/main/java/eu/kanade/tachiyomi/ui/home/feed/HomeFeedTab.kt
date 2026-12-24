package eu.kanade.tachiyomi.ui.home.feed

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.QueryStats
import eu.kanade.tachiyomi.util.tvFocus
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import kotlinx.coroutines.launch
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.anime.GlobalSearchContent
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.ui.browse.anime.source.browse.BrowseAnimeSourceScreen
import eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.AnimeSearchScreenModel
import eu.kanade.tachiyomi.ui.entries.anime.AnimeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private val fa get() = java.util.Locale.getDefault().language == "fa"
private fun t(en: String, f: String) = if (fa) f else en

object HomePrefs {
    private val store by lazy { Injekt.get<PreferenceStore>() }
    val hidden by lazy { store.getStringSet("filmyar_home_hidden", emptySet()) }
    val order by lazy { store.getString("filmyar_home_order", "") }
    fun orderList(): List<String> = order.get().split(',').filter { it.isNotBlank() }
}

class HomeFeedScreenModel : AnimeSearchScreenModel() {
    override val feedMode: Boolean get() = true

    fun allSources(): List<AnimeSource> {
        val disabled = preferences.disabledAnimeSources().get()
        val order = HomePrefs.orderList()
        return sourceManager.getOnlineSources()
            .filter { "${it.id}" !in disabled }
            .sortedWith(
                compareBy<AnimeSource>({ order.indexOf("${it.id}").let { i -> if (i < 0) Int.MAX_VALUE else i } })
                    .thenBy { it.name.lowercase() },
            )
    }

    override fun getEnabledSources(): List<AnimeSource> {
        val hidden = HomePrefs.hidden.get()
        return allSources().filter { "${it.id}" !in hidden }
    }

    fun refresh() {
        updateSearchQuery(null)
        resetLast()
        search()
    }
}

data object HomeFeedTab : Tab {
    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 0u,
            title = t("Home", "خانه"),
            icon = rememberVectorPainter(Icons.Outlined.Home),
        )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { HomeFeedScreenModel() }
        val state by screenModel.state.collectAsState()
        var showEditor by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            val sp = Injekt.get<SourcePreferences>()
            val sm = Injekt.get<tachiyomi.domain.source.anime.service.AnimeSourceManager>()
            combine(sm.sources, sp.disabledAnimeSources().changes(), HomePrefs.hidden.changes(), HomePrefs.order.changes()) { a, b, c, d ->
                listOf(a.size, b, c, d)
            }.collectLatest { screenModel.refresh() }
        }
        LaunchedEffect(Unit) { (context as? MainActivity)?.ready = true }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Armoviez") },
                    actions = {
                        IconButton(onClick = { navigator.push(eu.kanade.tachiyomi.ui.more.WatchStatsScreen()) }) {
                            Icon(Icons.Outlined.QueryStats, contentDescription = "Watch stats")
                        }
                        IconButton(onClick = { screenModel.refresh() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = t("Refresh", "تازه‌سازی"))
                        }
                        IconButton(onClick = { showEditor = true }) {
                            Icon(Icons.Outlined.Tune, contentDescription = t("Home sources", "سورس‌های خانه"))
                        }
                    },
                )
            },
        ) { padding ->
          androidx.compose.foundation.layout.Column(Modifier.padding(padding)) {
            ContinueWatchingRow(t("Continue watching", "ادامه‌ی تماشا")) { navigator.push(AnimeScreen(it)) }
            val fyScope = androidx.compose.runtime.rememberCoroutineScope()
            var tonight by remember { mutableStateOf(false) }
            androidx.compose.material3.FilledTonalButton(
                onClick = { tonight = true },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().tvFocus(),
            ) { Text(t("🎲  What to watch tonight?", "🎲  امشب چی ببینم؟")) }
            if (tonight) {
                eu.kanade.tachiyomi.ui.discover.TonightDialog(
                    onDismiss = { tonight = false },
                    onWatch = { d ->
                        tonight = false
                        fyScope.launch {
                            val id = eu.kanade.tachiyomi.ui.discover.ForYou.sourceFor(d.title)
                            navigator.push(if (id != null) AnimeScreen(id) else eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.GlobalAnimeSearchScreen(d.title))
                        }
                    },
                    onAllSources = { d ->
                        tonight = false
                        navigator.push(eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.GlobalAnimeSearchScreen(d.title))
                    },
                )
            }
            ForYouRow(t("For you", "مخصوص تو")) { d ->
                fyScope.launch {
                    val id = eu.kanade.tachiyomi.ui.discover.ForYou.sourceFor(d.title)
                    navigator.push(if (id != null) AnimeScreen(id) else eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.GlobalAnimeSearchScreen(d.title))
                }
            }
            GlobalSearchContent(
                items = state.filteredItems.filter { (_, r) ->
                    r is eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.AnimeSearchItemResult.Loading ||
                        (r is eu.kanade.tachiyomi.ui.browse.anime.source.globalsearch.AnimeSearchItemResult.Success && !r.isEmpty)
                },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                getAnime = { screenModel.getAnime(it) },
                onClickSource = { navigator.push(BrowseAnimeSourceScreen(it.id, null)) },
                onClickItem = { navigator.push(AnimeScreen(it.id, true)) },
                onLongClickItem = { navigator.push(AnimeScreen(it.id, true)) },
            )
          }
        }

        if (showEditor) {
            SourceEditor(screenModel.allSources()) { showEditor = false }
        }
    }
}

@Composable
private fun SourceEditor(sources: List<AnimeSource>, onDismiss: () -> Unit) {
    val list = remember { mutableStateListOf<AnimeSource>().apply { addAll(sources) } }
    val hidden = remember { mutableStateListOf<String>().apply { addAll(HomePrefs.hidden.get()) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Sources on Home", "سورس‌های صفحه‌ی خانه")) },
        text = {
            LazyColumn {
                itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
                    val id = "${s.id}"
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable { if (id in hidden) hidden.remove(id) else hidden.add(id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = id !in hidden, onCheckedChange = { if (it) hidden.remove(id) else hidden.add(id) })
                        Text(s.name, modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                        IconButton(enabled = i > 0, onClick = { list.add(i - 1, list.removeAt(i)) }) {
                            Icon(Icons.Outlined.ArrowUpward, contentDescription = null)
                        }
                        IconButton(enabled = i < list.lastIndex, onClick = { list.add(i + 1, list.removeAt(i)) }) {
                            Icon(Icons.Outlined.ArrowDownward, contentDescription = null)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                HomePrefs.hidden.set(hidden.toSet())
                HomePrefs.order.set(list.joinToString(",") { "${it.id}" })
                onDismiss()
            }) { Text(t("Save", "ذخیره")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("Cancel", "انصراف")) } },
    )
}
