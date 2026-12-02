package com.drdisagree.pixellauncherenhanced.xposed.mods

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SHAKE_GRAVITY
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SHAKE_GRAVITY_SENSITIVITY
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SHAKE_GRAVITY_STRENGTH
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs
import com.drdisagree.pixellauncherenhanced.xposed.reflection.getFieldSilently
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

class ShakeGravity(context: Context) : ModPack(context) {

    private var enabled = false
    private var sensitivity = 12f
    private var strength = 1f

    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var listenerRegistered = false
    private var lastShakeAt = 0L
    private var lastAccel = SensorManager.GRAVITY_EARTH
    private var accelCurrent = SensorManager.GRAVITY_EARTH

    private var active = false
    private var gravityX = 0f
    private var gravityY = 1f
    private var activityRef: Activity? = null
    private var frameCallback: Choreographer.FrameCallback? = null
    private var lastFrameNanos = 0L

    private val bodies = ArrayList<Body>()

    private data class Body(
        val view: View,
        val parent: ViewGroup,
        val startX: Float,
        val startY: Float,
        val startTx: Float,
        val startTy: Float,
        val startRot: Float,
        val startScaleX: Float,
        val startScaleY: Float,
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var rot: Float,
        var vr: Float
    )

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!enabled) return
            val x = event.values.getOrNull(0) ?: return
            val y = event.values.getOrNull(1) ?: return
            val z = event.values.getOrNull(2) ?: return
            val g = sqrt(x * x + y * y + z * z)
            lastAccel = accelCurrent
            accelCurrent = g
            val delta = abs(accelCurrent - lastAccel)
            gravityX = (-x / max(g, 0.1f)).coerceIn(-1f, 1f)
            gravityY = (y / max(g, 0.1f)).coerceIn(-1f, 1f)

            val threshold = sensitivity
            val now = SystemClock.uptimeMillis()
            if (delta > threshold && now - lastShakeAt > 1200L) {
                lastShakeAt = now
                toggleGravity()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    override fun updatePrefs(vararg key: String) {
        enabled = Xprefs.getBoolean(SHAKE_GRAVITY, false)
        sensitivity = (20f - Xprefs.getSliderInt(SHAKE_GRAVITY_SENSITIVITY, 8)).coerceIn(4f, 18f)
        strength = (Xprefs.getSliderInt(SHAKE_GRAVITY_STRENGTH, 10) / 10f).coerceIn(0.5f, 2.5f)
        if (!enabled) {
            restoreAll(animated = true)
            unregisterSensor()
        } else {
            activityRef?.let { registerSensor(it) }
        }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val launcherClass = findClass(
            "com.android.launcher3.uioverrides.QuickstepLauncher",
            "com.android.launcher3.Launcher",
            suppressError = true
        ) ?: return

        launcherClass.hookMethod("onResume", "onStart")
            .suppressError()
            .runAfter { param ->
                val activity = param.thisObject as? Activity ?: return@runAfter
                activityRef = activity
                if (enabled) registerSensor(activity)
            }

        launcherClass.hookMethod("onWindowFocusChanged")
            .suppressError()
            .runAfter { param ->
                val activity = param.thisObject as? Activity ?: return@runAfter
                val hasFocus = param.args.getOrNull(0) as? Boolean ?: true
                if (hasFocus && enabled) registerSensor(activity) else if (!hasFocus) restoreAll(animated = false)
            }

        launcherClass.hookMethod("onPause", "onStop", "onDestroy")
            .suppressError()
            .runBefore {
                restoreAll(animated = false)
                unregisterSensor()
            }

        launcherClass.hookMethod("onConfigurationChanged")
            .suppressError()
            .runBefore {
                restoreAll(animated = false)
            }
    }

    private fun toggleGravity() {
        val activity = activityRef ?: return
        if (!active) startGravity(activity) else restoreAll(animated = true)
    }

    private fun startGravity(activity: Activity) {
        if (active) return
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        bodies.clear()
        collectTargets(root)
        if (bodies.isEmpty()) return
        active = true
        lastFrameNanos = 0L
        val choreographer = Choreographer.getInstance()
        frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!active) return
                step(frameTimeNanos)
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(frameCallback!!)
    }

    private fun collectTargets(root: ViewGroup) {
        val workspace = findByClassName(root, "Workspace") as? ViewGroup
        val hotseat = findByClassName(root, "Hotseat") as? ViewGroup

        workspace?.let { ws ->
            for (i in 0 until ws.childCount) {
                val page = ws.getChildAt(i) as? ViewGroup ?: continue
                collectChildren(page)
            }
        }
        hotseat?.let { collectChildren(it) }

        if (bodies.isEmpty()) collectAllViews(root)
    }

    private fun collectAllViews(container: ViewGroup) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i) ?: continue
            if (!child.isShown || child.width <= 0 || child.height <= 0) continue
            if (child is ViewGroup && child.javaClass.name.contains("CellLayout")) {
                collectChildren(child)
                continue
            }
            val cn = child.javaClass.name
            val isIcon = cn.contains("BubbleTextView") || cn.contains("FolderIcon") || cn.contains("AppWidgetHostView") || cn.contains("LauncherAppWidgetHostView")
            if (isIcon) addBody(child, container) else if (child is ViewGroup) collectAllViews(child)
        }
    }

    private fun addBody(child: View, container: ViewGroup) {
        bodies.add(
            Body(
                view = child,
                parent = container,
                startX = child.x,
                startY = child.y,
                startTx = child.translationX,
                startTy = child.translationY,
                startRot = child.rotation,
                startScaleX = child.scaleX,
                startScaleY = child.scaleY,
                x = 0f,
                y = 0f,
                vx = Random.nextFloat() * 20f - 10f,
                vy = 0f,
                rot = child.rotation,
                vr = Random.nextFloat() * 30f - 15f
            )
        )
    }

    private fun collectChildren(container: ViewGroup) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i) ?: continue
            if (!child.isShown || child.width <= 0 || child.height <= 0) continue
            val cn = child.javaClass.name
            val isIcon = cn.contains("BubbleTextView") || cn.contains("FolderIcon") || cn.contains("AppWidgetHostView") || cn.contains("LauncherAppWidgetHostView")
            if (!isIcon) {
                if (child is ViewGroup) collectChildren(child)
                continue
            }
            addBody(child, container)
        }
    }

    private fun step(frameTimeNanos: Long) {
        if (lastFrameNanos == 0L) {
            lastFrameNanos = frameTimeNanos
            return
        }
        val dt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.032f)
        lastFrameNanos = frameTimeNanos
        val gScale = 2200f * strength
        bodies.forEach { b ->
            val v = b.view
            val parent = b.parent
            val maxX = (parent.width - v.width).coerceAtLeast(0).toFloat()
            val maxY = (parent.height - v.height).coerceAtLeast(0).toFloat()
            b.vx += gravityX * gScale * dt
            b.vy += gravityY * gScale * dt
            b.vx *= 0.985f
            b.vy *= 0.985f
            b.x = (b.x + b.vx * dt).coerceIn(-b.startX, maxX - b.startX)
            b.y = (b.y + b.vy * dt).coerceIn(-b.startY, maxY - b.startY)
            if (b.x <= -b.startX || b.x >= maxX - b.startX) b.vx *= -0.35f
            if (b.y <= -b.startY || b.y >= maxY - b.startY) b.vy *= -0.25f
            b.rot += b.vr * dt
            b.vr *= 0.98f
            v.translationX = b.startTx + b.x
            v.translationY = b.startTy + b.y
            v.rotation = b.rot
        }
    }

    private fun restoreAll(animated: Boolean) {
        active = false
        frameCallback?.let { try { Choreographer.getInstance().removeFrameCallback(it) } catch (_: Throwable) {} }
        frameCallback = null
        lastFrameNanos = 0L
        val snapshot = bodies.toList()
        bodies.clear()
        snapshot.forEach { b ->
            val v = b.view
            if (animated) {
                v.animate().cancel()
                v.animate()
                    .translationX(b.startTx)
                    .translationY(b.startTy)
                    .rotation(b.startRot)
                    .scaleX(b.startScaleX)
                    .scaleY(b.startScaleY)
                    .setDuration(350L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                v.animate().cancel()
                v.translationX = b.startTx
                v.translationY = b.startTy
                v.rotation = b.startRot
                v.scaleX = b.startScaleX
                v.scaleY = b.startScaleY
            }
        }
    }

    private fun registerSensor(activity: Activity) {
        if (listenerRegistered) return
        sensorManager = activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accelerometer?.let {
            listenerRegistered = sensorManager?.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_GAME) == true
        }
    }

    private fun unregisterSensor() {
        if (listenerRegistered) {
            try { sensorManager?.unregisterListener(sensorListener) } catch (_: Throwable) {}
        }
        listenerRegistered = false
    }

    private fun findByClassName(root: View, simpleOrFull: String): View? {
        if (root.javaClass.name.contains(simpleOrFull)) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findByClassName(root.getChildAt(i), simpleOrFull)
                if (found != null) return found
            }
        }
        return null
    }
}
