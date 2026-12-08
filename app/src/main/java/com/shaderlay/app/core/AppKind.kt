package com.shaderlay.app.core

import android.content.Context
import android.content.pm.ApplicationInfo

/** Tells games and emulators apart from other apps; they're shaded unless switched off. */
object AppKind {
    /** Package name fragments of common emulators and frontends, which don't always say they're games. */
    private val EMULATORS = listOf(
        "retroarch", "dolphin", "ppsspp", "duckstation", "aethersx2", "nethersx2", "citra", "lime3ds",
        "azahar", "yuzu", "sudachi", "suyu", "eden", "mupen", "melonds", "drastic", "flycast", "redream",
        "mame", "scummvm", "vita3k", "winlator", "mgba", "pizzaboy", "myboy", "snes9x", "nesoid", "beacon",
        "daijisho", "esde", "es_de", "emulationstation", "pegasus", "lemuroid", "cemu", "gamehub", "skyline",
    )

    private val cache = HashMap<String, Boolean>()

    fun isGame(info: ApplicationInfo): Boolean =
        info.category == ApplicationInfo.CATEGORY_GAME || EMULATORS.any { it in info.packageName.lowercase() }

    fun isGame(context: Context, pkg: String): Boolean = synchronized(cache) {
        // Debug builds shade their own test pattern. Shaderlay's own screen is never shaded
        // either way: its preview shows the shader instead.
        if (pkg == context.packageName) {
            return context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        }
        cache.getOrPut(pkg) {
            runCatching { isGame(context.packageManager.getApplicationInfo(pkg, 0)) }
                .getOrElse { EMULATORS.any { it in pkg.lowercase() } }
        }
    }
}
