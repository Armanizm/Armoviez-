package eu.kanade.tachiyomi.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract
import eu.kanade.tachiyomi.core.common.Constants
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.history.anime.interactor.GetAnimeHistory
import tachiyomi.domain.items.episode.interactor.GetEpisode
import tachiyomi.domain.items.episode.interactor.GetEpisodesByAnimeId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Armoviez: Android TV launcher "Play next / Continue watching" row from watch history. */
object TvWatchNext {
    private const val PREFIX = "armoviez:"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun syncLater(ctx: Context, delayMs: Long = 0) {
        val app = ctx.applicationContext
        scope.launch { delay(delayMs); sync(app) }
    }

    suspend fun sync(ctx: Context) = withContext(Dispatchers.IO) {
        try {
            if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return@withContext
            val hist = Injekt.get<GetAnimeHistory>().subscribe("").first()
                .filter { it.seenAt != null }.distinctBy { it.animeId }.take(12)
            val getEp = Injekt.get<GetEpisode>()
            val getEps = Injekt.get<GetEpisodesByAnimeId>()
            val wanted = LinkedHashMap<String, ContentValues>()
            for (h in hist) {
                val ep = getEp.await(h.episodeId) ?: continue
                val eps = getEps.await(h.animeId)
                val series = eps.size > 1
                val target = when {
                    !ep.seen && ep.lastSecondSeen > 0 -> ep
                    ep.seen -> eps.filter { !it.seen && it.episodeNumber > ep.episodeNumber }.minByOrNull { it.episodeNumber }
                    else -> null
                } ?: continue
                val cont = target.id == ep.id
                val intent = Intent(ctx, MainActivity::class.java)
                    .setAction(Constants.SHORTCUT_ANIME)
                    .putExtra(Constants.ANIME_EXTRA, h.animeId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val v = ContentValues().apply {
                    put("type", if (series) 3 else 0) // TYPE_TV_EPISODE / TYPE_MOVIE
                    put("watch_next_type", if (cont) 0 else 1) // CONTINUE / NEXT
                    put("title", h.title)
                    if (series) put("episode_title", target.name)
                    h.coverData.url?.takeIf { it.startsWith("http") }?.let {
                        put("poster_art_uri", it)
                        put("poster_art_aspect_ratio", 4) // 2:3
                    }
                    put("intent_uri", intent.toUri(Intent.URI_INTENT_SCHEME))
                    put("internal_provider_id", PREFIX + h.animeId)
                    put("last_engagement_time_utc_millis", h.seenAt!!.time)
                    if (cont) {
                        put("last_playback_position_millis", target.lastSecondSeen.toInt())
                        if (target.totalSeconds > 0) put("duration_millis", target.totalSeconds.toInt())
                    }
                }
                wanted[PREFIX + h.animeId] = v
            }
            val cr = ctx.contentResolver
            val existing = HashMap<String, Long>()
            cr.query(TvContract.WatchNextPrograms.CONTENT_URI, arrayOf("_id", "internal_provider_id"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val pid = c.getString(1) ?: continue
                    if (pid.startsWith(PREFIX)) existing[pid] = c.getLong(0)
                }
            }
            for ((pid, id) in existing) {
                if (pid !in wanted) runCatching { cr.delete(TvContract.buildWatchNextProgramUri(id), null, null) }
            }
            for ((pid, v) in wanted) {
                runCatching {
                    val id = existing[pid]
                    if (id != null) cr.update(TvContract.buildWatchNextProgramUri(id), v, null, null)
                    else cr.insert(TvContract.WatchNextPrograms.CONTENT_URI, v)
                }
            }
        } catch (_: Throwable) {
        }
    }
}
