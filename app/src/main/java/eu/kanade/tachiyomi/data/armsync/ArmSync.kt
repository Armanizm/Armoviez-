package eu.kanade.tachiyomi.data.armsync

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import eu.kanade.domain.entries.anime.interactor.UpdateAnime
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.AnimeBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupAnime
import eu.kanade.tachiyomi.data.backup.restore.restorers.AnimeRestorer
import eu.kanade.tachiyomi.util.UserLists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume

/** What one device sends the other in a sync (protobuf, gzipped, AES-GCM encrypted). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
class ArmSyncPayload(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val name: String,
    @ProtoNumber(3) val time: Long,
    @ProtoNumber(4) val watchlist: List<String> = emptyList(),
    @ProtoNumber(5) val watched: List<String> = emptyList(),
    @ProtoNumber(6) val anime: List<BackupAnime> = emptyList(),
)

data class ArmPeer(
    val id: String,
    val name: String,
    val key: ByteArray,
    val last: Long,
    val baseWatchlist: Set<String>,
    val baseWatched: Set<String>,
)

data class ArmDevice(val id: String, val name: String, val host: InetAddress, val port: Int)

data class ArmPairRequest(val fromId: String, val fromName: String, val code: String, val expires: Long, var attempts: Int = 0)

/**
 * Armoviez: phone <-> projector sync over the local Wi-Fi.
 * Each running app advertises `_armoviez._tcp` with NSD and answers on a tiny socket server
 * while it is in the foreground. Paired devices share a random 32-byte key; every sync
 * message is AES-GCM encrypted with it, so unpaired devices are rejected.
 */
@SuppressLint("StaticFieldLeak")
object ArmSync {
    private const val TYPE = "_armoviez._tcp."
    private const val MAGIC = 0x41524D5A // "ARMZ"
    private const val T_HELLO = 1
    private const val T_PAIR_START = 2
    private const val T_PAIR_FINISH = 3
    private const val T_SYNC = 4
    const val T_CAST = 5
    const val T_CTRL = 6

    const val S_OK = 0
    const val S_ERROR = 1
    const val S_NEED_SCREEN = 2
    const val S_BAD_CODE = 3
    const val S_UNKNOWN = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rnd = SecureRandom()
    private val mutex = Mutex()
    private lateinit var app: Context

    private val store by lazy { Injekt.get<PreferenceStore>() }
    private val idPref by lazy { store.getString(Preference.appStateKey("armoviez_sync_id"), "") }
    private val peersPref by lazy { store.getString(Preference.appStateKey("armoviez_sync_peers"), "[]") }
    val lastSync by lazy { store.getLong(Preference.appStateKey("armoviez_sync_last"), 0L) }

    private val _devices = MutableStateFlow<Map<String, ArmDevice>>(emptyMap())
    val devices: StateFlow<Map<String, ArmDevice>> = _devices
    private val _peers = MutableStateFlow<List<ArmPeer>>(emptyList())
    val peers: StateFlow<List<ArmPeer>> = _peers
    private val _incoming = MutableStateFlow<ArmPairRequest?>(null)
    val incoming: StateFlow<ArmPairRequest?> = _incoming
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    @Volatile var screenOpen = false
    @Volatile private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private var resolveQueue: Channel<NsdServiceInfo>? = null
    private val nameToId = HashMap<String, String>()
    private var lastAuto = 0L

    val myId: String
        get() {
            var v = idPref.get()
            if (v.isBlank()) { v = UUID.randomUUID().toString(); idPref.set(v) }
            return v
        }

