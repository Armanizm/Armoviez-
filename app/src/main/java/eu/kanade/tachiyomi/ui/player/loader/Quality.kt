package eu.kanade.tachiyomi.ui.player.loader

import android.content.Context
import android.net.ConnectivityManager
import eu.kanade.tachiyomi.animesource.model.Video
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object QualityPref {
    /** 0 = auto by connection speed, 1 = highest, 2 = 1080p, 3 = 720p, 4 = 480p */
    val pref by lazy { Injekt.get<PreferenceStore>().getInt("armoviez_quality", 0) }
    val labels = listOf("Auto (connection speed)", "Highest", "1080p", "720p", "480p")
    val labelsFa = listOf("خودکار (بر اساس سرعت اینترنت)", "بالاترین", "1080p", "720p", "480p")

    fun res(v: Video): Int? = v.resolution ?: Regex("""(\d{3,4})[pP]""").find(v.videoTitle)?.groupValues?.get(1)?.toIntOrNull()
        ?: when {
            v.videoTitle.contains("4k", true) -> 2160
            v.videoTitle.contains("FHD", true) -> 1080
            v.videoTitle.contains("HD", false) -> 720
            else -> null
        }

    fun cap(): Int = when (runCatching { pref.get() }.getOrDefault(0)) {
        1 -> Int.MAX_VALUE
        2 -> 1080
        3 -> 720
        4 -> 480
        else -> {
            val kbps = runCatching {
                val cm = Injekt.get<android.app.Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.getNetworkCapabilities(cm.activeNetwork)?.linkDownstreamBandwidthKbps ?: 0
            }.getOrDefault(0)
            when {
                kbps <= 0 -> 1080
                kbps >= 15_000 -> 1080
                kbps >= 6_000 -> 720
                else -> 480
            }
        }
    }

    /** Pick (listIndex, videoIndex) among candidates with known resolutions; null when none have one. */
    fun pick(candidates: List<Triple<Int, Int, Video>>): Pair<Int, Int>? {
        val known = candidates.mapNotNull { c -> res(c.third)?.let { c to it } }
        if (known.isEmpty()) return null
        val cap = cap()
        val under = known.filter { it.second <= cap }
        val chosen = if (under.isNotEmpty()) {
            val top = under.maxOf { it.second }
            under.filter { it.second == top }.let { s -> s.firstOrNull { it.first.third.preferred } ?: s.first() }
        } else {
            val low = known.minOf { it.second }
            known.first { it.second == low }
        }
        return chosen.first.first to chosen.first.second
    }
}
