package eu.kanade.tachiyomi.util

import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Armoviez: kids profile. maxAge is 0 (All), 7 or 12, matching the unified Discover age ratings. */
object KidsPref {
    private val store by lazy { Injekt.get<PreferenceStore>() }
    val on by lazy { store.getBoolean("armoviez_kids", false) }
    val maxAge by lazy { store.getInt("armoviez_kids_age", 7) }
    val active: Boolean get() = runCatching { on.get() }.getOrDefault(false)

    fun label(age: Int) = if (age == 0) "All ages" else "$age+"

    /** Unrated titles are hidden in kids mode. */
    fun ok(cert: String?): Boolean {
        if (!active) return true
        val c = cert?.toIntOrNull() ?: return false
        return c <= maxAge.get()
    }
}
