package com.drdisagree.pixellauncherenhanced.xposed.mods

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.core.view.children
import com.drdisagree.pixellauncherenhanced.data.common.Constants.FOLDER_ICON_STRETCH
import com.drdisagree.pixellauncherenhanced.data.common.Constants.LAUNCHER_ICON_STRETCH
import com.drdisagree.pixellauncherenhanced.data.common.Constants.LAUNCHER_ICON_STRETCH_INTENSITY
import com.drdisagree.pixellauncherenhanced.data.common.Constants.WORKSPACE_OVERSCROLL_INTENSITY
import com.drdisagree.pixellauncherenhanced.data.common.Constants.WORKSPACE_OVERSCROLL_STRETCH
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs
import com.drdisagree.pixellauncherenhanced.xposed.reflection.getFieldSilently
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

class LauncherVisualEffects(context: Context) : ModPack(context) {

    private var iconStretch = false
    private var iconIntensity = 0.12f
    private var overscrollStretch = false
    private var overscrollIntensity = 0.16f
    private var folderStretch = false

    private var bubbleTextViewClass: Class<*>? = null
    private var folderIconClass: Class<*>? = null
    private var hotseatClass: Class<*>? = null
    private var workspaceClass: Class<*>? = null

    private val pressedViews = HashSet<Int>()
    private var velocityTracker: VelocityTracker? = null

    override fun updatePrefs(vararg key: String) {
        iconStretch = Xprefs.getBoolean(LAUNCHER_ICON_STRETCH, false)
        iconIntensity = (Xprefs.getSliderInt(LAUNCHER_ICON_STRETCH_INTENSITY, 12) / 100f).coerceIn(0.05f, 0.35f)
        overscrollStretch = Xprefs.getBoolean(WORKSPACE_OVERSCROLL_STRETCH, false)
        overscrollIntensity = (Xprefs.getSliderInt(WORKSPACE_OVERSCROLL_INTENSITY, 16) / 100f).coerceIn(0.05f, 0.4f)
        folderStretch = Xprefs.getBoolean(FOLDER_ICON_STRETCH, false)
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        bubbleTextViewClass = findClass("com.android.launcher3.BubbleTextView", suppressError = true)
        folderIconClass = findClass("com.android.launcher3.folder.FolderIcon", suppressError = true)
        hotseatClass = findClass("com.android.launcher3.Hotseat", suppressError = true)
        workspaceClass = findClass("com.android.launcher3.Workspace", suppressError = true)

        hookIconTouch()
        hookWorkspaceOverscroll()
        hookFolderAnimations()
    }

    private fun hookIconTouch() {
        val touchHandler: (Any, MotionEvent) -> Unit = handler@{ target, event ->
            val view = target as? View ?: return@handler
            val id = System.identityHashCode(view)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shouldStretchView(view)) {
                        pressedViews.add(id)
                        animateStretch(view, pressScaleX(view), pressScaleY(view), 90L)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pressedViews.contains(id) && !pointInsideView(view, event.rawX, event.rawY)) {
                        pressedViews.remove(id)
                        animateStretch(view, 1f, 1f, 140L)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (pressedViews.remove(id) && shouldStretchView(view)) {
                        animateStretch(view, releaseScaleX(view), releaseScaleY(view), 90L)
                        view.postDelayed({ animateStretch(view, 1f, 1f, 180L) }, 70L)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (pressedViews.remove(id)) animateStretch(view, 1f, 1f, 140L)
                }
            }
        }

        bubbleTextViewClass
            ?.hookMethod("onTouchEvent")
            ?.suppressError()
            ?.runAfter { param -> touchHandler(param.thisObject, param.args[0] as MotionEvent) }

