package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.os.Build
import eu.kanade.tachiyomi.BuildConfig
import org.json.JSONObject
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.HttpURLConnection
import java.net.URL

/** Armoviez: checks Arman's GitHub repo (version.json) instead of Aniyomi releases. */
class AppUpdateChecker {

    suspend fun checkForUpdate(context: Context, forceCheck: Boolean = false): GetApplicationRelease.Result {
        return withIOContext {
            val last = Injekt.get<PreferenceStore>().getLong(Preference.appStateKey("armoviez_update_check"), 0L)
            val now = System.currentTimeMillis()
            if (!forceCheck && now - last.get() < 24L * 60 * 60 * 1000) {
                return@withIOContext GetApplicationRelease.Result.NoNewUpdate
            }
            val c = URL("$BASE_URL/version.json?t=$now").openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.useCaches = false
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            last.set(now)
            if (json.optInt("versionCode", 0) > BuildConfig.VERSION_CODE) {
                GetApplicationRelease.Result.NewUpdate(
                    Release(
                        version = "Armoviez " + json.optString("versionName"),
                        info = json.optString("notes"),
                        releaseLink = RELEASE_URL,
                        downloadLink = "$BASE_URL/apk/Armoviez-${abi(context)}.apk",
                    ),
                )
            } else {
                GetApplicationRelease.Result.NoNewUpdate
            }
        }
    }

    private fun abi(context: Context): String {
        val lib = context.applicationInfo.nativeLibraryDir.orEmpty()
        return when {
            lib.endsWith("arm64") -> "arm64-v8a"
            lib.endsWith("/arm") -> "armeabi-v7a"
            "arm64-v8a" in Build.SUPPORTED_ABIS -> "arm64-v8a"
            else -> "armeabi-v7a"
        }
    }
}

const val BASE_URL = "https://raw.githubusercontent.com/Armanizm/Armoviez-/main"

val GITHUB_REPO: String = "Armanizm/Armoviez-"

val RELEASE_TAG: String by lazy { "v${BuildConfig.VERSION_NAME}" }

val RELEASE_URL = "https://github.com/$GITHUB_REPO"
