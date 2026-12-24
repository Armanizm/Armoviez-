package eu.kanade.tachiyomi.data.armsync

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.widget.Toast
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.AnimeBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupAnime
import eu.kanade.tachiyomi.data.backup.restore.restorers.AnimeRestorer
import eu.kanade.tachiyomi.ui.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.json.JSONObject
import tachiyomi.data.handlers.anime.AnimeDatabaseHandler
import tachiyomi.domain.entries.anime.interactor.GetAnimeByUrlAndSourceId
import tachiyomi.domain.entries.anime.repository.AnimeRepository
import tachiyomi.domain.history.anime.interactor.GetAnimeHistory
import tachiyomi.domain.items.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.source.anime.service.AnimeSourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.ref.WeakReference

/** "Play on projector" request: phone -> projector (protobuf, encrypted with the pair key). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
class ArmCastRequest(
    @ProtoNumber(1) val source: Long,
    @ProtoNumber(2) val animeUrl: String,
    @ProtoNumber(3) val episodeUrl: String,
    @ProtoNumber(4) val position: Long = 0L,
    @ProtoNumber(5) val sourceName: String = "",
    @ProtoNumber(6) val time: Long = 0L,
    @ProtoNumber(7) val anime: List<BackupAnime> = emptyList(),
)

/** What the phone's remote screen shows. Positions are in seconds. */
data class ArmCastStatus(
    val playing: Boolean,
    val title: String = "",
    val episode: String = "",
    val pos: Float = 0f,
    val duration: Float = 0f,
    val paused: Boolean = false,
    val loading: Boolean = false,
    val subs: Boolean = false,
    val hasNext: Boolean = false,
    val volume: Int = 0,
    val maxVolume: Int = 0,
)

/**
 * Armoviez v1.6: phone as a remote for the projector, over the v1.5 ArmSync link.
 * Phone sends T_CAST (what to play) and T_CTRL (play/pause, seek, volume, ... and "status" polls).
 * The projector resolves the entry with its own copy of the extension and opens the mpv player.
 */
