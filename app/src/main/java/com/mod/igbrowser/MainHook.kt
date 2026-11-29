package com.mod.igbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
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

        private const val HANDLE_STRIP_TAG = "ig_browser_left_edge_strip"
        private const val EDGE_ZONE_RATIO = 0.14f
        private const val TRIGGER_DRAG_RATIO = 0.18f
        private const val TRIGGER_FLING_VELOCITY = 800f
    }

    private class EdgeSlideState(val activity: Activity) {
        var tracking = false
        var dragging = false
        var thresholdHapticFired = false
        var downX = 0f
        var downY = 0f
        var velocityTracker: VelocityTracker? = null
        var previewDrawer: View? = null
        var handleStrip: FrameLayout? = null
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    }

    private val dmActivities = WeakHashMap<Activity, EdgeSlideState>()
    private val browserControllers = WeakHashMap<Activity, BrowserOverlayController>()

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (lpparam.processName != TARGET_PACKAGE) return

        hookDmActivities()
        hookBrowserActivity(lpparam.classLoader)
    }

    private fun isDmActivity(activity: Activity): Boolean {
        val className = activity.javaClass.name
        if (className == MODAL_ACTIVITY_CLASS) {
            val fragmentName = activity.intent?.getStringExtra(EXTRA_FRAGMENT_NAME) ?: return false
            return fragmentName.contains("direct", ignoreCase = true)
        }
        return className.contains("Direct", ignoreCase = true)
    }

    private fun hookDmActivities() {
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (isDmActivity(activity)) {
                            val state = dmActivities.getOrPut(activity) { EdgeSlideState(activity) }
                            installLeftEdgeStrip(state)
                        } else {
                            dmActivities.remove(activity)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking Activity.onResume: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "dispatchTouchEvent",
                MotionEvent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val state = dmActivities[activity] ?: return
                        val event = param.args[0] as? MotionEvent ?: return
                        if (handleEdgeTouch(state, event, fromStrip = false)) {
                            param.result = true
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking Activity.dispatchTouchEvent: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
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

    @SuppressLint("ClickableViewAccessibility")
    private fun installLeftEdgeStrip(state: EdgeSlideState) {
        val decor = state.activity.window?.decorView as? FrameLayout ?: return
        if (decor.findViewWithTag<View>(HANDLE_STRIP_TAG) != null) return

        val density = state.activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val strip = object : FrameLayout(state.activity) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && width > 0 && height > 0) {
                    // Exclude the entire 28dp x 180dp strip from Android's left-edge system Back gesture
                    systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
                }
            }
        }.apply {
            tag = HANDLE_STRIP_TAG
            isClickable = true
            isFocusable = false
        }

        val pill = View(state.activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = 4f * density
                setColor(Color.parseColor("#80FFFFFF"))
                setStroke(dp(1), Color.parseColor("#33000000"))
            }
        }
        val pillLp = FrameLayout.LayoutParams(dp(4), dp(48), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(3)
        }
        strip.addView(pill, pillLp)

        strip.setOnTouchListener { _, event ->
            handleEdgeTouch(state, event, fromStrip = true)
            true
        }

        val stripLp = FrameLayout.LayoutParams(dp(28), dp(180), Gravity.START or Gravity.CENTER_VERTICAL)

        decor.post {
            if (decor.findViewWithTag<View>(HANDLE_STRIP_TAG) == null &&
                !state.activity.isFinishing && !state.activity.isDestroyed
            ) {
                decor.addView(strip, stripLp)
                state.handleStrip = strip
                // Also apply exclusion rect directly on decorView for the middle-left band
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && decor.width > 0 && decor.height > 0) {
                    val cy = decor.height / 2
                    val halfH = dp(100)
                    decor.systemGestureExclusionRects = listOf(
                        Rect(0, (cy - halfH).coerceAtLeast(0), dp(48), (cy + halfH).coerceAtMost(decor.height))
                    )
                }
            }
        }
    }

    private fun handleEdgeTouch(state: EdgeSlideState, event: MotionEvent, fromStrip: Boolean): Boolean {
        val screenWidth = state.activity.resources.displayMetrics.widthPixels.toFloat()
        if (screenWidth <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (fromStrip || event.rawX <= screenWidth * EDGE_ZONE_RATIO) {
                    state.tracking = true
                    state.dragging = false
                    state.thresholdHapticFired = false
                    state.downX = event.rawX
                    state.downY = event.rawY
                    state.velocityTracker?.recycle()
                    state.velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    if (fromStrip) {
                        (state.activity.window?.decorView as? FrameLayout)
                            ?.requestDisallowInterceptTouchEvent(true)
                    }
                } else {
                    state.tracking = false
                }
                return fromStrip
            }

            MotionEvent.ACTION_MOVE -> {
                if (!state.tracking) return false
                state.velocityTracker?.addMovement(event)
                val dx = event.rawX - state.downX
                val dy = event.rawY - state.downY

                if (!state.dragging) {
                    if (!fromStrip && abs(dy) > state.touchSlop && abs(dy) > abs(dx)) {
                        state.tracking = false
                        state.velocityTracker?.recycle()
                        state.velocityTracker = null
                        return false
                    }
                    if (dx > state.touchSlop && (fromStrip || abs(dx) > abs(dy))) {
                        state.dragging = true
                        (state.activity.window?.decorView as? FrameLayout)
                            ?.requestDisallowInterceptTouchEvent(true)
                    }
                }

                if (state.dragging) {
                    val progress = (dx / (screenWidth * TRIGGER_DRAG_RATIO)).coerceIn(0f, 1.4f)
                    if (progress >= 1f && !state.thresholdHapticFired) {
                        state.thresholdHapticFired = true
                        state.activity.window?.decorView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    } else if (progress < 0.85f) {
                        state.thresholdHapticFired = false
                    }
                    updatePreviewDrawer(state, progress)
                    return true
                }
                return fromStrip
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
                hidePreviewDrawer(state)

                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val dx = event.rawX - state.downX
                    val isTapOnStrip = fromStrip && !wasDragging && abs(dx) < state.touchSlop
                    val isDragTrigger = wasDragging && (dx >= screenWidth * TRIGGER_DRAG_RATIO || velocityX > TRIGGER_FLING_VELOCITY)
                    if (isTapOnStrip || isDragTrigger) {
                        launchCurvyBrowser(state.activity)
                    }
                    return wasDragging || fromStrip
                }
                return wasDragging
            }

            else -> return false
        }
    }

    private fun updatePreviewDrawer(state: EdgeSlideState, progress: Float) {
        val decor = state.activity.window?.decorView as? FrameLayout ?: return
        val density = state.activity.resources.displayMetrics.density
        val drawerW = (72f * density).toInt()
        val drawerH = (140f * density).toInt()

        val drawer = state.previewDrawer ?: View(state.activity).apply {
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(0f, 0f, 28f * density, 28f * density, 28f * density, 28f * density, 0f, 0f)
                setColor(Color.parseColor("#D9181A20"))
                setStroke((1f * density).toInt(), Color.parseColor("#4DFFFFFF"))
            }
            elevation = 16f * density
            val lp = FrameLayout.LayoutParams(drawerW, drawerH, Gravity.START or Gravity.CENTER_VERTICAL)
            decor.addView(this, lp)
            state.previewDrawer = this
        }

        val clamped = progress.coerceIn(0f, 1.25f)
        drawer.visibility = View.VISIBLE
        drawer.alpha = (0.3f + 0.7f * clamped.coerceAtMost(1f))
        drawer.translationX = -drawerW + (clamped * drawerW * 0.85f)
        drawer.scaleY = 0.88f + 0.14f * clamped.coerceAtMost(1f)
    }

    private fun hidePreviewDrawer(state: EdgeSlideState) {
        state.previewDrawer?.let { v ->
            val w = v.width.toFloat().coerceAtLeast(100f)
            v.animate()
                .alpha(0f)
                .translationX(-w)
                .setDuration(150)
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
                        try {
                            val controller = BrowserOverlayController(activity, contentRoot)
                            browserControllers[activity] = controller
                            controller.mount()
                        } catch (t: Throwable) {
                            XposedBridge.log("[IG-Browser] Failed mounting BrowserOverlayController: ${t.message}")
                        }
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
