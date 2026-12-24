package eu.kanade.presentation.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun ArmoviezLockSwitch() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pref = remember { Injekt.get<SecurityPreferences>().useAuthenticator() }
    val on by pref.collectAsState()
    val supported = remember { context.isAuthenticationSupported() }
    val fa = java.util.Locale.getDefault().language == "fa"
    SwitchPreferenceWidget(
        title = if (fa) "قفل برنامه" else "App lock",
        subtitle = when {
            !supported -> if (fa) "اول برای دستگاه رمز یا اثر انگشت بگذار" else "Set a screen lock on this device first"
            fa -> "با رمز گوشی یا اثر انگشت باز شود"
            else -> "Open with your device PIN or fingerprint"
        },
        checked = on,
        onCheckedChanged = { v ->
            if (!supported) return@SwitchPreferenceWidget
            val act = context as? FragmentActivity ?: return@SwitchPreferenceWidget
            scope.launch {
                if (act.authenticate(title = if (fa) "قفل برنامه" else "App lock")) pref.set(v)
            }
        },
    )
}
