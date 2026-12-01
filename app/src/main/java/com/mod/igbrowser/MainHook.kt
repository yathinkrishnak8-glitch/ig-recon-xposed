package com.mod.igbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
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
        private const val EXTRA_FRAGMENT_NAME = "fragment_name"
        private const val EXTRA_BYPASS_LINK_PROMPT = "IG_BROWSER_BYPASS_LINK_PROMPT"

        private const val HANDLE_STRIP_TAG = "ig_browser_left_edge_strip"
        private const val GEMINI_PILL_TAG = "ig_browser_gemini_trigger_pill"
        private const val MINI_PLAYER_TAG = "ig_browser_dm_mini_player"
        private const val GEMINI_MENU_ROW_TAG = "ig_browser_gemini_popup_row"

        private const val EDGE_ZONE_RATIO = 0.20f
        private const val TRIGGER_DRAG_RATIO = 0.14f
        private const val TRIGGER_FLING_VELOCITY = 600f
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
        var geminiPill: LinearLayout? = null
        var miniPlayerView: LinearLayout? = null
        var miniPlayerTitle: TextView? = null
        var miniPlayerSubtitle: TextView? = null
        var miniPlayerPlayPauseBtn: ImageView? = null
        var mediaListener: (() -> Unit)? = null
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
    }

    private val dmActivities = WeakHashMap<Activity, EdgeSlideState>()
    private val browserControllers = WeakHashMap<Activity, BrowserOverlayController>()
    private val geminiOverlays = WeakHashMap<Activity, GeminiChatOverlay>()

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (lpparam.processName != TARGET_PACKAGE) return

        hookDmActivities()
        hookLinkLaunchesFromDm()
        hookDmAttachmentPopup()
        hookNotificationsForDynamicIsland()
    }

    private fun isDmActivity(activity: Activity): Boolean {
        return try {
            val className = activity.javaClass.name
            if (className == MODAL_ACTIVITY_CLASS) {
                val fragmentName = activity.intent?.getStringExtra(EXTRA_FRAGMENT_NAME) ?: return false
                fragmentName.contains("direct", ignoreCase = true)
            } else {
                className.contains("Direct", ignoreCase = true)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractHttpUrlFromIntent(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.getBooleanExtra(EXTRA_BYPASS_LINK_PROMPT, false)) return null

        val dataUrl = intent.dataString
        if (!dataUrl.isNullOrBlank() && (dataUrl.startsWith("http://") || dataUrl.startsWith("https://"))) {
            return dataUrl
        }

        val comp = intent.component?.className ?: ""
        if (comp.contains("BrowserLite", ignoreCase = true)) {
            val extraUrl = try {
                intent.getStringExtra("BrowserLiteIntent.EXTRA_URL")
                    ?: intent.getStringExtra("url")
            } catch (_: Throwable) {
                null
            }
            if (!extraUrl.isNullOrBlank() && (extraUrl.startsWith("http://") || extraUrl.startsWith("https://"))) {
                return extraUrl
            }
        }
        return null
    }

    private fun hookLinkLaunchesFromDm() {
        try {
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "startActivityForResult",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (!dmActivities.containsKey(activity)) return
                        val intent = param.args?.firstOrNull { it is Intent } as? Intent ?: return
                        val url = extractHttpUrlFromIntent(intent) ?: return

                        param.result = null
                        activity.runOnUiThread {
                            showOpenLinkDialog(activity, url, intent)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking startActivityForResult: ${t.message}")
        }
    }

    private fun showOpenLinkDialog(activity: Activity, url: String, originalIntent: Intent) {
        if (activity.isFinishing || activity.isDestroyed) return
        val options = arrayOf(
            "Open in IG Browser",
            "Open in PiP Mini Window",
            "Instagram Default"
        )
        AlertDialog.Builder(activity)
            .setTitle(url.take(64))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openUrlInOverlay(activity, url, asPip = false)
                    1 -> openUrlInOverlay(activity, url, asPip = true)
                    2 -> {
                        originalIntent.putExtra(EXTRA_BYPASS_LINK_PROMPT, true)
                        activity.startActivity(originalIntent)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun hookDmAttachmentPopup() {
        val injectIntoPopup = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val popup = param.thisObject as? PopupWindow ?: return
                val content = popup.contentView ?: return
                val act = dmActivities.keys.firstOrNull { !it.isFinishing && !it.isDestroyed } ?: return
                content.post {
                    try {
                        maybeInjectGeminiOptionIntoMenu(act, popup, content)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        try {
            XposedBridge.hookAllMethods(PopupWindow::class.java, "showAsDropDown", injectIntoPopup)
            XposedBridge.hookAllMethods(PopupWindow::class.java, "showAtLocation", injectIntoPopup)
        } catch (_: Throwable) {
        }
    }

    private fun maybeInjectGeminiOptionIntoMenu(activity: Activity, popup: PopupWindow, root: View) {
        if (root.findViewWithTag<View>(GEMINI_MENU_ROW_TAG) != null) return
        val texts = mutableListOf<String>()
        collectSmallTexts(root, texts)
        val hasDmTools = texts.any { it.equals("Poll", ignoreCase = true) || it.equals("Draw", ignoreCase = true) }
        if (!hasDmTools) return

        val group = findLinearLayoutContainer(root) ?: return
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val row = LinearLayout(activity).apply {
            tag = GEMINI_MENU_ROW_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                popup.dismiss()
                openGeminiPanel(activity)
            }
        }
        val icon = ImageView(activity).apply {
            setImageDrawable(AiSparkleDrawable(density, Color.parseColor("#5E8BFF")))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(14) }
        }
        val label = TextView(activity).apply {
            text = "Gemini"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        row.addView(icon)
        row.addView(label)
        group.addView(row)
    }

    private fun collectSmallTexts(v: View, out: MutableList<String>) {
        if (v is TextView) {
            v.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectSmallTexts(v.getChildAt(i) ?: continue, out)
            }
        }
    }

    private fun findLinearLayoutContainer(v: View): LinearLayout? {
        if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL && v.childCount >= 2) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findLinearLayoutContainer(v.getChildAt(i) ?: continue)
                if (found != null) return found
            }
        }
        return null
    }

    private fun hookNotificationsForDynamicIsland() {
        try {
            XposedBridge.hookAllMethods(
                NotificationManager::class.java,
                "notify",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activeController = browserControllers.values.firstOrNull {
                            it.isVisible() && !it.isInPip()
                        } ?: return

                        val nm = param.thisObject as? NotificationManager
                        val notification = param.args?.firstOrNull { it is Notification } as? Notification ?: return

                        val channelId = notification.channelId ?: ""
                        val lowerChannel = channelId.lowercase()
                        if (lowerChannel.contains("reel") ||
                            lowerChannel.contains("video") ||
                            lowerChannel.contains("live") ||
                            lowerChannel.contains("comment") ||
                            lowerChannel.contains("like") ||
                            lowerChannel.contains("follow") ||
                            lowerChannel.contains("marketing") ||
                            lowerChannel.contains("muted") ||
                            lowerChannel.contains("silent")
                        ) {
                            return
                        }

                        if (nm != null && channelId.isNotEmpty()) {
                            try {
                                val channel = nm.getNotificationChannel(channelId)
                                if (channel != null && channel.importance <= NotificationManager.IMPORTANCE_MIN) {
                                    return
                                }
                            } catch (_: Throwable) {
                            }
                        }

                        val extras = notification.extras ?: return
                        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                        if (title.isEmpty() || text.isEmpty()) return

                        val lowerText = text.lowercase()
                        if (lowerText.contains("sent a reel") ||
                            lowerText.contains("shared a reel") ||
                            lowerText.contains("reel")
                        ) {
                            return
                        }

                        activeController.showDynamicIslandNotification(title, text)
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed hooking NotificationManager.notify: ${t.message}")
        }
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
                            installGeminiPill(state)
                            attachMiniPlayerListener(state)
                            updateDmMiniPlayer(state)
                        } else {
                            dmActivities.remove(activity)?.let { detachMiniPlayerListener(it) }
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
                "onPause",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        dmActivities[activity]?.let { detachMiniPlayerListener(it) }
                        if (browserControllers.containsKey(activity)) {
                            BrowserSessionStore.saveTabsSnapshot(activity)
                        }
                    }
                }
            )
        } catch (_: Throwable) {
        }

        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "dispatchTouchEvent",
                MotionEvent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (browserControllers[activity]?.isVisible() == true) return
                        if (geminiOverlays[activity]?.isVisible() == true) return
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
                "dispatchKeyEvent",
                KeyEvent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val event = param.args[0] as? KeyEvent ?: return
                        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                            val gem = geminiOverlays[activity]
                            if (gem != null && gem.isVisible()) {
                                gem.hide()
                                param.result = true
                                return
                            }
                            val controller = browserControllers[activity] ?: return
                            if (controller.isVisible() && !controller.isInPip() && controller.handleBackPressed()) {
                                param.result = true
                            }
                        }
                    }
                }
            )
        } catch (_: Throwable) {
        }

        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onBackPressed",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val gem = geminiOverlays[activity]
                        if (gem != null && gem.isVisible()) {
                            gem.hide()
                            param.result = null
                            return
                        }
                        val controller = browserControllers[activity] ?: return
                        if (controller.handleBackPressed()) {
                            param.result = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {
        }

        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onDestroy",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val state = dmActivities.remove(activity)
                        if (state != null) {
                            detachMiniPlayerListener(state)
                            state.velocityTracker?.recycle()
                            state.velocityTracker = null
                        }
                        geminiOverlays.remove(activity)?.destroy()
                        browserControllers.remove(activity)?.destroy()
                    }
                }
            )
        } catch (_: Throwable) {
        }
    }

    private fun attachMiniPlayerListener(state: EdgeSlideState) {
        if (state.mediaListener != null) return
        val listener: () -> Unit = { updateDmMiniPlayer(state) }
        state.mediaListener = listener
        MediaSessionHelper.addListener(listener)
    }

    private fun detachMiniPlayerListener(state: EdgeSlideState) {
        state.mediaListener?.let {
            MediaSessionHelper.removeListener(it)
            state.mediaListener = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun updateDmMiniPlayer(state: EdgeSlideState) {
        val activity = state.activity
        if (activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView as? FrameLayout ?: return

        val overlayVisible = browserControllers[activity]?.isVisible() == true
        val shouldShow = MediaSessionHelper.hasMedia && !overlayVisible

        if (!shouldShow) {
            state.miniPlayerView?.visibility = View.GONE
            return
        }

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        var bar = state.miniPlayerView ?: decor.findViewWithTag<LinearLayout>(MINI_PLAYER_TAG)
        if (bar == null) {
            bar = LinearLayout(activity).apply {
                tag = MINI_PLAYER_TAG
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(6), dp(8), dp(6))
                elevation = 20f * density
                background = GradientDrawable().apply {
                    cornerRadius = 22f * density
                    setColor(Color.parseColor("#EB14161E"))
                    setStroke(dp(1), Color.parseColor("#555E8BFF"))
                }
            }

            // Music badge
            val badge = FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 12f * density
                    setColor(Color.parseColor("#2E5E8BFF"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) }
            }
            val eqDot = View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#5E8BFF"))
                }
                layoutParams = FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER)
            }
            badge.addView(eqDot)
            bar.addView(badge)

            // Title + Artist stack (tap to reopen playing browser tab)
            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val controller = ensureController(activity, startVisible = false) ?: return@setOnClickListener
                    controller.switchToPlayingTab()
                    updateDmMiniPlayer(state)
                }
            }
            val titleTv = TextView(activity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val subTv = TextView(activity).apply {
                setTextColor(Color.parseColor("#9BA1A6"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            state.miniPlayerTitle = titleTv
            state.miniPlayerSubtitle = subTv
            textCol.addView(titleTv)
            textCol.addView(subTv)
            bar.addView(textCol)

            // -10s button
            val rewBtn = TextView(activity).apply {
                text = "-10"
                setTextColor(Color.parseColor("#C8CDD6"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { MediaSessionHelper.seekBy(-10) }
            }
            bar.addView(rewBtn)

            // Circular Play/Pause button
            val ppBtn = ImageView(activity).apply {
                setPadding(dp(7), dp(7), dp(7), dp(7))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#5E8BFF"))
                }
                setOnClickListener { MediaSessionHelper.togglePlayPause() }
            }
            state.miniPlayerPlayPauseBtn = ppBtn
            bar.addView(ppBtn, LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })

            // +10s button
            val fwdBtn = TextView(activity).apply {
                text = "+10"
                setTextColor(Color.parseColor("#C8CDD6"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { MediaSessionHelper.seekBy(10) }
            }
            bar.addView(fwdBtn)

            // Close (×) button
            val closeBtn = ImageView(activity).apply {
                setImageDrawable(CloseDrawable(density, Color.parseColor("#9BA1A6")))
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { MediaSessionHelper.stopMedia() }
            }
            bar.addView(closeBtn, LinearLayout.LayoutParams(dp(26), dp(26)))

            // Swipe left on mini-player to stop & dismiss
            var downX = 0f
            bar.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downX
                        if (dx < -dp(12)) {
                            v.translationX = dx
                            v.alpha = (1f + dx / dp(140)).coerceIn(0.2f, 1f)
                            true
                        } else {
                            false
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val dx = ev.rawX - downX
                        if (dx < -dp(80)) {
                            MediaSessionHelper.stopMedia()
                            v.translationX = 0f
                            v.alpha = 1f
                            true
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(120).start()
                            false
                        }
                    }
                    else -> false
                }
            }

            val resId = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusBarH = if (resId > 0) activity.resources.getDimensionPixelSize(resId) else dp(28)
            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = statusBarH + dp(52)
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
            decor.addView(bar, lp)
            state.miniPlayerView = bar
        }

        state.miniPlayerView = bar
        bar.visibility = View.VISIBLE
        bar.translationX = 0f
        bar.alpha = 1f
        state.miniPlayerTitle?.text = MediaSessionHelper.title.ifBlank { "Playing Media" }
        val statusText = if (MediaSessionHelper.isPlaying) "Playing" else "Paused"
        val artistText = MediaSessionHelper.artist.ifBlank { "IG Browser" }
        state.miniPlayerSubtitle?.text = "$artistText • $statusText"
        state.miniPlayerPlayPauseBtn?.setImageDrawable(
            if (MediaSessionHelper.isPlaying) PauseDrawable(density, Color.WHITE) else PlayDrawable(Color.WHITE)
        )
    }

    private fun installGeminiPill(state: EdgeSlideState) {
        val decor = state.activity.window?.decorView as? FrameLayout ?: return
        if (decor.findViewWithTag<View>(GEMINI_PILL_TAG) != null) return

        val density = state.activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val pill = LinearLayout(state.activity).apply {
            tag = GEMINI_PILL_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(5), dp(8), dp(5))
            elevation = 14f * density
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(0f, 0f, 16f * density, 16f * density, 16f * density, 16f * density, 0f, 0f)
                setColor(Color.parseColor("#CC14161D"))
                setStroke(dp(1), Color.parseColor("#555E8BFF"))
            }
            setOnClickListener { openGeminiPanel(state.activity) }
        }
        val icon = ImageView(state.activity).apply {
            setImageDrawable(AiSparkleDrawable(density, Color.parseColor("#7AA2FF")))
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
        }
        pill.addView(icon)

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL
        ).apply {
            topMargin = -dp(168)
        }

        decor.post {
            if (decor.findViewWithTag<View>(GEMINI_PILL_TAG) == null &&
                !state.activity.isFinishing && !state.activity.isDestroyed
            ) {
                decor.addView(pill, lp)
                state.geminiPill = pill
            }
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
                    val maxH = dp(200).coerceAtMost(height)
                    val topY = ((height - maxH) / 2).coerceAtLeast(0)
                    systemGestureExclusionRects = listOf(Rect(0, topY, width, topY + maxH))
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
                setColor(Color.parseColor("#88FFFFFF"))
                setStroke(dp(1), Color.parseColor("#33000000"))
            }
        }
        val pillLp = FrameLayout.LayoutParams(dp(4), dp(64), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(3)
        }
        strip.addView(pill, pillLp)

        strip.setOnTouchListener { _, event ->
            if (browserControllers[state.activity]?.isVisible() == true) return@setOnTouchListener false
            handleEdgeTouch(state, event, fromStrip = true)
            true
        }

        val stripLp = FrameLayout.LayoutParams(dp(32), dp(280), Gravity.START or Gravity.CENTER_VERTICAL)

        decor.post {
            if (decor.findViewWithTag<View>(HANDLE_STRIP_TAG) == null &&
                !state.activity.isFinishing && !state.activity.isDestroyed
            ) {
                decor.addView(strip, stripLp)
                state.handleStrip = strip
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && decor.width > 0 && decor.height > 0) {
                    val cy = decor.height / 2
                    val halfH = dp(100)
                    decor.systemGestureExclusionRects = listOf(
                        Rect(0, (cy - halfH).coerceAtLeast(0), dp(52), (cy + halfH).coerceAtMost(decor.height))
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
                        openCurvyBrowserOverlay(state.activity)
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
                .setDuration(100)
                .withEndAction { v.visibility = View.GONE }
                .start()
        }
    }

    private fun openGeminiPanel(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        try {
            var gem = geminiOverlays[activity]
            if (gem == null) {
                val contentRoot = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
                gem = GeminiChatOverlay(activity, contentRoot)
                geminiOverlays[activity] = gem
            }
            gem.show()
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed opening Gemini panel: ${t.message}")
        }
    }

    private fun ensureController(activity: Activity, startVisible: Boolean = true): BrowserOverlayController? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val existing = browserControllers[activity]
        if (existing != null) return existing

        val contentRoot = activity.findViewById<FrameLayout>(android.R.id.content) ?: return null
        val controller = BrowserOverlayController(activity, contentRoot) {
            browserControllers[activity]?.hide()
            dmActivities[activity]?.let { updateDmMiniPlayer(it) }
        }
        browserControllers[activity] = controller
        controller.mount(startVisible = startVisible)
        return controller
    }

    private fun openCurvyBrowserOverlay(activity: Activity) {
        try {
            val controller = ensureController(activity, startVisible = true) ?: return
            controller.show()
            dmActivities[activity]?.let { updateDmMiniPlayer(it) }
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed opening browser overlay: ${t.message}")
        }
    }

    private fun openUrlInOverlay(activity: Activity, url: String, asPip: Boolean) {
        try {
            val controller = ensureController(activity, startVisible = true) ?: return
            controller.openUrl(url, asPip)
            dmActivities[activity]?.let { updateDmMiniPlayer(it) }
        } catch (t: Throwable) {
            XposedBridge.log("[IG-Browser] Failed opening URL in overlay: ${t.message}")
        }
    }
}
