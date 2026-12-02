package com.drdisagree.pixellauncherenhanced.xposed.mods

import android.app.ActivityOptions
import android.content.Context
import android.os.Bundle
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SMOOTH_APP_ANIMATION_STYLE
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SMOOTH_APP_CLOSE_ANIMATION
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SMOOTH_APP_OPEN_ANIMATION
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

class SmoothAppTransitions(context: Context) : ModPack(context) {

    private var smoothOpen = false
    private var smoothClose = false
    private var style = "ease"

    override fun updatePrefs(vararg key: String) {
        smoothOpen = Xprefs.getBoolean(SMOOTH_APP_OPEN_ANIMATION, false)
        smoothClose = Xprefs.getBoolean(SMOOTH_APP_CLOSE_ANIMATION, false)
        style = Xprefs.getListString(SMOOTH_APP_ANIMATION_STYLE, "ease") ?: "ease"
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val launcherClass = findClass(
            "com.android.launcher3.uioverrides.QuickstepLauncher",
            "com.android.launcher3.Launcher",
            suppressError = true
        ) ?: return

        launcherClass.hookMethod("getActivityLaunchOptions")
            .suppressError()
            .runAfter { param ->
                if (!smoothOpen && !smoothClose) return@runAfter
                val view = param.args.getOrNull(0) as? android.view.View ?: return@runAfter
                try {
                    val opts = ActivityOptions.makeScaleUpAnimation(
                        view,
                        0,
                        0,
                        view.width.coerceAtLeast(1),
                        view.height.coerceAtLeast(1)
                    )
                    applyStyle(opts)
                    param.result = opts.toBundle()
                } catch (_: Throwable) {
                }
            }

        launcherClass.hookMethod("startActivitySafely")
            .suppressError()
            .runBefore { param ->
                if (!smoothOpen) return@runBefore
                try {
                    val idx = param.args.indexOfFirst { it is Bundle || it == null }
                    val view = param.args.getOrNull(0) as? android.view.View
                    if (idx >= 0 && view != null) {
                        val opts = ActivityOptions.makeScaleUpAnimation(view, 0, 0, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
                        applyStyle(opts)
                        val bundle = opts.toBundle()
                        if (idx < param.args.size) param.args[idx] = bundle
                    }
                } catch (_: Throwable) {}
            }

        findClass("com.android.quickstep.util.ActivityOptionsWrapper", suppressError = true)
            ?.hookMethod("getActivityLaunchOptions", "fromView")
            ?.suppressError()
            ?.runAfter { param ->
                if (!smoothOpen) return@runAfter
                try {
                    val obj = param.result ?: return@runAfter
                    val optsField = obj.javaClass.declaredFields.firstOrNull { ActivityOptions::class.java.isAssignableFrom(it.type) }
                    optsField?.isAccessible = true
                    val opts = optsField?.get(obj) as? ActivityOptions ?: return@runAfter
                    applyStyle(opts)
                } catch (_: Throwable) {}
            }
    }

    private fun applyStyle(opts: ActivityOptions) {
        try {
            when (style) {
                "spring" -> {
                    opts.javaClass.getMethod("setSplashScreenStyle", Int::class.javaPrimitiveType).invoke(opts, 1)
                }
                "ios" -> {
                    // best-effort; ignored on unsupported builds
                    runCatching { opts.javaClass.getMethod("setTransientLaunch").invoke(opts) }
                }
            }
            val bundle = opts.toBundle()
            val anim = when (style) {
                "ios" -> intArrayOf(android.R.anim.fade_in, android.R.anim.fade_out)
                "spring" -> intArrayOf(android.R.anim.slide_in_left, android.R.anim.slide_out_right)
                else -> intArrayOf(android.R.anim.fade_in, android.R.anim.fade_out)
            }
            bundle.putInt("android.activity.launchEnterAnimation", anim[0])
            bundle.putInt("android.activity.launchExitAnimation", anim[1])
        } catch (_: Throwable) {}
    }
}
