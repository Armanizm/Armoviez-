package eu.kanade.tachiyomi.util

import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Armoviez: Discover watchlist, watched marks and player night mode. */
object UserLists {
    private val store by lazy { Injekt.get<PreferenceStore>() }
    val watchlist by lazy { store.getStringSet("armoviez_watchlist", emptySet()) }
    val watched by lazy { store.getStringSet("armoviez_watched", emptySet()) }
    val night by lazy { store.getBoolean("armoviez_night", false) }
    val subScale by lazy { store.getFloat("armoviez_subscale", 1.0f) }

    fun toggle(p: tachiyomi.core.common.preference.Preference<Set<String>>, id: String) {
        val cur = p.get()
        p.set(if (id in cur) cur - id else cur + id)
    }

    const val NIGHT_FILTER = "@armnight:lavfi=[dynaudnorm=f=200:g=15:p=0.95:m=12]"
}
