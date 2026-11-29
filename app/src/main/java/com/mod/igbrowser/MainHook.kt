package com.mod.igbrowser

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.WeakHashMap
import kotlin.math.abs

class MainHook : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PACKAGE = "com.instagram.android"
        private const val MODAL_ACTIVITY_CLASS = "com.instagram.modal.ModalActivity"
        private const val BROWSER_ACTIVITY_CLASS =
            "com.instagram.inappbrowser.fragments.BrowserLiteInMainProcessIGActivity"

        private const val EXTRA_CUSTOM_BROWSER = "IG_CUSTOM_CURVY_BROWSER"
        private const val EXTRA_DISABLE_SWIPE_CLOSE = "BrowserLiteIntent.EXTRA_SHOULD_DISABLE_SWIPE_TO_CLOSE"
        private const val EXTRA_SHOW_MINIMIZE = "BrowserLiteIntent.EXTRA_SHOULD_SHOW_MINIMIZE_BUTTON_ON_FULL_SCREEN"
        private const val EXTRA_SESSION_TOKEN = "IgSessionManager.SESSION_TOKEN_KEY"
        private const val EXTRA_FRAGMENT_NAME = "fragment_name"
        private const val FRAGMENT_DIRECT = "direct"

        private const val EDGE_ZONE_RATIO = 0.14f
        private const val TRIGGER_DRAG_RATIO = 0.22f
        private const val TRIGGER_FLING_VELOCITY = -900f
    }

    private class EdgeSlideState(val activity: Activity) {
        var tracking = false
        var dragging = false
        var downX = 0f
        var downY = 0f
        var velocityTracker: VelocityTracker? = null
        var indicatorView: View? = null
        var handleView: View? = null
        var exclusionInstalled = false
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    }

    private val dmActivities = WeakHashMap<Activity, EdgeSlideState>()
    private val browserControllers = WeakHashMap<Activity, BrowserOverlayController>()

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (lpparam.processName != TARGET_PACKAGE) return

        hookDmModalActivity(lpparam.classLoader)
        hookBrowserActivity(lpparam.classLoader)
    }

    private fun hookDmModalActivity(classLoader: ClassLoader) {
        val modalClass = try {
            XposedHelpers.findClass(MODAL_ACTIVITY_CLASS, classLoader)
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] ModalActivity not found: ${t.message}")
            return
        }

        val registerIfDm = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                val fragmentName = activity.intent?.getStringExtra(EXTRA_FRAGMENT_NAME)
                if (fragmentName == FRAGMENT_DIRECT) {
                    val state = dmActivities.getOrPut(activity) { EdgeSlideState(activity) }
                    installEdgeExclusionAndHandle(state)
                } else {
                    dmActivities.remove(activity)
                }
            }
        }

        try {
            XposedHelpers.findAndHookMethod(modalClass, "onCreate", Bundle::class.java, registerIfDm)
            XposedHelpers.findAndHookMethod(modalClass, "onResume", registerIfDm)
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking ModalActivity lifecycle: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                modalClass,
                "dispatchTouchEvent",
                MotionEvent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val state = dmActivities[activity] ?: return
                        val event = param.args[0] as? MotionEvent ?: return
                        if (handleEdgeTouch(state, event)) {
                            param.result = true
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking ModalActivity.dispatchTouchEvent: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                modalClass,
                "onDestroy",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val state = dmActivities.remove(activity)
                        state?.velocityTracker?.recycle()
                        state?.velocityTracker = null
                    }
                }
            )
        } catch (_: Throwable) {
        }
    }

    private fun handleEdgeTouch(state: EdgeSlideState, event: MotionEvent): Boolean {
        val screenWidth = state.activity.resources.displayMetrics.widthPixels.toFloat()
        if (screenWidth <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.rawX >= screenWidth * (1f - EDGE_ZONE_RATIO)) {
                    state.tracking = true
                    state.dragging = false
                    state.downX = event.rawX
                    state.downY = event.rawY
                    state.velocityTracker?.recycle()
                    state.velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                } else {
                    state.tracking = false
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!state.tracking) return false
                state.velocityTracker?.addMovement(event)
                val dx = event.rawX - state.downX
                val dy = event.rawY - state.downY

                if (!state.dragging) {
                    if (abs(dy) > state.touchSlop && abs(dy) > abs(dx)) {
                        // Normal vertical DM scroll: abort edge tracking cleanly
                        state.tracking = false
                        state.velocityTracker?.recycle()
                        state.velocityTracker = null
                        return false
                    }
                    if (dx < -state.touchSlop && abs(dx) > abs(dy)) {
                        state.dragging = true
                        (state.activity.window?.decorView as? FrameLayout)
                            ?.requestDisallowInterceptTouchEvent(true)
                    }
                }

                if (state.dragging) {
                    val progress = ((-dx) / (screenWidth * TRIGGER_DRAG_RATIO)).coerceIn(0f, 1.35f)
                    updateEdgeIndicator(state, progress)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!state.tracking) return false
                val wasDragging = state.dragging
                var velocityX = 0f
                state.velocityTracker?.let { vt ->
                    vt.addMovement(event)
                    vt.computeCurrentVelocity(1000)
                    velocityX = vt.xVelocity
                    vt.recycle()
                }
                state.velocityTracker = null
                state.tracking = false
                state.dragging = false
                hideEdgeIndicator(state)

                if (wasDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                    val dx = event.rawX - state.downX
                    if (-dx >= screenWidth * TRIGGER_DRAG_RATIO || velocityX < TRIGGER_FLING_VELOCITY) {
                        launchCurvyBrowser(state.activity)
                    }
                    return true
                }
                return wasDragging
            }

            else -> return false
        }
    }

    private fun installEdgeExclusionAndHandle(state: EdgeSlideState) {
        if (state.exclusionInstalled) return
        val decor = state.activity.window?.decorView as? FrameLayout ?: return
        state.exclusionInstalled = true

        val density = state.activity.resources.displayMetrics.density
        fun applyExclusion(view: View) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && view.width > 0 && view.height > 0) {
                val bandW = (48f * density).toInt()
                val halfH = (100f * density).toInt() // 200dp total height (Android's per-edge limit)
                val cy = view.height / 2
                val rect = Rect(
                    (view.width - bandW).coerceAtLeast(0),
                    (cy - halfH).coerceAtLeast(0),
                    view.width,
                    (cy + halfH).coerceAtMost(view.height)
                )
                view.systemGestureExclusionRects = listOf(rect)
            }
        }

        decor.post {
            applyExclusion(decor)
            if (state.handleView == null) {
                val handle = View(state.activity).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = 4f * density
                        setColor(Color.parseColor("#55FFFFFF"))
                    }
                    alpha = 0.7f
                }
                val lp = FrameLayout.LayoutParams(
                    (4f * density).toInt(),
                    (44f * density).toInt(),
                    Gravity.END or Gravity.CENTER_VERTICAL
                ).apply {
                    rightMargin = (2f * density).toInt()
                }
                decor.addView(handle, lp)
                state.handleView = handle
            }
        }

        decor.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            applyExclusion(v)
        }
    }

    private fun updateEdgeIndicator(state: EdgeSlideState, progress: Float) {
        val decor = state.activity.window?.decorView as? FrameLayout ?: return
        val density = state.activity.resources.displayMetrics.density
        val indicator = state.indicatorView ?: View(state.activity).apply {
            val pillW = (10f * density).toInt()
            val pillH = (76f * density).toInt()
            background = GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(Color.parseColor("#B3FFFFFF"))
            }
            val lp = FrameLayout.LayoutParams(pillW, pillH, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = (6f * density).toInt()
            }
            decor.addView(this, lp)
            state.indicatorView = this
        }

        indicator.visibility = View.VISIBLE
        indicator.alpha = (0.25f + 0.75f * progress.coerceAtMost(1f))
        indicator.translationX = -(progress * 26f * density)
        indicator.scaleY = 0.85f + 0.25f * progress.coerceAtMost(1f)
    }

    private fun hideEdgeIndicator(state: EdgeSlideState) {
        state.indicatorView?.let { v ->
            v.animate()
                .alpha(0f)
                .translationX(0f)
                .setDuration(140)
                .withEndAction { v.visibility = View.GONE }
                .start()
        }
    }

    private fun launchCurvyBrowser(activity: Activity) {
        try {
            val browserClass = activity.classLoader.loadClass(BROWSER_ACTIVITY_CLASS)
            val intent = Intent(activity, browserClass).apply {
                data = Uri.parse("about:blank")
                putExtra(EXTRA_CUSTOM_BROWSER, true)
                putExtra(EXTRA_DISABLE_SWIPE_CLOSE, true)
                putExtra(EXTRA_SHOW_MINIMIZE, false)
            }

            val sessionToken = activity.intent?.getStringExtra(EXTRA_SESSION_TOKEN)
            if (!sessionToken.isNullOrEmpty()) {
                intent.putExtra(EXTRA_SESSION_TOKEN, sessionToken)
            }

            activity.startActivity(intent)
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed launching browser host: ${t.message}")
        }
    }

    private fun hookBrowserActivity(classLoader: ClassLoader) {
        val browserClass = try {
            XposedHelpers.findClass(BROWSER_ACTIVITY_CLASS, classLoader)
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] BrowserLiteInMainProcessIGActivity not found: ${t.message}")
            return
        }

        try {
            XposedBridge.hookAllMethods(
                browserClass,
                "onPostCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (activity.intent?.getBooleanExtra(EXTRA_CUSTOM_BROWSER, false) != true) return
                        if (browserControllers.containsKey(activity)) return

                        val chromeId = activity.resources.getIdentifier(
                            "browser_chrome_container",
                            "id",
                            TARGET_PACKAGE
                        )
                        if (chromeId != 0) {
                            activity.findViewById<View>(chromeId)?.visibility = View.GONE
                        }

                        val contentRoot = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
                        val controller = BrowserOverlayController(activity, contentRoot)
                        browserControllers[activity] = controller
                        controller.mount()
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking Browser onPostCreate: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                browserClass,
                "onBackPressed",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val controller = browserControllers[activity] ?: return
                        if (controller.handleBackPressed()) {
                            param.result = null
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking Browser onBackPressed: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                browserClass,
                "onDestroy",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        browserControllers.remove(activity)?.destroy()
                    }
                }
            )
        } catch (_: Throwable) {
        }
    }
}
