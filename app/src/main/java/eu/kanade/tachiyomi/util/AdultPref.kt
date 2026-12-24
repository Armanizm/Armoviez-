package eu.kanade.tachiyomi.util

import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object AdultPref {
    val pref by lazy { Injekt.get<PreferenceStore>().getBoolean("armoviez_adult", true) }
    val enabled: Boolean get() = runCatching { pref.get() && !KidsPref.active }.getOrDefault(true)
    val adultGenres = setOf("Adult", "Erotic")
}