    val myName: String
        get() = runCatching { Settings.Global.getString(app.contentResolver, "device_name") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: (Build.MODEL ?: "Android")

    // ---------------------------------------------------------------- lifecycle

    /** App came to the foreground: start the server, advertise, discover, maybe auto-sync. */
    fun onForeground(ctx: Context) {
        app = ctx.applicationContext
        scope.launch {
            runCatching { loadPeers() }
            runCatching { startServer() }
            runCatching { startNsd() }
            val now = System.currentTimeMillis()
            if (_peers.value.isNotEmpty() && now - lastAuto > 60_000) {
                lastAuto = now
                autoSync()
            }
        }
    }

    fun onBackground() {
        scope.launch { runCatching { stopNsd() }; runCatching { stopServer() } }
    }

    /** Re-run discovery (Sync screen opened or refreshed). */
    fun refreshDiscovery() {
        scope.launch {
            runCatching { stopDiscovery() }
            _devices.value = emptyMap()
            delay(300)
            runCatching { startDiscovery() }
        }
    }

    private suspend fun autoSync() {
        val found = withTimeoutOrNull(5_000) {
            devices.first { m -> m.values.any { d -> _peers.value.any { it.id == d.id } } }
        } ?: return
        val dev = found.values.first { d -> _peers.value.any { it.id == d.id } }
        val r = runCatching { syncWith(dev) }.getOrNull() ?: return
        if (r > 0) toast("Synced with ${dev.name}")
    }

    private fun toast(msg: String) {
        scope.launch(Dispatchers.Main) { runCatching { Toast.makeText(app, msg, Toast.LENGTH_SHORT).show() } }
    }

    // ---------------------------------------------------------------- peers

    private fun loadPeers() {
        val a = runCatching { JSONArray(peersPref.get()) }.getOrDefault(JSONArray())
        _peers.value = List(a.length()) { i ->
            val o = a.getJSONObject(i)
            ArmPeer(
                id = o.getString("id"),
                name = o.optString("n", "Device"),
                key = android.util.Base64.decode(o.getString("k"), android.util.Base64.NO_WRAP),
                last = o.optLong("t", 0L),
                baseWatchlist = o.optJSONArray("bw").toSet(),
                baseWatched = o.optJSONArray("bs").toSet(),
            )
        }
    }

    private fun JSONArray?.toSet(): Set<String> = if (this == null) emptySet() else (0 until length()).mapTo(HashSet()) { getString(it) }

    private fun savePeers(list: List<ArmPeer>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(
                JSONObject()
                    .put("id", p.id).put("n", p.name)
                    .put("k", android.util.Base64.encodeToString(p.key, android.util.Base64.NO_WRAP))
                    .put("t", p.last)
                    .put("bw", JSONArray(p.baseWatchlist.toList()))
                    .put("bs", JSONArray(p.baseWatched.toList())),
            )
        }
        peersPref.set(a.toString())
        _peers.value = list
    }

    @Synchronized
    private fun upsertPeer(p: ArmPeer) = savePeers(_peers.value.filter { it.id != p.id } + p)

    fun cancelIncoming() { _incoming.value = null }

    fun unpair(id: String) = synchronized(this) { savePeers(_peers.value.filter { it.id != id }) }

    private fun peer(id: String) = _peers.value.firstOrNull { it.id == id }

    internal fun peerOf(id: String): ArmPeer? {
        if (_peers.value.isEmpty()) runCatching { loadPeers() }
        return peer(id)
    }

    internal fun call(dev: ArmDevice, type: Int, body: ByteArray, timeoutMs: Int): Pair<Int, ByteArray> =
        request(dev, type, body, timeoutMs)

    // ---------------------------------------------------------------- crypto

    private fun sha256(vararg parts: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(parts.joinToString("|").toByteArray())

    private fun hmac(key: ByteArray, msg: String): String {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(msg.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    internal fun seal(key: ByteArray, aad: String, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad.toByteArray())
        return iv + c.doFinal(plain)
    }

    internal fun open(key: ByteArray, aad: String, box: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, box, 0, 12))
        c.updateAAD(aad.toByteArray())
        return c.doFinal(box, 12, box.size - 12)
    }

    private fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    // ---------------------------------------------------------------- wire format

    private fun request(dev: ArmDevice, type: Int, body: ByteArray, timeoutMs: Int = 120_000): Pair<Int, ByteArray> {
        Socket().use { s ->
            s.connect(InetSocketAddress(dev.host, dev.port), 4_000)
            s.soTimeout = timeoutMs
            val out = DataOutputStream(s.getOutputStream().buffered())
            out.writeInt(MAGIC); out.writeByte(type); out.writeInt(body.size); out.write(body); out.flush()
            val inp = DataInputStream(s.getInputStream().buffered())
            val st = inp.readUnsignedByte()
            val n = inp.readInt()
            require(n in 0..(64 shl 20))
            val data = ByteArray(n); inp.readFully(data)
            return st to data
        }
    }