        folderIconClass
            ?.hookMethod("onTouchEvent")
            ?.suppressError()
            ?.runAfter { param -> touchHandler(param.thisObject, param.args[0] as MotionEvent) }
    }

    private fun shouldStretchView(view: View): Boolean {
        if (!iconStretch) return false
        if (folderIconClass?.isInstance(view) == true) return folderStretch || iconStretch
        return bubbleTextViewClass?.isInstance(view) == true
    }

    private fun pressScaleX(view: View): Float = if (folderIconClass?.isInstance(view) == true) 1f - iconIntensity * 0.7f else 1f - iconIntensity
    private fun pressScaleY(view: View): Float = if (folderIconClass?.isInstance(view) == true) 1f + iconIntensity * 0.45f else 1f + iconIntensity
    private fun releaseScaleX(view: View): Float = 1f + iconIntensity * 0.35f
    private fun releaseScaleY(view: View): Float = 1f - iconIntensity * 0.25f

    private fun hookWorkspaceOverscroll() {
        val ws = workspaceClass ?: return

        ws.hookMethod("onTouchEvent")
            .suppressError()
            .runAfter { param ->
                if (!overscrollStretch) return@runAfter
                val workspace = param.thisObject as? ViewGroup ?: return@runAfter
                val event = param.args.getOrNull(0) as? MotionEvent ?: return@runAfter
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        velocityTracker?.recycle()
                        velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    }
                    MotionEvent.ACTION_MOVE -> velocityTracker?.apply {
                        addMovement(event)
                        computeCurrentVelocity(1000)
                        val over = workspace.getFieldSilently("mOverScrollX") as? Int ?: 0
                        if (over != 0) {
                            applyOverscroll(workspace, over, xVelocity)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        resetOverscroll(workspace)
                    }
                }
            }

        ws.hookMethod("overScroll", "onOverScroll")
            .suppressError()
            .runAfter { param ->
                if (!overscrollStretch) return@runAfter
                val workspace = param.thisObject as? ViewGroup ?: return@runAfter
                val amount = (param.args.getOrNull(0) as? Int)
                    ?: (param.args.getOrNull(0) as? Float)?.roundToInt()
                    ?: return@runAfter
                applyOverscroll(workspace, amount, 0f)
            }
    }

    private fun applyOverscroll(workspace: ViewGroup, overScrollX: Int, velocityX: Float) {
        val width = workspace.width.takeIf { it > 0 } ?: return
        val normalized = (abs(overScrollX).toFloat() / width.toFloat()).coerceIn(0f, 1f)
        val amount = min(overscrollIntensity, normalized * overscrollIntensity + abs(velocityX) / 12000f * 0.03f)
        val direction = if (overScrollX != 0) -overScrollX.sign else -velocityX.sign.toInt()
        val scaleX = 1f + amount
        val scaleY = 1f - amount * 0.45f
        val pivotX = if (direction < 0) 0f else width.toFloat()
        val pivotY = workspace.height / 2f

        workspaceChildren(workspace).forEach { child ->
            child.pivotX = pivotX - child.left
            child.pivotY = pivotY - child.top
            child.animate().cancel()
            child.scaleX = scaleX
            child.scaleY = scaleY
        }

        hotseatClass?.let { hc ->
            findAncestor(workspace, hc)?.let { hotseat ->
                hotseat.pivotX = if (direction < 0) 0f else hotseat.width.toFloat()
                hotseat.pivotY = hotseat.height.toFloat()
                hotseat.animate().cancel()
                hotseat.scaleX = 1f + amount * 0.5f
                hotseat.scaleY = 1f - amount * 0.25f
            }
        }
    }

    private fun resetOverscroll(workspace: ViewGroup) {
        workspaceChildren(workspace).forEach { animateStretch(it, 1f, 1f, 220L) }
        hotseatClass?.let { hc -> findAncestor(workspace, hc)?.let { animateStretch(it, 1f, 1f, 220L) } }
    }

    private fun workspaceChildren(workspace: ViewGroup): List<View> {
        return try {
            val count = (workspace.getFieldSilently("mPageCount") as? Int) ?: workspace.childCount
            (0 until count).mapNotNull { i ->
                workspace.getChildAt(i)?.takeIf { it.visibility == View.VISIBLE }
            }
        } catch (_: Throwable) {
            workspace.children.filter { it.visibility == View.VISIBLE }.toList()
        }
    }

    private fun hookFolderAnimations() {
        val folderIcon = folderIconClass ?: return
        folderIcon.hookMethod("animateBgShadowAndStroke")
            .suppressError()
            .runAfter { param ->
                if (!folderStretch) return@runAfter
                val view = param.thisObject as? View ?: return@runAfter
                animateStretch(view, 1f + iconIntensity * 0.6f, 1f - iconIntensity * 0.35f, 110L)
                view.postDelayed({ animateStretch(view, 1f, 1f, 220L) }, 90L)
            }

        folderIcon.hookMethod("onFolderClose", "clearLeaveBehindIfExists")
            .suppressError()
            .runAfter { param ->
                if (!folderStretch) return@runAfter
                val view = param.thisObject as? View ?: return@runAfter
                animateStretch(view, 1f - iconIntensity * 0.25f, 1f + iconIntensity * 0.2f, 90L)
                view.postDelayed({ animateStretch(view, 1f, 1f, 180L) }, 80L)
            }
    }

    private fun animateStretch(view: View, scaleX: Float, scaleY: Float, duration: Long) {
        view.animate().cancel()
        view.animate()
            .scaleX(scaleX)
            .scaleY(scaleY)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (scaleX == 1f && scaleY == 1f) {
                        view.scaleX = 1f
                        view.scaleY = 1f
                    }
                }
            })
            .start()
    }

    private fun pointInsideView(view: View, rawX: Float, rawY: Float): Boolean {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        return rawX >= loc[0] - slop && rawX <= loc[0] + view.width + slop &&
                rawY >= loc[1] - slop && rawY <= loc[1] + view.height + slop
    }

    private fun findAncestor(view: View, targetClass: Class<*>): View? {
        var current: Any? = view.parent
        var depth = 0
        while (current is View && depth < 20) {
            if (targetClass.isInstance(current)) return current
            current = current.parent
            depth++
        }
        return null
    }
}
