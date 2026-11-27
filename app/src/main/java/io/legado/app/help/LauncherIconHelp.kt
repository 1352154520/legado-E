package io.legado.app.help

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.ui.welcome.WelcomeActivity
import io.legado.app.utils.getPrefString
import io.legado.app.utils.toastOnUi
import splitties.init.appCtx

object LauncherIconHelp {
    private val packageManager get() = appCtx.packageManager
    private val prefix get() = WelcomeActivity::class.java.name.substringBeforeLast('.')

    @Synchronized
    fun restoreLaunchComponents() {
        runCatching { applyIcon(appCtx.getPrefString(PreferKey.launcherIcon)) }
    }

    @Synchronized
    fun changeIcon(icon: String?) {
        if (icon.isNullOrEmpty()) return
        if (Build.VERSION.SDK_INT < 26) {
            appCtx.toastOnUi(R.string.change_icon_error)
            return
        }
        runCatching { applyIcon(icon) }.onFailure {
            appCtx.toastOnUi(R.string.change_icon_error)
        }
    }

    private fun applyIcon(icon: String?) {
        val selected = (1..7).firstOrNull { icon.equals("Launcher$it", ignoreCase = true) } ?: 0
        setState("LauncherIcon$selected", PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        for (index in 0..7) {
            if (index != selected) {
                setState("LauncherIcon$index", PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
            }
        }
        // Reset overrides left by releases that toggled actual activities.
        setState("WelcomeActivity", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        for (index in 1..7) {
            setState("Launcher$index", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        }
    }

    private fun setState(name: String, state: Int) {
        val component = ComponentName(appCtx, "$prefix.$name")
        if (packageManager.getComponentEnabledSetting(component) != state) {
            packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }
}