    @Synchronized
    private fun startServer() {
        if (server != null) return
        val ss = ServerSocket(0)
        server = ss
        Thread({
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                scope.launch { runCatching { handle(s) }; runCatching { s.close() } }
            }
        }, "ArmSyncServer").apply { isDaemon = true }.start()
    }

    @Synchronized
    private fun stopServer() {
        runCatching { server?.close() }
        server = null
    }

    private suspend fun handle(s: Socket) {
        s.soTimeout = 30_000
        val inp = DataInputStream(s.getInputStream().buffered())
        val out = DataOutputStream(s.getOutputStream().buffered())
        fun reply(st: Int, data: ByteArray = ByteArray(0)) {
            out.writeByte(st); out.writeInt(data.size); out.write(data); out.flush()
        }
        if (inp.readInt() != MAGIC) return
        val type = inp.readUnsignedByte()
        val n = inp.readInt()
        if (n !in 0..(64 shl 20)) return
        val body = ByteArray(n); inp.readFully(body)
        val me = JSONObject().put("id", myId).put("n", myName)
        when (type) {
            T_HELLO -> reply(S_OK, me.toString().toByteArray())
            T_PAIR_START -> {
                if (!screenOpen) return reply(S_NEED_SCREEN)
                val o = JSONObject(String(body))
                val code = "%04d".format(rnd.nextInt(10_000))
                _incoming.value = ArmPairRequest(o.getString("id"), o.optString("n", "Device"), code, System.currentTimeMillis() + 180_000)
                reply(S_OK, me.toString().toByteArray())
            }
            T_PAIR_FINISH -> {
                val o = JSONObject(String(body))
                val req = _incoming.value
                val id = o.getString("id")
                if (req == null || req.fromId != id || System.currentTimeMillis() > req.expires || req.attempts >= 5) {
                    return reply(S_BAD_CODE)
                }
                val salt = o.getString("salt")
                if (hmac(req.code.toByteArray(), "armoviez-pair|$id|$salt") != o.getString("proof")) {
                    req.attempts++
                    if (req.attempts >= 5) _incoming.value = null
                    return reply(S_BAD_CODE)
                }
                val secret = ByteArray(32).also { rnd.nextBytes(it) }
                val wrap = seal(sha256("armoviez", req.code, salt, id), "pair", secret)
                upsertPeer(ArmPeer(id, o.optString("n", req.fromName), secret, 0L, emptySet(), emptySet()))
                _incoming.value = null
                toast("Paired with ${o.optString("n", req.fromName)}")
                reply(S_OK, me.put("w", android.util.Base64.encodeToString(wrap, android.util.Base64.NO_WRAP)).toString().toByteArray())
            }
            T_SYNC -> {
                val din = DataInputStream(ByteArrayInputStream(body))
                val id = din.readUTF()
                val p = peer(id) ?: return reply(S_UNKNOWN)
                val box = din.readBytes()
                val remote = try { decode(open(p.key, "sync|$id", box)) } catch (_: Exception) { return reply(S_UNKNOWN) }
                if (kotlin.math.abs(remote.time - System.currentTimeMillis()) > 6 * 3600_000L) return reply(S_ERROR)
                val (mine, changes) = mutex.withLock {
                    val m = buildPayload()
                    m to merge(p, remote)
                }
                reply(S_OK, seal(p.key, "sync|$myId", encode(mine)))
                if (changes > 0) toast("Synced with ${p.name}")
            }
            T_CAST, T_CTRL -> {
                val (st, d) = ArmCast.handle(app, type, body)
                reply(st, d)
            }
            else -> reply(S_ERROR)
        }
    }

    // ---------------------------------------------------------------- client actions

    /** Ask [dev] to show a code. Returns S_OK when the code is on its screen. */
    suspend fun pairStart(dev: ArmDevice): Int = withContext(Dispatchers.IO) {
        runCatching {
            request(dev, T_PAIR_START, JSONObject().put("id", myId).put("n", myName).toString().toByteArray(), 15_000).first
        }.getOrDefault(S_ERROR)
    }

    suspend fun pairFinish(dev: ArmDevice, code: String): Int = withContext(Dispatchers.IO) {
        runCatching {
            val salt = ByteArray(16).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val proof = hmac(code.toByteArray(), "armoviez-pair|$myId|$salt")
            val (st, data) = request(
                dev, T_PAIR_FINISH,
                JSONObject().put("id", myId).put("n", myName).put("salt", salt).put("proof", proof).toString().toByteArray(),
                15_000,
            )
            if (st != S_OK) return@runCatching st
            val o = JSONObject(String(data))
            val wrap = android.util.Base64.decode(o.getString("w"), android.util.Base64.NO_WRAP)
            val secret = open(sha256("armoviez", code, salt, myId), "pair", wrap)
            upsertPeer(ArmPeer(o.getString("id"), o.optString("n", dev.name), secret, 0L, emptySet(), emptySet()))
            S_OK
        }.getOrDefault(S_ERROR)
    }

    /** Two-way sync with one paired device. Returns how many things changed here, or throws. */
    suspend fun syncWith(dev: ArmDevice): Int = withContext(Dispatchers.IO) {
        val p = peer(dev.id) ?: error("Not paired")
        _busy.value = true
        try {
            val mine = mutex.withLock { buildPayload() }
            val din = ByteArrayOutputStream().also { b ->
                DataOutputStream(b).use { it.writeUTF(myId); it.write(seal(p.key, "sync|$myId", encode(mine))) }
            }.toByteArray()
            val (st, data) = request(dev, T_SYNC, din)
            when (st) {
                S_OK -> Unit
                S_UNKNOWN -> error("${dev.name} doesn't know this device any more. Unpair and pair again.")
                else -> error("${dev.name} refused the sync (check both clocks)")
            }
            val remote = decode(open(p.key, "sync|${dev.id}", data))
            val changes = mutex.withLock { merge(peer(dev.id) ?: p, remote) }
            _status.value = if (changes > 0) "Synced with ${dev.name}: $changes changes" else "Synced with ${dev.name}: already up to date"
            changes
        } catch (e: Exception) {
            _status.value = "Sync with ${dev.name} failed: ${e.message ?: e.javaClass.simpleName}"
            throw e
        } finally {
            _busy.value = false
        }
    }

    /** Sync with every paired device that is online. */
    suspend fun syncAll(): String {
        val online = _devices.value.values.filter { d -> _peers.value.any { it.id == d.id } }
        if (online.isEmpty()) {
            _status.value = "No paired device found on this Wi-Fi. Open Armoviez on the other device."
            return _status.value
        }
        var total = 0
        for (d in online) total += runCatching { syncWith(d) }.getOrDefault(0)
        if (online.size > 1) _status.value = "Synced with ${online.size} devices: $total changes"
        return _status.value
    }

    // ---------------------------------------------------------------- payload + merge

    @OptIn(ExperimentalSerializationApi::class)
    private fun encode(p: ArmSyncPayload): ByteArray = gzip(ProtoBuf.encodeToByteArray(ArmSyncPayload.serializer(), p))

    @OptIn(ExperimentalSerializationApi::class)
    private fun decode(b: ByteArray): ArmSyncPayload = ProtoBuf.decodeFromByteArray(ArmSyncPayload.serializer(), gunzip(b))

    /** Library entries + anything with watch history, with episodes and history. */
    private suspend fun buildPayload(): ArmSyncPayload {
        val repo = Injekt.get<AnimeRepository>()
        val fav = repo.getAnimeFavorites()
        val histIds = runCatching {
            Injekt.get<GetAnimeHistory>().subscribe("").first().map { it.animeId }.toSet()
        }.getOrDefault(emptySet())
        val ids = fav.map { it.id }.toHashSet()
        val extra = histIds.filter { it !in ids }.mapNotNull { runCatching { repo.getAnimeById(it) }.getOrNull() }
        val animes = AnimeBackupCreator()(
            fav + extra,
            BackupOptions(categories = false, tracking = false, appSettings = false, extensionStores = false, customButton = false, sourceSettings = false),
        )
        return ArmSyncPayload(
            id = myId,
            name = myName,
            time = System.currentTimeMillis(),
            watchlist = UserLists.watchlist.get().toList(),
            watched = UserLists.watched.get().toList(),
            anime = animes,
        )
    }

    /** three-way merge: keep what both have, plus what either side added since the last sync */
    private fun merge3(l: Set<String>, r: Set<String>, base: Set<String>): Set<String> =
        (l intersect r) + (l - base) + (r - base)

    private suspend fun merge(p: ArmPeer, remote: ArmSyncPayload): Int {
        var changes = 0
        // Discover watchlist + watched marks
        val lw = UserLists.watchlist.get(); val ls = UserLists.watched.get()
        val nw = merge3(lw, remote.watchlist.toSet(), p.baseWatchlist)
        val ns = merge3(ls, remote.watched.toSet(), p.baseWatched)
        if (nw != lw) { changes += (nw - lw).size + (lw - nw).size; UserLists.watchlist.set(nw) }
        if (ns != ls) { changes += (ns - ls).size + (ls - ns).size; UserLists.watched.set(ns) }

        // Library, episodes, playback progress, history
        changes += runCatching { mergeAnime(remote.anime) }.getOrDefault(0)

        val now = System.currentTimeMillis()
        upsertPeer(p.copy(name = remote.name, last = now, baseWatchlist = nw, baseWatched = ns))
        lastSync.set(now)
        if (changes > 0) runCatching { eu.kanade.tachiyomi.util.TvWatchNext.syncLater(app, 1500) }
        return changes
    }

    private suspend fun mergeAnime(list: List<BackupAnime>): Int {
        val handler = Injekt.get<AnimeDatabaseHandler>()
        val getByUrl = Injekt.get<GetAnimeByUrlAndSourceId>()
        val getEps = Injekt.get<GetEpisodesByAnimeId>()
        val getHist = Injekt.get<GetAnimeHistory>()
        val updateAnime = Injekt.get<UpdateAnime>()
        val sources = Injekt.get<AnimeSourceManager>()
        var changes = 0
        for (ba in list) {
            try {
                ba.categories = emptyList(); ba.tracking = emptyList(); ba.id = null
                val local = getByUrl.await(ba.url, ba.source)
                if (local == null) {
                    // only for sources this device has (others come along on a later sync)
                    if (sources.get(ba.source) == null) continue
                    if (!ba.favorite && ba.history.isEmpty()) continue
                    ba.parentId = null
                    AnimeRestorer().restore(ba, emptyList(), emptyList())
                    changes++
                    continue
                }
                if (ba.favorite && !local.favorite) {
                    updateAnime.awaitUpdateFavorite(local.id, true)
                    changes++
                }
                val lEps = getEps.await(local.id)
                val lByUrl = lEps.associateBy { it.url }
                val lHist = getHist.await(local.id).associate { it.episodeId to (it.seenAt?.time ?: 0L) }
                val rHist = ba.history.associate { it.url to it.lastRead }
                val allEps = ba.episodes

                // episodes the other side has but this side has not fetched yet: add them if watched there
                val missing = ba.episodes.filter { it.url !in lByUrl && (it.seen || it.lastSecondSeen > 0 || (rHist[it.url] ?: 0L) > 0) }
                if (missing.isNotEmpty()) {
                    val urls = missing.map { it.url }.toSet()
                    ba.episodes = missing
                    ba.history = ba.history.filter { it.url in urls }
                    ba.favorite = local.favorite || ba.favorite
                    ba.parentId = local.parentId
                    AnimeRestorer().restore(ba, emptyList(), emptyList())
                    changes += missing.size
                }

                // ba.episodes may have been narrowed to the missing ones above: walk the full remote list
                for (re in allEps) {
                    val le = lByUrl[re.url] ?: continue
                    val rT = rHist[re.url] ?: 0L
                    val lT = lHist[le.id] ?: 0L
                    var seen = le.seen
                    var last = le.lastSecondSeen
                    var total = le.totalSeconds
                    var hist: Long? = null
                    if (rT > lT) {
                        // watched more recently on the other device: take its state
                        seen = re.seen; last = re.lastSecondSeen
                        if (re.totalSeconds > 0) total = re.totalSeconds
                        hist = rT
                    } else if (rT == lT) {
                        seen = le.seen || re.seen
                        if (last == 0L && re.lastSecondSeen > 0) { last = re.lastSecondSeen; if (re.totalSeconds > 0) total = re.totalSeconds }
                    }
                    if (seen != le.seen || last != le.lastSecondSeen || total != le.totalSeconds) {
                        handler.await {
                            episodesQueries.update(
                                animeId = null, url = null, name = null, scanlator = null, summary = null, previewUrl = null,
                                seen = seen, bookmark = null, fillermark = null,
                                lastSecondSeen = last, totalSeconds = total,
                                episodeNumber = null, sourceOrder = null, dateFetch = null, dateUpload = null,
                                episodeId = le.id, version = null, isSyncing = 0, memo = null,
                            )
                        }
                        changes++
                    }
                    val h = hist
                    if (h != null) {
                        handler.await { animehistoryQueries.upsert(le.id, Date(h)) }
                    }
                }
            } catch (_: Exception) {
                // skip this title quietly
            }
        }
        return changes
    }

    // ---------------------------------------------------------------- NSD

    @Synchronized
    private fun startNsd() {
        val m = nsd ?: (app.getSystemService(Context.NSD_SERVICE) as NsdManager).also { nsd = it }
        val port = server?.localPort ?: return
        if (regListener == null) {
            val info = NsdServiceInfo().apply {
                serviceName = "Armoviez " + myName.take(30)
                serviceType = TYPE
                setPort(port)
                runCatching { setAttribute("id", myId) }
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(s: NsdServiceInfo) {}
                override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) { regListener = null }
                override fun onServiceUnregistered(s: NsdServiceInfo) {}
                override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
            }
            regListener = l
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        }
        startDiscovery()
    }

    @Synchronized
    private fun startDiscovery() {
        val m = nsd ?: return
        if (discListener != null) return
        val q = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        resolveQueue = q
        scope.launch {
            for (info in q) runCatching { resolve(m, info) }
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { discListener = null }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) { q.trySend(s) }
            override fun onServiceLost(s: NsdServiceInfo) {
                val id = synchronized(nameToId) { nameToId.remove(s.serviceName) } ?: return
                _devices.value = _devices.value - id
            }
        }
        discListener = l
        m.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(m: NsdManager, info: NsdServiceInfo) {
        val r = withTimeoutOrNull(6_000) {
            suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                try {
                    m.resolveService(
                        info,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(s: NsdServiceInfo, e: Int) { if (cont.isActive) cont.resume(null) }
                            override fun onServiceResolved(s: NsdServiceInfo) { if (cont.isActive) cont.resume(s) }
                        },
                    )
                } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
            }
        } ?: return
        val host = r.host ?: return
        val attrId = runCatching { r.attributes["id"]?.let { String(it) } }.getOrNull()
        if (attrId == myId) return
        // ask the device itself who it is (also checks it is reachable)
        val dev0 = ArmDevice(attrId ?: "", r.serviceName, host, r.port)
        val hello = runCatching { request(dev0, T_HELLO, ByteArray(0), 4_000) }.getOrNull() ?: return
        if (hello.first != S_OK) return
        val o = JSONObject(String(hello.second))
        val id = o.getString("id")
        if (id == myId) return
        synchronized(nameToId) { nameToId[info.serviceName] = id }
        _devices.value = _devices.value + (id to ArmDevice(id, o.optString("n", r.serviceName), host, r.port))
    }

    @Synchronized
    private fun stopDiscovery() {
        discListener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        discListener = null
        resolveQueue?.close(); resolveQueue = null
    }

    @Synchronized
    private fun stopNsd() {
        stopDiscovery()
        regListener?.let { l -> runCatching { nsd?.unregisterService(l) } }
        regListener = null
        _devices.value = emptyMap()
    }
}