@SuppressLint("StaticFieldLeak")
object ArmCast {
    const val S_NO_SOURCE = 5
    const val S_NO_EPISODE = 6

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A paired device that is on this Wi-Fi right now (null = hide "Play on projector"). */
    val available: StateFlow<ArmDevice?> = combine(ArmSync.devices, ArmSync.peers) { d, p ->
        d.values.firstOrNull { dev -> p.any { it.id == dev.id } }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Phone side: the projector we are remote-controlling. */
    private val _session = MutableStateFlow<ArmDevice?>(null)
    val session: StateFlow<ArmDevice?> = _session

    /** Projector side: the open player, set by PlayerActivity.onCreate/onDestroy. */
    @Volatile private var player: WeakReference<PlayerActivity>? = null

    fun attach(a: PlayerActivity) { player = WeakReference(a) }
    fun detach(a: PlayerActivity) { if (player?.get() === a) player = null }

    fun endSession() { _session.value = null }

    private fun toast(ctx: Context, msg: String) {
        scope.launch(Dispatchers.Main) { runCatching { Toast.makeText(ctx.applicationContext, msg, Toast.LENGTH_LONG).show() } }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun encodeReq(r: ArmCastRequest) = ProtoBuf.encodeToByteArray(ArmCastRequest.serializer(), r)

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeReq(b: ByteArray) = ProtoBuf.decodeFromByteArray(ArmCastRequest.serializer(), b)

    private fun envelope(aad: String, plain: ByteArray, key: ByteArray): ByteArray =
        ByteArrayOutputStream().also { b ->
            DataOutputStream(b).use { it.writeUTF(ArmSync.myId); it.write(ArmSync.seal(key, "$aad|${ArmSync.myId}", plain)) }
        }.toByteArray()

    // ================================================================= phone side

    /** Pick the episode the Watch button would continue with, then cast it. */
    fun castAnime(ctx: Context, animeId: Long, onStarted: () -> Unit) {
        scope.launch {
            val eps = runCatching { Injekt.get<GetEpisodesByAnimeId>().await(animeId) }.getOrDefault(emptyList())
            if (eps.isEmpty()) { toast(ctx, "Open the title once on this phone first"); return@launch }
            val hist = runCatching {
                Injekt.get<GetAnimeHistory>().await(animeId).associate { it.episodeId to (it.seenAt?.time ?: 0L) }
            }.getOrDefault(emptyMap())
            val sorted = eps.sortedBy { it.episodeNumber }
            val inProgress = sorted.filter { !it.seen && it.lastSecondSeen > 0 }.maxByOrNull { hist[it.id] ?: 0L }
            val lastSeen = sorted.filter { it.seen }.maxByOrNull { hist[it.id] ?: 0L }
            val afterLast = lastSeen?.let { l -> sorted.firstOrNull { !it.seen && it.episodeNumber > l.episodeNumber } }
            val ep = inProgress ?: afterLast ?: sorted.firstOrNull { !it.seen } ?: sorted.first()
            cast(ctx, animeId, ep.id, onStarted)
        }
    }

    fun castEpisode(ctx: Context, animeId: Long, episodeId: Long, onStarted: () -> Unit) {
        scope.launch { cast(ctx, animeId, episodeId, onStarted) }
    }

    private suspend fun cast(ctx: Context, animeId: Long, episodeId: Long, onStarted: () -> Unit) {
        val dev = available.value
        if (dev == null) { toast(ctx, "Open Armoviez on the projector"); return }
        val p = ArmSync.peerOf(dev.id) ?: run { toast(ctx, "Pair the projector first (More → Sync devices)"); return }
        try {
            val anime = Injekt.get<AnimeRepository>().getAnimeById(animeId)
            val ep = Injekt.get<GetEpisodesByAnimeId>().await(animeId).firstOrNull { it.id == episodeId }
                ?: error("Episode not found")
            val srcName = Injekt.get<AnimeSourceManager>().getOrStub(anime.source).name
            val backup = runCatching {
                AnimeBackupCreator()(
                    listOf(anime),
                    BackupOptions(categories = false, tracking = false, appSettings = false, extensionStores = false, customButton = false, sourceSettings = false),
                )
            }.getOrDefault(emptyList())
            val req = ArmCastRequest(
                source = anime.source,
                animeUrl = anime.url,
                episodeUrl = ep.url,
                position = if (ep.seen) 0L else ep.lastSecondSeen,
                sourceName = srcName,
                time = System.currentTimeMillis(),
                anime = backup,
            )
            val (st, data) = try {
                ArmSync.call(dev, ArmSync.T_CAST, envelope("cast", encodeReq(req), p.key), 60_000)
            } catch (_: Exception) {
                toast(ctx, "Open Armoviez on the projector"); return
            }
            when (st) {
                ArmSync.S_OK -> {
                    _session.value = dev
                    withContext(Dispatchers.Main) { onStarted() }
                }
                S_NO_SOURCE -> toast(ctx, "Install ${String(data).ifBlank { srcName }} on the projector first")
                S_NO_EPISODE -> toast(ctx, "The projector couldn't find this episode")
                ArmSync.S_UNKNOWN -> toast(ctx, "${dev.name} doesn't know this phone any more. Pair again in More → Sync devices")
                else -> toast(ctx, "Projector: " + String(data).ifBlank { "couldn't start playback (check both clocks)" })
            }
        } catch (e: Exception) {
            toast(ctx, "Play on projector failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Send one remote command ("status", "toggle", "seek" (v = seconds, relative), "seekto" (v = seconds),
     * "next", "vol+", "vol-", "sub", "stop"). Returns the projector's state, or null if it can't be reached.
     */
    suspend fun control(cmd: String, v: Long = 0L): ArmCastStatus? = withContext(Dispatchers.IO) {
        val s = _session.value ?: return@withContext null
        val dev = ArmSync.devices.value[s.id] ?: s
        val p = ArmSync.peerOf(dev.id) ?: return@withContext null
        val body = JSONObject().put("c", cmd).put("v", v).put("t", System.currentTimeMillis()).toString().toByteArray()
        val (st, data) = runCatching { ArmSync.call(dev, ArmSync.T_CTRL, envelope("ctrl", body, p.key), 8_000) }.getOrNull()
            ?: return@withContext null
        if (st != ArmSync.S_OK) return@withContext null
        if (dev != s) _session.value = dev
        val o = runCatching { JSONObject(String(data)) }.getOrNull() ?: return@withContext null
        ArmCastStatus(
            playing = o.optBoolean("on"),
            title = o.optString("ti"),
            episode = o.optString("ep"),
            pos = o.optDouble("p", 0.0).toFloat(),
            duration = o.optDouble("d", 0.0).toFloat(),
            paused = o.optBoolean("pa"),
            loading = o.optBoolean("ld"),
            subs = o.optBoolean("sub"),
            hasNext = o.optBoolean("nx"),
            volume = o.optInt("v"),
            maxVolume = o.optInt("vm"),
        )
    }

    // ================================================================= projector side

    /** Called by the ArmSync socket server for T_CAST / T_CTRL. Returns (status, reply body). */
    suspend fun handle(ctx: Context, type: Int, body: ByteArray): Pair<Int, ByteArray> {
        val din = DataInputStream(ByteArrayInputStream(body))
        val id = din.readUTF()
        val p = ArmSync.peerOf(id) ?: return ArmSync.S_UNKNOWN to ByteArray(0)
        val box = din.readBytes()
        return when (type) {
            ArmSync.T_CAST -> {
                val req = try { decodeReq(ArmSync.open(p.key, "cast|$id", box)) } catch (_: Exception) {
                    return ArmSync.S_UNKNOWN to ByteArray(0)
                }
                if (kotlin.math.abs(req.time - System.currentTimeMillis()) > 6 * 3600_000L) {
                    return ArmSync.S_ERROR to "clocks differ by more than 6 hours".toByteArray()
                }
                startPlayback(ctx, req, p.name)
            }
            ArmSync.T_CTRL -> {
                val o = try { JSONObject(String(ArmSync.open(p.key, "ctrl|$id", box))) } catch (_: Exception) {
                    return ArmSync.S_UNKNOWN to ByteArray(0)
                }
                if (kotlin.math.abs(o.optLong("t") - System.currentTimeMillis()) > 6 * 3600_000L) {
                    return ArmSync.S_ERROR to ByteArray(0)
                }
                ArmSync.S_OK to control(ctx, o.optString("c"), o.optLong("v")).toString().toByteArray()
            }
            else -> ArmSync.S_ERROR to ByteArray(0)
        }
    }

    private suspend fun startPlayback(ctx: Context, req: ArmCastRequest, from: String): Pair<Int, ByteArray> {
        val sources = Injekt.get<AnimeSourceManager>()
        if (sources.get(req.source) == null) {
            return S_NO_SOURCE to req.sourceName.ifBlank { "this source" }.toByteArray()
        }
        val getByUrl = Injekt.get<GetAnimeByUrlAndSourceId>()
        val getEps = Injekt.get<GetEpisodesByAnimeId>()
        try {
            var local = getByUrl.await(req.animeUrl, req.source)
            val ba = req.anime.firstOrNull()
            if (ba != null) {
                ba.categories = emptyList(); ba.tracking = emptyList(); ba.id = null
            }
            if (local == null) {
                // same as sync: create the entry from the phone's backup of it
                if (ba == null) return S_NO_EPISODE to ByteArray(0)
                ba.parentId = null
                AnimeRestorer().restore(ba, emptyList(), emptyList())
                local = getByUrl.await(req.animeUrl, req.source) ?: return S_NO_EPISODE to ByteArray(0)
            }
            var ep = getEps.await(local.id).firstOrNull { it.url == req.episodeUrl }
            if (ep == null && ba != null) {
                val have = getEps.await(local.id).mapTo(HashSet()) { it.url }
                val missing = ba.episodes.filter { it.url !in have }
                if (missing.isNotEmpty()) {
                    val urls = missing.mapTo(HashSet()) { it.url }
                    ba.episodes = missing
                    ba.history = ba.history.filter { it.url in urls }
                    ba.favorite = local.favorite || ba.favorite
                    ba.parentId = local.parentId
                    AnimeRestorer().restore(ba, emptyList(), emptyList())
                }
                ep = getEps.await(local.id).firstOrNull { it.url == req.episodeUrl }
            }
            if (ep == null) return S_NO_EPISODE to ByteArray(0)
            // start where the phone is (the player resumes from last_second_seen)
            val pos = req.position.coerceAtLeast(0L)
            Injekt.get<AnimeDatabaseHandler>().await {
                episodesQueries.update(
                    animeId = null, url = null, name = null, scanlator = null, summary = null, previewUrl = null,
                    seen = if (pos > 0L) false else null, bookmark = null, fillermark = null,
                    lastSecondSeen = pos, totalSeconds = null,
                    episodeNumber = null, sourceOrder = null, dateFetch = null, dateUpload = null,
                    episodeId = ep.id, version = null, isSyncing = 0, memo = null,
                )
            }
            val animeId = local.id
            val epId = ep.id
            withContext(Dispatchers.Main) {
                val i = PlayerActivity.newIntent(ctx, animeId, epId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                Toast.makeText(ctx, "Playing from $from", Toast.LENGTH_SHORT).show()
            }
            return ArmSync.S_OK to ByteArray(0)
        } catch (e: Exception) {
            return ArmSync.S_ERROR to (e.message ?: e.javaClass.simpleName).take(200).toByteArray()
        }
    }

    private suspend fun control(ctx: Context, cmd: String, v: Long): JSONObject = withContext(Dispatchers.Main) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (cmd) {
            "vol+" -> runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
            "vol-" -> runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
        }
        val a = player?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        val o = if (a != null) {
            runCatching { a.armCast(cmd, v) }.getOrElse { JSONObject().put("on", true) }
        } else {
            JSONObject().put("on", false)
        }
        o.put("v", am.getStreamVolume(AudioManager.STREAM_MUSIC)).put("vm", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }
}
