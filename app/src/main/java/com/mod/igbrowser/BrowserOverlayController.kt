package com.mod.igbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.MutableContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class BrowserOverlayController(
    private val activity: Activity,
    private val contentRoot: FrameLayout,
    private val onCloseRequested: (() -> Unit)? = null
) {
    companion object {
        const val OVERLAY_ROOT_TAG = "ig_curvy_browser_root"
        private const val PREFS_NAME = BrowserSessionStore.PREFS_NAME
        private const val KEY_THEME_INDEX = BrowserSessionStore.KEY_THEME_INDEX
        private const val KEY_ORIENTATION = BrowserSessionStore.KEY_ORIENTATION
        private const val KEY_HISTORY_ENABLED = BrowserSessionStore.KEY_HISTORY_ENABLED
        private const val KEY_COOKIES_ENABLED = BrowserSessionStore.KEY_COOKIES_ENABLED
        private const val MAX_HISTORY_ITEMS = BrowserSessionStore.MAX_HISTORY_ITEMS
        private const val MAX_LIVE_BACKGROUND_TABS = 3
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }

    private val density = activity.resources.displayMetrics.density
    private val prefs = activity.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val fastInterp = DecelerateInterpolator(1.6f)
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.US)

    private var themeIndex = prefs.getInt(KEY_THEME_INDEX, 0).coerceIn(0, BrowserThemes.ALL.lastIndex)
    private val theme: BrowserTheme get() = BrowserThemes.ALL[themeIndex]

    private var orientationMode = prefs.getInt(KEY_ORIENTATION, 0)
    private var savedActivityOrientation: Int = activity.requestedOrientation
    private var isFullscreen = false
    private var isPipMode = false
    private var isOverlayVisible = false
    private var historyEnabled = prefs.getBoolean(KEY_HISTORY_ENABLED, true)
    private var cookiesEnabled = prefs.getBoolean(KEY_COOKIES_ENABLED, true)

    private val tabs: MutableList<BrowserTab> get() = BrowserSessionStore.tabs
    private var activeTabIndex: Int
        get() = BrowserSessionStore.activeTabIndex
        set(value) { BrowserSessionStore.activeTabIndex = value }
    private var isIncognitoMode: Boolean
        get() = BrowserSessionStore.isIncognitoMode
        set(value) { BrowserSessionStore.isIncognitoMode = value }
    private var forceDarkWeb: Boolean
        get() = BrowserSessionStore.forceDarkWeb
        set(value) { BrowserSessionStore.forceDarkWeb = value }
    private val bookmarks: MutableList<BookmarkItem> get() = BrowserSessionStore.bookmarks
    private val history: MutableList<HistoryItem> get() = BrowserSessionStore.history

    // Views
    private lateinit var rootContainer: FrameLayout
    private lateinit var mainColumn: LinearLayout
    private lateinit var capsuleWrapper: FrameLayout
    private lateinit var capsuleBar: LinearLayout
    private lateinit var backIcon: ChevronLeftDrawable
    private lateinit var homeIcon: HomeDrawable
    private lateinit var expandIcon: ExpandDrawable
    private lateinit var toDmIcon: ChevronRightDrawable
    private lateinit var moreIcon: MoreDotsDrawable
    private lateinit var urlInput: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var stageContainer: FrameLayout

    // Homepage (AI Search + Incognito + Recent Chips + Bookmarks)
    private lateinit var homeScrollView: ScrollView
    private lateinit var homeContent: LinearLayout
    private lateinit var homeAiCard: LinearLayout
    private lateinit var aiSparkleIcon: AiSparkleDrawable
    private lateinit var homeAiInput: EditText
    private lateinit var aiGoBtn: TextView
    private lateinit var incognitoBtn: ImageView
    private lateinit var incognitoIcon: IncognitoDrawable
    private lateinit var incognitoBanner: TextView
    private lateinit var recentHeader: TextView
    private lateinit var recentScroll: HorizontalScrollView
    private lateinit var recentRow: LinearLayout
    private lateinit var homeHeaderTitle: TextView
    private lateinit var homeHeaderSub: TextView
    private lateinit var bookmarksGrid: GridLayout

    // Fullscreen Exit Pill
    private lateinit var exitFullscreenPill: LinearLayout
    private lateinit var exitFullscreenIcon: CollapseDrawable
    private lateinit var exitFullscreenLabel: TextView

    // PiP Chrome
    private lateinit var pipTopBar: LinearLayout
    private lateinit var pipTitleView: TextView
    private lateinit var pipExpandIcon: ExpandDrawable
    private lateinit var pipCloseIcon: CloseDrawable
    private lateinit var pipResizeHandle: ImageView
    private lateinit var pipResizeIcon: ResizeGripDrawable

    // Dynamic Island Notification Pill
    private lateinit var islandPill: LinearLayout
    private lateinit var islandAvatar: TextView
    private lateinit var islandSender: TextView
    private lateinit var islandMessage: TextView
    private var islandHideRunnable: Runnable? = null

    fun mount(startVisible: Boolean = true) {
        BrowserSessionStore.ensureLoaded(activity)
        buildUi()
        if (tabs.isEmpty()) {
            val saved = BrowserSessionStore.getRestorableTabSpecs(activity)
            if (saved.isNotEmpty()) {
                saved.forEachIndexed { idx, (tTitle, tUrl, tHome) ->
                    val tab = createNewTab(switchTo = idx == 0, openHome = tHome || tUrl.isBlank(), incognito = false)
                    tab.title = tTitle
                    tab.url = tUrl
                    if (!tHome && tUrl.isNotBlank()) {
                        tab.webView.loadUrl(tUrl)
                    }
                }
            } else {
                createNewTab(switchTo = true, openHome = true, incognito = false)
            }
        } else {
            tabs.forEach { tab ->
                val wasPlaying = MediaSessionHelper.isPlaying && tab.id == MediaSessionHelper.activeTabId
                tab.mutableContext.baseContext = activity
                if (tab.webView.parent !== stageContainer) {
                    (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
                    stageContainer.addView(tab.webView)
                }
                bindWebViewClients(tab)
                if (wasPlaying) {
                    tab.webView.postDelayed({
                        if (MediaSessionHelper.isPlaying && tab.id == MediaSessionHelper.activeTabId) {
                            MediaSessionHelper.play()
                        }
                    }, 120L)
                }
            }
            activeTabIndex = activeTabIndex.coerceIn(0, tabs.lastIndex)
            switchToTab(activeTabIndex)
        }
        applyTheme()
        if (startVisible) {
            show()
        } else {
            rootContainer.visibility = View.INVISIBLE
            rootContainer.isClickable = false
            rootContainer.isFocusable = false
        }
    }

    fun isVisible(): Boolean = isOverlayVisible
    fun isInPip(): Boolean = isPipMode

    fun openUrl(url: String, asPip: Boolean = false) {
        if (!isOverlayVisible) show()
        loadUrlInActiveTab(url)
        if (asPip) setPipMode(true)
    }

    fun switchToPlayingTab() {
        val playingId = MediaSessionHelper.activeTabId
        val idx = tabs.indexOfFirst { it.id == playingId }
        if (idx >= 0) {
            switchToTab(idx)
        }
        show()
    }

    fun show() {
        if (isOverlayVisible) {
            if (isPipMode) setPipMode(false)
            return
        }
        isOverlayVisible = true
        savedActivityOrientation = activity.requestedOrientation
        applyOrientationMode()

        rootContainer.visibility = View.VISIBLE
        rootContainer.isClickable = !isPipMode
        rootContainer.isFocusable = !isPipMode

        if (isPipMode) {
            rootContainer.alpha = 1f
            rootContainer.translationX = 0f
            return
        }

        val width = activity.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(300f)
        rootContainer.alpha = 1f
        rootContainer.translationX = -width
        rootContainer.animate()
            .translationX(0f)
            .setDuration(160L)
            .setInterpolator(fastInterp)
            .start()
        rootContainer.requestFocus()
    }

    fun hide() {
        if (!isOverlayVisible) return
        isOverlayVisible = false
        hideKeyboard()
        if (isFullscreen) setFullscreen(false)
        activity.requestedOrientation = savedActivityOrientation
        flushCookies()
        BrowserSessionStore.saveTabsSnapshot(activity)

        if (isPipMode) {
            rootContainer.visibility = View.INVISIBLE
            rootContainer.isClickable = false
            rootContainer.isFocusable = false
            return
        }

        val width = activity.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(300f)
        rootContainer.isClickable = false
        rootContainer.isFocusable = false
        rootContainer.animate()
            .translationX(-width)
            .setDuration(140L)
            .setInterpolator(fastInterp)
            .withEndAction {
                if (!isOverlayVisible) {
                    rootContainer.visibility = View.INVISIBLE
                }
            }
            .start()
    }

    fun handleBackPressed(): Boolean {
        if (!isOverlayVisible) return false
        if (isPipMode) return false
        if (isFullscreen) {
            setFullscreen(false)
            return true
        }
        val tab = currentTab()
        if (tab != null && !tab.showingHome && tab.webView.canGoBack()) {
            tab.webView.goBack()
            return true
        }
        if (tab != null && !tab.showingHome) {
            switchToHome()
            return true
        }
        closeBrowserToDm()
        return true
    }

    fun showDynamicIslandNotification(sender: String, message: String) {
        if (!isOverlayVisible || isPipMode) return
        rootContainer.post {
            if (!isOverlayVisible) return@post
            islandHideRunnable?.let { islandPill.removeCallbacks(it) }

            islandAvatar.text = sender.firstOrNull()?.uppercaseChar()?.toString() ?: "M"
            islandSender.text = sender
            islandMessage.text = message

            islandPill.visibility = View.VISIBLE
            islandPill.alpha = 0f
            islandPill.scaleX = 0.82f
            islandPill.scaleY = 0.82f
            islandPill.translationY = -dpf(18f)
            islandPill.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(fastInterp)
                .start()

            val hideTask = Runnable {
                islandPill.animate()
                    .alpha(0f)
                    .scaleX(0.88f)
                    .scaleY(0.88f)
                    .translationY(-dpf(14f))
                    .setDuration(150L)
                    .withEndAction { islandPill.visibility = View.GONE }
                    .start()
            }
            islandHideRunnable = hideTask
            islandPill.postDelayed(hideTask, 4500L)
        }
    }

    fun destroy() {
        flushCookies()
        BrowserSessionStore.saveTabsSnapshot(activity)
        islandHideRunnable?.let { islandPill.removeCallbacks(it) }
        // Detach WebViews cleanly WITHOUT destroying them ONLY if they still belong to this stageContainer!
        tabs.forEach { tab ->
            try {
                if (tab.mutableContext.baseContext === activity) {
                    tab.mutableContext.baseContext = activity.applicationContext
                }
                if (tab.webView.parent === stageContainer) {
                    stageContainer.removeView(tab.webView)
                }
            } catch (_: Throwable) {
            }
        }
        try {
            if (rootContainer.parent === contentRoot) {
                contentRoot.removeView(rootContainer)
            }
        } catch (_: Throwable) {
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density
    private fun currentTab(): BrowserTab? = tabs.getOrNull(activeTabIndex)

    private fun flushCookies() {
        try {
            if (cookiesEnabled) {
                CookieManager.getInstance().flush()
            }
        } catch (_: Throwable) {
        }
    }

    private fun trimBackgroundTabMemory() {
        val backgroundTabs = tabs.filterIndexed { i, t ->
            i != activeTabIndex && !t.showingHome && !t.isSuspended && t.id != MediaSessionHelper.activeTabId
        }
        if (backgroundTabs.size <= MAX_LIVE_BACKGROUND_TABS) return
        val toSuspend = backgroundTabs.sortedBy { it.lastActiveAt }
            .take(backgroundTabs.size - MAX_LIVE_BACKGROUND_TABS)
        toSuspend.forEach { tab ->
            try {
                val bundle = Bundle()
                tab.webView.saveState(bundle)
                tab.savedState = bundle
                tab.isSuspended = true
                tab.webView.onPause()
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureTabResumed(tab: BrowserTab) {
        tab.lastActiveAt = System.currentTimeMillis()
        if (tab.isSuspended) {
            tab.isSuspended = false
            try {
                tab.webView.onResume()
                tab.savedState?.let { tab.webView.restoreState(it) }
                tab.savedState = null
            } catch (_: Throwable) {
            }
        }
    }

    private fun buildUi() {
        rootContainer = FrameLayout(activity).apply {
            tag = OVERLAY_ROOT_TAG
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            elevation = dpf(24f)
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && isOverlayVisible && !isPipMode) {
                    handleBackPressed()
                } else {
                    false
                }
            }
        }

        mainColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        buildPipTopBar()
        mainColumn.addView(pipTopBar)

        capsuleWrapper = FrameLayout(activity).apply {
            setPadding(dp(10), getTopSafePadding(), dp(10), dp(8))
        }

        capsuleBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
            elevation = dpf(6f)
        }

        // Swipe down on capsule bar -> PiP Mini Window
        var capDownY = 0f
        capsuleWrapper.setOnTouchListener { _, ev ->
            if (isPipMode) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    capDownY = ev.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.rawY - capDownY > dp(36)) {
                        setPipMode(true)
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        backIcon = ChevronLeftDrawable(density, theme.text)
        homeIcon = HomeDrawable(density, theme.text)
        expandIcon = ExpandDrawable(density, theme.text)
        toDmIcon = ChevronRightDrawable(density, theme.text)
        moreIcon = MoreDotsDrawable(density, theme.text)

        // 1. Back in Page (<), long-press shows tab back/forward history
        val btnBack = makeIconButton(backIcon) {
            val tab = currentTab()
            if (tab != null && !tab.showingHome && tab.webView.canGoBack()) {
                tab.webView.goBack()
            } else if (tab != null && !tab.showingHome) {
                switchToHome()
            }
        }.apply {
            setOnLongClickListener {
                showTabBackForwardDialog()
                true
            }
        }

        // 2. Home
        val btnHome = makeIconButton(homeIcon) {
            switchToHome()
        }

        // 3. URL / Search input
        urlInput = EditText(activity).apply {
            hint = "Search or enter URL"
            setSingleLine(true)
            background = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, actionId, event ->
                val isGo = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isGo) {
                    navigateToInput(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        val urlParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        // 4. Fullscreen Game Expand
        val btnExpand = makeIconButton(expandIcon) { setFullscreen(true) }

        // 5. Return to DM (>) between Fullscreen and 3-Dots
        val btnToDm = makeIconButton(toDmIcon) { closeBrowserToDm() }

        // 6. 3-Dots Menu
        val btnMore = makeIconButton(moreIcon) { showMenuDialog() }

        capsuleBar.addView(btnBack)
        capsuleBar.addView(btnHome)
        capsuleBar.addView(urlInput, urlParams)
        capsuleBar.addView(btnExpand)
        capsuleBar.addView(btnToDm)
        capsuleBar.addView(btnMore)

        capsuleWrapper.addView(
            capsuleBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
        )

        progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
        }

        stageContainer = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        buildHomeView()
        stageContainer.addView(homeScrollView)

        mainColumn.addView(capsuleWrapper)
        mainColumn.addView(progressBar)
        mainColumn.addView(stageContainer)
        rootContainer.addView(mainColumn)

        buildFullscreenExitPill()
        rootContainer.addView(exitFullscreenPill)

        buildPipResizeHandle()
        rootContainer.addView(pipResizeHandle)

        buildDynamicIslandPill()
        rootContainer.addView(islandPill)

        contentRoot.addView(rootContainer)
    }

    private fun buildPipTopBar() {
        pipExpandIcon = ExpandDrawable(density, Color.WHITE)
        pipCloseIcon = CloseDrawable(density, Color.WHITE)

        pipTopBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34))
        }

        pipTitleView = TextView(activity).apply {
            text = "Mini Browser"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val expandBtn = ImageView(activity).apply {
            setImageDrawable(pipExpandIcon)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener { setPipMode(false) }
        }

        val closeBtn = ImageView(activity).apply {
            setImageDrawable(pipCloseIcon)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener {
                setPipMode(false)
                hide()
            }
        }

        pipTopBar.addView(pipTitleView)
        pipTopBar.addView(expandBtn)
        pipTopBar.addView(closeBtn)

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        pipTopBar.setOnTouchListener { _, event ->
            if (!isPipMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = rootContainer.x
                    startY = rootContainer.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxX = (contentRoot.width - rootContainer.width).toFloat().coerceAtLeast(0f)
                    val maxY = (contentRoot.height - rootContainer.height).toFloat().coerceAtLeast(0f)
                    rootContainer.x = (startX + (event.rawX - downRawX)).coerceIn(0f, maxX)
                    rootContainer.y = (startY + (event.rawY - downRawY)).coerceIn(0f, maxY)
                    true
                }
                else -> false
            }
        }
    }

    private fun buildPipResizeHandle() {
        pipResizeIcon = ResizeGripDrawable(density, Color.WHITE)
        pipResizeHandle = ImageView(activity).apply {
            setImageDrawable(pipResizeIcon)
            visibility = View.GONE
            setPadding(dp(4), dp(4), dp(4), dp(4))
            elevation = dpf(14f)
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.BOTTOM or Gravity.END)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startW = 0
        var startH = 0
        pipResizeHandle.setOnTouchListener { _, event ->
            if (!isPipMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startW = rootContainer.width
                    startH = rootContainer.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val minW = dp(160)
                    val minH = dp(200)
                    val maxW = (contentRoot.width - rootContainer.x.toInt()).coerceAtLeast(minW)
                    val maxH = (contentRoot.height - rootContainer.y.toInt()).coerceAtLeast(minH)
                    val newW = (startW + (event.rawX - downRawX).toInt()).coerceIn(minW, maxW)
                    val newH = (startH + (event.rawY - downRawY).toInt()).coerceIn(minH, maxH)
                    val lp = rootContainer.layoutParams
                    lp.width = newW
                    lp.height = newH
                    rootContainer.layoutParams = lp
                    true
                }
                else -> false
            }
        }
    }

    private fun buildFullscreenExitPill() {
        exitFullscreenIcon = CollapseDrawable(density, Color.WHITE)
        exitFullscreenLabel = TextView(activity).apply {
            text = "Exit"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), 0, dp(2), 0)
        }
        val exitIconView = ImageView(activity).apply {
            setImageDrawable(exitFullscreenIcon)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        }
        exitFullscreenPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(6), dp(12), dp(6))
            elevation = dpf(10f)
            background = GradientDrawable().apply {
                cornerRadius = dpf(20f)
                setColor(Color.parseColor("#B3161618"))
                setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
            }
            addView(exitIconView)
            addView(exitFullscreenLabel)
            setOnClickListener { setFullscreen(false) }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(12)
            }
        }
    }

    private fun buildDynamicIslandPill() {
        islandPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(14), dp(8))
            elevation = dpf(20f)
            background = GradientDrawable().apply {
                cornerRadius = dpf(26f)
                setColor(Color.parseColor("#CC14161D"))
                setStroke(dp(1), Color.parseColor("#4DFFFFFF"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = getTopSafePadding() + dp(52)
                leftMargin = dp(20)
                rightMargin = dp(20)
            }
            setOnClickListener {
                islandPill.visibility = View.GONE
                closeBrowserToDm()
            }
        }

        islandAvatar = TextView(activity).apply {
            text = "M"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#5E8BFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        }

        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        islandSender = TextView(activity).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        islandMessage = TextView(activity).apply {
            setTextColor(Color.parseColor("#D0D4DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        textCol.addView(islandSender)
        textCol.addView(islandMessage)
        islandPill.addView(islandAvatar)
        islandPill.addView(textCol)
    }

    private fun getTopSafePadding(): Int {
        val resId = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarH = if (resId > 0) activity.resources.getDimensionPixelSize(resId) else dp(28)
        return statusBarH + dp(6)
    }

    private fun makeIconButton(drawable: android.graphics.drawable.Drawable, onClick: () -> Unit): ImageView {
        return ImageView(activity).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { onClick() }
        }
    }

    private fun buildHomeView() {
        homeScrollView = ScrollView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
        }

        homeContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(32))
        }

        // Dedicated AI Search Bar (all queries open in Google AI Search tab: udm=50)
        homeAiCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            elevation = dpf(4f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54))
        }

        aiSparkleIcon = AiSparkleDrawable(density, theme.accent)
        val aiLeadingIcon = ImageView(activity).apply {
            setImageDrawable(aiSparkleIcon)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        }

        homeAiInput = EditText(activity).apply {
            hint = "Ask Google AI..."
            setSingleLine(true)
            background = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                val isGo = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isGo) {
                    launchGoogleAiSearch(text.toString())
                    setText("")
                    true
                } else {
                    false
                }
            }
        }

        aiGoBtn = TextView(activity).apply {
            text = "AI"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                val q = homeAiInput.text.toString().trim()
                if (q.isNotEmpty()) {
                    homeAiInput.setText("")
                    launchGoogleAiSearch(q)
                } else {
                    loadUrlInActiveTab("https://www.google.com/search?udm=50")
                }
            }
        }

        incognitoIcon = IncognitoDrawable(density, theme.subtext)
        incognitoBtn = ImageView(activity).apply {
            setImageDrawable(incognitoIcon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { toggleIncognitoMode() }
        }

        homeAiCard.addView(aiLeadingIcon)
        homeAiCard.addView(homeAiInput)
        homeAiCard.addView(aiGoBtn)
        homeAiCard.addView(incognitoBtn)

        incognitoBanner = TextView(activity).apply {
            text = "Incognito Mode Active — History, cookies & cache disabled"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(12), dp(8), dp(12), 0)
            visibility = View.GONE
        }

        // Recent History Quick-Chips
        recentHeader = TextView(activity).apply {
            text = "Recent"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(16), 0, dp(6))
            visibility = View.GONE
        }
        recentRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        recentScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(recentRow)
        }

        homeHeaderTitle = TextView(activity).apply {
            text = "Bookmarks"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(18), 0, 0)
        }

        homeHeaderSub = TextView(activity).apply {
            text = "Pinned destinations"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(14))
        }

        bookmarksGrid = GridLayout(activity).apply {
            columnCount = 4
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        homeContent.addView(homeAiCard)
        homeContent.addView(incognitoBanner)
        homeContent.addView(recentHeader)
        homeContent.addView(recentScroll)
        homeContent.addView(homeHeaderTitle)
        homeContent.addView(homeHeaderSub)
        homeContent.addView(bookmarksGrid)
        homeScrollView.addView(homeContent)
    }

    private fun launchGoogleAiSearch(rawQuery: String) {
        val q = rawQuery.trim()
        hideKeyboard()
        homeAiInput.clearFocus()
        if (q.isEmpty()) return
        val aiUrl = "https://www.google.com/search?udm=50&q=${URLEncoder.encode(q, "UTF-8")}"
        loadUrlInActiveTab(aiUrl)
    }

    private fun renderRecentChips() {
        recentRow.removeAllViews()
        if (!historyEnabled || history.isEmpty() || isIncognitoMode) {
            recentHeader.visibility = View.GONE
            recentScroll.visibility = View.GONE
            return
        }
        recentHeader.visibility = View.VISIBLE
        recentScroll.visibility = View.VISIBLE

        history.take(5).forEach { item ->
            val chip = TextView(activity).apply {
                text = item.title
                setTextColor(theme.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(140)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dpf(16f)
                    setColor(theme.surface)
                    setStroke(dp(1), theme.border)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { loadUrlInActiveTab(item.url) }
            }
            recentRow.addView(chip)
        }
    }

    private fun toggleIncognitoMode() {
        isIncognitoMode = !isIncognitoMode
        val tab = currentTab()
        if (isIncognitoMode) {
            createNewTab(switchTo = true, openHome = true, incognito = true)
            Toast.makeText(activity, "Incognito tab opened", Toast.LENGTH_SHORT).show()
        } else {
            val iter = tabs.iterator()
            while (iter.hasNext()) {
                val t = iter.next()
                if (t.isIncognito && tabs.size > 1) {
                    clearWebViewIncognitoData(t.webView)
                    stageContainer.removeView(t.webView)
                    t.webView.destroy()
                    iter.remove()
                }
            }
            if (tab?.isIncognito == true) {
                tab.isIncognito = false
                clearWebViewIncognitoData(tab.webView)
            }
            activeTabIndex = activeTabIndex.coerceIn(0, tabs.lastIndex)
            switchToTab(activeTabIndex)
            Toast.makeText(activity, "Incognito mode off", Toast.LENGTH_SHORT).show()
        }
        applyTheme()
    }

    private fun clearWebViewIncognitoData(wv: WebView) {
        try {
            wv.clearHistory()
            wv.clearCache(true)
            wv.clearFormData()
        } catch (_: Throwable) {
        }
    }

    private fun renderBookmarksGrid() {
        bookmarksGrid.removeAllViews()
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val cellWidth = ((screenWidth - dp(36)) / 4).coerceAtLeast(dp(64))

        bookmarks.forEachIndexed { index, item ->
            val card = buildSquircleCard(
                label = item.title,
                monogram = item.title.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                isAddCard = false,
                cellWidth = cellWidth,
                onClick = { loadUrlInActiveTab(item.url) },
                onLongClick = { promptRemoveBookmark(index, item) }
            )
            bookmarksGrid.addView(card)
        }

        val addCard = buildSquircleCard(
            label = "Add",
            monogram = "",
            isAddCard = true,
            cellWidth = cellWidth,
            onClick = { promptPinBookmark(prefillUrl = currentTab()?.url?.takeIf { it.isNotBlank() } ?: "https://") },
            onLongClick = {}
        )
        bookmarksGrid.addView(addCard)
    }

    private fun buildSquircleCard(
        label: String,
        monogram: String,
        isAddCard: Boolean,
        cellWidth: Int,
        onClick: () -> Unit,
        onLongClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(8), dp(4), dp(12))
            layoutParams = GridLayout.LayoutParams().apply {
                width = cellWidth
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            setOnClickListener { onClick() }
            setOnLongClickListener {
                onLongClick()
                true
            }
        }

        val badgeSize = dp(52)
        val badge = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize)
            background = GradientDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(theme.surface)
                setStroke(dp(1), theme.border)
            }
        }

        if (isAddCard) {
            val plusView = ImageView(activity).apply {
                setImageDrawable(PlusDrawable(density, theme.accent))
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            }
            badge.addView(plusView)
        } else {
            val innerSize = dp(38)
            val innerBadge = TextView(activity).apply {
                text = monogram
                gravity = Gravity.CENTER
                setTextColor(theme.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = FrameLayout.LayoutParams(innerSize, innerSize, Gravity.CENTER)
                background = GradientDrawable().apply {
                    cornerRadius = dpf(14f)
                    setColor(Color.argb(36, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)))
                }
            }
            badge.addView(innerBadge)
        }

        val title = TextView(activity).apply {
            text = label
            setTextColor(theme.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(6), dp(2), 0)
        }

        card.addView(badge)
        card.addView(title)
        return card
    }

    private fun applyCookiePolicy(wv: WebView, incognito: Boolean) {
        val allowCookies = cookiesEnabled && !incognito
        CookieManager.getInstance().setAcceptCookie(allowCookies)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, allowCookies)
    }

    private fun createNewTab(switchTo: Boolean, openHome: Boolean, incognito: Boolean = isIncognitoMode): BrowserTab {
        val mCtx = MutableContextWrapper(activity)
        val wv = WebView(mCtx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = !incognito
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (incognito) {
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                @Suppress("DEPRECATION")
                settings.saveFormData = false
            } else {
                settings.cacheMode = WebSettings.LOAD_DEFAULT
            }
            applyCookiePolicy(this, incognito)
        }

        val tabId = BrowserSessionStore.nextTabId++
        MediaSessionHelper.attachBridge(activity, wv, tabId)

        val tab = BrowserTab(
            id = tabId,
            mutableContext = mCtx,
            webView = wv,
            showingHome = openHome,
            isIncognito = incognito
        )

        bindWebViewClients(tab)

        tabs.add(tab)
        stageContainer.addView(wv)
        if (switchTo) {
            switchToTab(tabs.lastIndex)
        }
        trimBackgroundTabMemory()
        return tab
    }

    private fun bindWebViewClients(tab: BrowserTab) {
        val wv = tab.webView
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url?.toString() ?: return false
                return !(u.startsWith("http://") || u.startsWith("https://") || u == "about:blank")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    tab.url = url
                    tab.title = view.title?.takeIf { it.isNotBlank() } ?: url
                    if (currentTab()?.id == tab.id && !tab.showingHome) {
                        urlInput.setText(url)
                        pipTitleView.text = tab.title
                    }
                    view.evaluateJavascript(MediaSessionHelper.MEDIA_OBSERVER_JS, null)
                    if (forceDarkWeb) {
                        applyDarkWebCss(view, true)
                    }
                    if (!tab.isIncognito) {
                        flushCookies()
                        recordHistory(tab.title, url)
                        BrowserSessionStore.saveTabsSnapshot(activity)
                    }
                }
                if (currentTab()?.id == tab.id) {
                    progressBar.visibility = View.GONE
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (currentTab()?.id != tab.id || tab.showingHome) return
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                    if (currentTab()?.id == tab.id) {
                        pipTitleView.text = title
                    }
                }
            }
        }
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val active = tabs[index]
        ensureTabResumed(active)
        isIncognitoMode = active.isIncognito
        tabs.forEachIndexed { i, t ->
            t.webView.visibility = if (i == index && !t.showingHome) View.VISIBLE else View.GONE
        }
        homeScrollView.visibility = if (active.showingHome) View.VISIBLE else View.GONE
        progressBar.visibility = View.GONE
        if (active.showingHome) {
            urlInput.setText("")
            urlInput.clearFocus()
            pipTitleView.text = "Bookmarks"
        } else {
            urlInput.setText(active.url)
            pipTitleView.text = active.title
        }
        applyTheme()
        trimBackgroundTabMemory()
    }

    private fun switchToHome() {
        val tab = currentTab() ?: return
        tab.showingHome = true
        tab.webView.visibility = View.GONE
        homeScrollView.visibility = View.VISIBLE
        progressBar.visibility = View.GONE
        urlInput.setText("")
        urlInput.clearFocus()
        pipTitleView.text = "Bookmarks"
        renderRecentChips()
        hideKeyboard()
    }

    private fun navigateToInput(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        hideKeyboard()
        urlInput.clearFocus()

        val targetUrl = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            !trimmed.contains(' ') && trimmed.contains('.') -> "https://$trimmed"
            else -> "https://www.google.com/search?udm=50&q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        loadUrlInActiveTab(targetUrl)
    }

    private fun loadUrlInActiveTab(url: String) {
        val tab = currentTab() ?: createNewTab(switchTo = true, openHome = false)
        ensureTabResumed(tab)
        tab.showingHome = false
        tab.url = url
        homeScrollView.visibility = View.GONE
        tab.webView.visibility = View.VISIBLE
        urlInput.setText(url)
        tab.webView.loadUrl(url)
    }

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(urlInput.windowToken, 0)
    }

    private fun closeBrowserToDm() {
        if (onCloseRequested != null) {
            onCloseRequested.invoke()
        } else {
            hide()
        }
    }

    private fun setPipMode(enable: Boolean) {
        isPipMode = enable
        if (enable) {
            if (isFullscreen) setFullscreen(false)
            pipTopBar.visibility = View.VISIBLE
            pipResizeHandle.visibility = View.VISIBLE
            capsuleWrapper.visibility = View.GONE
            islandPill.visibility = View.GONE

            rootContainer.isClickable = false
            rootContainer.isFocusable = false
            rootContainer.layoutParams = FrameLayout.LayoutParams(dp(230), dp(340))
            val sw = contentRoot.width.coerceAtLeast(dp(360))
            val sh = contentRoot.height.coerceAtLeast(dp(640))
            rootContainer.x = (sw - dp(246)).toFloat().coerceAtLeast(0f)
            rootContainer.y = (sh - dp(410)).toFloat().coerceAtLeast(0f)
            applyTheme()
        } else {
            pipTopBar.visibility = View.GONE
            pipResizeHandle.visibility = View.GONE
            capsuleWrapper.visibility = View.VISIBLE

            rootContainer.isClickable = true
            rootContainer.isFocusable = true
            rootContainer.x = 0f
            rootContainer.y = 0f
            rootContainer.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            applyTheme()
        }
    }

    private fun setFullscreen(enable: Boolean) {
        isFullscreen = enable
        if (isPipMode) return
        capsuleWrapper.visibility = if (enable) View.GONE else View.VISIBLE
        exitFullscreenPill.visibility = if (enable) View.VISIBLE else View.GONE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = activity.window?.insetsController
            if (enable) {
                controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller?.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            } else {
                controller?.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        } else {
            @Suppress("DEPRECATION")
            activity.window?.decorView?.systemUiVisibility = if (enable) {
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    private fun applyOrientationMode() {
        activity.requestedOrientation = when (orientationMode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    private fun orientationLabel(): String = when (orientationMode) {
        1 -> "Lock Landscape"
        2 -> "Lock Portrait"
        else -> "System Auto-Rotate"
    }

    private fun applyTheme() {
        val t = theme
        val incogAccent = Color.parseColor("#9C7BFF")
        val activeBorder = if (isIncognitoMode) incogAccent else t.border

        if (isPipMode) {
            rootContainer.background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(t.bg)
                setStroke(dp(1), activeBorder)
            }
            rootContainer.clipToOutline = true
        } else {
            rootContainer.setBackgroundColor(t.bg)
            rootContainer.clipToOutline = false
        }

        pipTopBar.setBackgroundColor(t.surface)
        pipTitleView.setTextColor(t.text)
        pipExpandIcon.strokeColor = t.text
        pipCloseIcon.strokeColor = t.text
        pipResizeIcon.strokeColor = t.subtext

        homeScrollView.setBackgroundColor(t.bg)
        recentHeader.setTextColor(t.subtext)
        homeHeaderTitle.setTextColor(t.text)
        homeHeaderSub.setTextColor(t.subtext)

        capsuleBar.background = GradientDrawable().apply {
            cornerRadius = dpf(28f)
            setColor(t.surface)
            setStroke(dp(1), activeBorder)
        }

        homeAiCard.background = GradientDrawable().apply {
            cornerRadius = dpf(28f)
            setColor(t.surface)
            setStroke(dp(1), activeBorder)
        }
        aiSparkleIcon.strokeColor = t.accent
        homeAiInput.setTextColor(t.text)
        homeAiInput.setHintTextColor(t.subtext)
        aiGoBtn.setTextColor(t.accent)
        aiGoBtn.background = GradientDrawable().apply {
            cornerRadius = dpf(14f)
            setColor(Color.argb(30, Color.red(t.accent), Color.green(t.accent), Color.blue(t.accent)))
        }

        incognitoIcon.strokeColor = if (isIncognitoMode) incogAccent else t.subtext
        incognitoBanner.setTextColor(incogAccent)
        incognitoBanner.visibility = if (isIncognitoMode) View.VISIBLE else View.GONE

        urlInput.setTextColor(t.text)
        urlInput.setHintTextColor(t.subtext)

        backIcon.strokeColor = t.text
        homeIcon.strokeColor = t.text
        expandIcon.strokeColor = t.text
        toDmIcon.strokeColor = t.text
        moreIcon.dotColor = t.text

        renderRecentChips()
        renderBookmarksGrid()
    }

    private fun showTabBackForwardDialog() {
        val tab = currentTab() ?: return
        if (tab.showingHome) return
        val list = tab.webView.copyBackForwardList()
        if (list.size == 0) return

        val items = (list.size - 1 downTo 0).map { i ->
            val item = list.getItemAtIndex(i)
            val marker = if (i == list.currentIndex) "• " else ""
            "$marker${item.title?.takeIf { it.isNotBlank() } ?: item.url}"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Tab History")
            .setItems(items) { _, which ->
                val targetIndex = (list.size - 1) - which
                val steps = targetIndex - list.currentIndex
                if (steps != 0 && tab.webView.canGoBackOrForward(steps)) {
                    tab.webView.goBackOrForward(steps)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showMenuDialog() {
        val tab = currentTab()
        val desktopLabel = if (tab?.desktopMode == true) "Desktop Site: On" else "Desktop Site: Off"
        val pipLabel = if (isPipMode) "Exit PiP Mode" else "PiP Mode (Mini Window)"
        val incogLabel = if (isIncognitoMode) "Exit Incognito" else "New Incognito Tab"
        val histLabel = "History (${if (historyEnabled) "${history.size}" else "Off"})"
        val darkWebLabel = if (forceDarkWeb) "Force Dark Web: On" else "Force Dark Web: Off"

        val items = arrayOf(
            pipLabel,
            histLabel,
            "Cookies & Site Data",
            "Orientation: ${orientationLabel()}",
            "Theme: ${theme.name}",
            "New Tab",
            incogLabel,
            "Switch Tab (${tabs.size})",
            "Close Current Tab",
            "Pin Current Page to Home",
            "Reload Page",
            desktopLabel,
            darkWebLabel
        )

        AlertDialog.Builder(activity)
            .setTitle("Browser Controls")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> setPipMode(!isPipMode)
                    1 -> showHistoryManagerDialog()
                    2 -> showSiteDataDialog()
                    3 -> showOrientationPicker()
                    4 -> {
                        themeIndex = (themeIndex + 1) % BrowserThemes.ALL.size
                        prefs.edit().putInt(KEY_THEME_INDEX, themeIndex).apply()
                        applyTheme()
                        Toast.makeText(activity, "Theme: ${theme.name}", Toast.LENGTH_SHORT).show()
                    }
                    5 -> createNewTab(switchTo = true, openHome = true, incognito = false)
                    6 -> toggleIncognitoMode()
                    7 -> showTabSwitcher()
                    8 -> closeCurrentTab()
                    9 -> promptPinBookmark(prefillUrl = tab?.url?.takeIf { it.isNotBlank() } ?: "")
                    10 -> if (tab != null && !tab.showingHome) tab.webView.reload()
                    11 -> {
                        if (tab != null) {
                            tab.desktopMode = !tab.desktopMode
                            tab.webView.settings.userAgentString = if (tab.desktopMode) DESKTOP_UA else null
                            if (!tab.showingHome) tab.webView.reload()
                            Toast.makeText(
                                activity,
                                if (tab.desktopMode) "Desktop Site enabled" else "Mobile Site enabled",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    12 -> {
                        forceDarkWeb = !forceDarkWeb
                        tabs.forEach { if (!it.showingHome) applyDarkWebCss(it.webView, forceDarkWeb) }
                        Toast.makeText(
                            activity,
                            if (forceDarkWeb) "Dark Web enabled" else "Dark Web disabled",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun showHistoryManagerDialog() {
        val toggleLabel = if (historyEnabled) "Turn History Off" else "Turn History On"
        val labels = if (history.isEmpty()) {
            arrayOf("(No browsing history)")
        } else {
            history.map { h ->
                val t = timeFormat.format(Date(h.timestamp))
                "$t • ${h.title}"
            }.toTypedArray()
        }

        AlertDialog.Builder(activity)
            .setTitle("History (${if (historyEnabled) "Recording On" else "Paused"})")
            .setItems(labels) { _, which ->
                if (history.isNotEmpty() && which in history.indices) {
                    loadUrlInActiveTab(history[which].url)
                }
            }
            .setPositiveButton(toggleLabel) { _, _ ->
                historyEnabled = !historyEnabled
                prefs.edit().putBoolean(KEY_HISTORY_ENABLED, historyEnabled).apply()
                renderRecentChips()
                Toast.makeText(
                    activity,
                    if (historyEnabled) "History recording enabled" else "History recording paused",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton("Clear All") { _, _ ->
                history.clear()
                saveHistory()
                renderRecentChips()
                Toast.makeText(activity, "History cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSiteDataDialog() {
        val options = arrayOf(
            "Cookies: ${if (cookiesEnabled) "Enabled" else "Disabled"} (Tap to toggle)",
            "Clear All Cookies & Site Data",
            "Free Background Tab Memory"
        )
        AlertDialog.Builder(activity)
            .setTitle("Cookies, Site Data & Memory")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        cookiesEnabled = !cookiesEnabled
                        prefs.edit().putBoolean(KEY_COOKIES_ENABLED, cookiesEnabled).apply()
                        tabs.forEach { applyCookiePolicy(it.webView, it.isIncognito) }
                        Toast.makeText(
                            activity,
                            if (cookiesEnabled) "Cookies enabled" else "Cookies disabled",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    1 -> {
                        try {
                            CookieManager.getInstance().removeAllCookies(null)
                            CookieManager.getInstance().flush()
                            WebStorage.getInstance().deleteAllData()
                            tabs.forEach { it.webView.clearCache(true) }
                            Toast.makeText(activity, "Cookies & site data cleared", Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                        }
                    }
                    2 -> {
                        var freed = 0
                        tabs.forEachIndexed { idx, t ->
                            if (idx != activeTabIndex && !t.showingHome && !t.isSuspended) {
                                val b = Bundle()
                                t.webView.saveState(b)
                                t.savedState = b
                                t.isSuspended = true
                                t.webView.onPause()
                                freed++
                            }
                        }
                        Toast.makeText(activity, "Suspended $freed background tab(s)", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showOrientationPicker() {
        val options = arrayOf("System Auto-Rotate", "Lock Landscape", "Lock Portrait")
        AlertDialog.Builder(activity)
            .setTitle("Orientation Mode")
            .setSingleChoiceItems(options, orientationMode) { dialog, which ->
                orientationMode = which
                prefs.edit().putInt(KEY_ORIENTATION, orientationMode).apply()
                applyOrientationMode()
                dialog.dismiss()
            }
            .show()
    }

    private fun showTabSwitcher() {
        val labels = tabs.mapIndexed { idx, t ->
            val prefix = if (idx == activeTabIndex) "• " else ""
            val tag = buildString {
                if (t.id == MediaSessionHelper.activeTabId && MediaSessionHelper.hasMedia) append("[Playing] ")
                if (t.isIncognito) append("[Incognito] ")
                if (t.isSuspended) append("[Saved] ")
            }
            val name = if (t.showingHome) "Bookmarks" else t.title
            "$prefix$tag${idx + 1}. $name"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Open Tabs (${tabs.size})")
            .setItems(labels) { _, which -> switchToTab(which) }
            .setPositiveButton("New Tab") { _, _ -> createNewTab(switchTo = true, openHome = true, incognito = false) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun applyDarkWebCss(wv: WebView, enable: Boolean) {
        val js = if (enable) {
            "(function(){var s=document.getElementById('__ig_dark');if(!s){s=document.createElement('style');s.id='__ig_dark';s.innerHTML='html{filter:invert(0.92) hue-rotate(180deg)!important;background:#111!important;}img,video,picture,canvas{filter:invert(1) hue-rotate(180deg)!important;}';document.head.appendChild(s);}})();"
        } else {
            "(function(){var s=document.getElementById('__ig_dark');if(s)s.remove();})();"
        }
        wv.evaluateJavascript(js, null)
    }

    private fun closeCurrentTab() {
        if (tabs.size <= 1) {
            val sole = currentTab()
            if (sole != null && sole.id == MediaSessionHelper.activeTabId) {
                MediaSessionHelper.stopMedia()
            }
            sole?.webView?.stopLoading()
            sole?.webView?.loadUrl("about:blank")
            sole?.url = ""
            sole?.title = "New Tab"
            switchToHome()
            BrowserSessionStore.saveTabsSnapshot(activity)
            return
        }
        val removed = tabs.removeAt(activeTabIndex)
        if (removed.id == MediaSessionHelper.activeTabId) {
            MediaSessionHelper.stopMedia()
        }
        if (removed.isIncognito) {
            clearWebViewIncognitoData(removed.webView)
        }
        try {
            removed.webView.stopLoading()
            if (removed.webView.parent === stageContainer) {
                stageContainer.removeView(removed.webView)
            }
            removed.webView.destroy()
        } catch (_: Throwable) {
        }
        val nextIndex = activeTabIndex.coerceAtMost(tabs.lastIndex)
        switchToTab(nextIndex)
        BrowserSessionStore.saveTabsSnapshot(activity)
    }

    private fun promptPinBookmark(prefillUrl: String) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val titleEdit = EditText(activity).apply {
            hint = "Title (e.g. Poki)"
            setText(currentTab()?.title?.takeIf { it != "New Tab" && !currentTab()!!.showingHome } ?: "")
        }
        val urlEdit = EditText(activity).apply {
            hint = "URL (e.g. https://poki.com)"
            setText(prefillUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        layout.addView(titleEdit)
        layout.addView(urlEdit)

        AlertDialog.Builder(activity)
            .setTitle("Pin Page to Home")
            .setView(layout)
            .setPositiveButton("Pin") { _, _ ->
                val rawUrl = urlEdit.text.toString().trim()
                val rawTitle = titleEdit.text.toString().trim().ifEmpty { rawUrl }
                if (rawUrl.isNotEmpty()) {
                    val normalized = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
                        rawUrl
                    } else {
                        "https://$rawUrl"
                    }
                    bookmarks.add(BookmarkItem(rawTitle, normalized))
                    saveBookmarks()
                    renderBookmarksGrid()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptRemoveBookmark(index: Int, item: BookmarkItem) {
        AlertDialog.Builder(activity)
            .setTitle("Remove Bookmark")
            .setMessage("Remove \"${item.title}\" from Bookmarks?")
            .setPositiveButton("Remove") { _, _ ->
                if (index in bookmarks.indices) {
                    bookmarks.removeAt(index)
                    saveBookmarks()
                    renderBookmarksGrid()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun recordHistory(title: String, url: String) {
        if (!historyEnabled) return
        if (history.firstOrNull()?.url == url) return
        history.add(0, HistoryItem(title.ifBlank { url }, url, System.currentTimeMillis()))
        while (history.size > MAX_HISTORY_ITEMS) {
            history.removeAt(history.lastIndex)
        }
        saveHistory()
    }

    private fun saveHistory() {
        BrowserSessionStore.saveHistory(activity)
    }

    private fun saveBookmarks() {
        BrowserSessionStore.saveBookmarks(activity)
    }
}
