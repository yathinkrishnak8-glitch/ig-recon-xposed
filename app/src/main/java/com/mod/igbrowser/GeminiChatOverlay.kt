package com.mod.igbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.net.URLEncoder

@SuppressLint("SetJavaScriptEnabled")
class GeminiChatOverlay(
    private val activity: Activity,
    private val contentRoot: FrameLayout
) {
    companion object {
        const val PANEL_TAG = "ig_gemini_top_half_panel"

        private const val EXTRACT_AI_REPLY_JS = """
            (function() {
                try {
                    var candidates = document.querySelectorAll('[data-attrid*="ai"], [data-md], .wDYxhc, .ILfuVd, .LGOjhe, main p, main li');
                    var best = '';
                    for (var i = 0; i < candidates.length; i++) {
                        var t = (candidates[i].innerText || '').trim();
                        if (t.length > 12 && t.length < 600) {
                            best = t;
                            break;
                        }
                    }
                    if (!best) {
                        var quotes = document.body.innerText.match(/"([^"]{8,280})"/);
                        if (quotes && quotes[1]) best = quotes[1];
                    }
                    if (best && window.IGGeminiBridge) {
                        window.IGGeminiBridge.onExtractedReply(best);
                    }
                } catch (e) {}
            })();
        """
    }

    private val density = activity.resources.displayMetrics.density
    private val fastInterp = DecelerateInterpolator(1.6f)

    private var isOpen = false
    private var importedContext: String? = null
    private lateinit var panelRoot: LinearLayout
    private lateinit var promptInput: EditText
    private lateinit var contextChipRow: LinearLayout
    private lateinit var contextStatusChip: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var aiWebView: WebView
    private lateinit var draftReplyInput: EditText
    private var built = false

    fun isVisible(): Boolean = isOpen

    fun show() {
        if (!built) {
            buildUi()
            built = true
        }
        if (isOpen) return
        isOpen = true

        val panelH = (activity.resources.displayMetrics.heightPixels * 0.50f).toInt().coerceAtLeast(dp(300))
        panelRoot.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            panelH,
            Gravity.TOP
        )
        panelRoot.visibility = View.VISIBLE
        panelRoot.translationY = -panelH.toFloat()
        panelRoot.animate()
            .translationY(0f)
            .setDuration(180L)
            .setInterpolator(fastInterp)
            .start()
    }

    fun hide() {
        if (!isOpen || !built) return
        isOpen = false
        hideKeyboard(promptInput)
        // Zero background history/cache
        try {
            aiWebView.stopLoading()
            aiWebView.clearHistory()
            aiWebView.clearCache(true)
            aiWebView.clearFormData()
        } catch (_: Throwable) {
        }

        val h = panelRoot.height.toFloat().coerceAtLeast(300f)
        panelRoot.animate()
            .translationY(-h)
            .setDuration(150L)
            .setInterpolator(fastInterp)
            .withEndAction {
                if (!isOpen) panelRoot.visibility = View.GONE
            }
            .start()
    }

    fun destroy() {
        if (!built) return
        try {
            aiWebView.stopLoading()
            aiWebView.clearHistory()
            aiWebView.clearCache(true)
            (panelRoot.parent as? ViewGroup)?.removeView(panelRoot)
            aiWebView.destroy()
        } catch (_: Throwable) {
        }
        built = false
        isOpen = false
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private fun buildUi() {
        val statusRes = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarH = if (statusRes > 0) activity.resources.getDimensionPixelSize(statusRes) else dp(28)

        panelRoot = LinearLayout(activity).apply {
            tag = PANEL_TAG
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            elevation = dpf(26f)
            setPadding(dp(12), statusBarH + dp(6), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dpf(24f), dpf(24f), dpf(24f), dpf(24f))
                setColor(Color.parseColor("#F213151B"))
                setStroke(dp(1), Color.parseColor("#3DFFFFFF"))
            }
        }

        // Top Header: Sparkle + Gemini AI + Close
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(2), dp(6))
        }

        val sparkleView = ImageView(activity).apply {
            setImageDrawable(AiSparkleDrawable(density, Color.parseColor("#5E8BFF")))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
        }
        val titleTv = TextView(activity).apply {
            text = "Gemini AI • Google AI Search"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = ImageView(activity).apply {
            setImageDrawable(CloseDrawable(density, Color.parseColor("#B0B6C0")))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { hide() }
        }
        header.addView(sparkleView)
        header.addView(titleTv)
        header.addView(closeBtn)

        // Middle Action Strip: Import Last 10 Messages + Normal AI Chat Input
        val midBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }

        val importBtn = TextView(activity).apply {
            text = "Import Last 10"
            setTextColor(Color.parseColor("#9BB8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(Color.parseColor("#265E8BFF"))
                setStroke(dp(1), Color.parseColor("#555E8BFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { importLast10Messages() }
        }

        promptInput = EditText(activity).apply {
            hint = "Ask AI anything..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A909A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(true)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(Color.parseColor("#1D2028"))
                setStroke(dp(1), Color.parseColor("#2E323C"))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                val isGo = actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isGo) {
                    askGoogleAi(text.toString())
                    true
                } else {
                    false
                }
            }
        }

        val askBtn = TextView(activity).apply {
            text = "Ask"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(Color.parseColor("#5E8BFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener { askGoogleAi(promptInput.text.toString()) }
        }

        midBar.addView(importBtn)
        midBar.addView(promptInput)
        midBar.addView(askBtn)

        // Imported 10-message context bar (hidden until Import Last 10 is tapped)
        contextChipRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(6))
        }
        contextStatusChip = TextView(activity).apply {
            text = "10 msgs ready ×"
            setTextColor(Color.parseColor("#9BB8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#1E2433"))
                setStroke(dp(1), Color.parseColor("#445E8BFF"))
            }
            setOnClickListener {
                importedContext = null
                contextChipRow.visibility = View.GONE
                promptInput.hint = "Ask AI anything..."
            }
        }
        val suggestReplyChip = TextView(activity).apply {
            text = "Suggest Reply"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#2E7D32"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val ctx = importedContext ?: return@setOnClickListener
                askGoogleAi("Suggest a natural reply to these chat messages:\n$ctx")
            }
        }
        val askAboutChip = TextView(activity).apply {
            text = "Ask About These"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#394256"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                promptInput.hint = "Ask anything about the 10 messages..."
                promptInput.requestFocus()
                val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(promptInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        contextChipRow.addView(contextStatusChip)
        contextChipRow.addView(suggestReplyChip)
        contextChipRow.addView(askAboutChip)

        progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
        }

        // Ephemeral Google AI Search WebView (no BG history/cache)
        aiWebView = WebView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION")
            settings.saveFormData = false
            setBackgroundColor(Color.parseColor("#13151B"))
        }

        aiWebView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onExtractedReply(reply: String) {
                val cleaned = reply.trim()
                if (cleaned.isNotEmpty()) {
                    panelRoot.post {
                        if (draftReplyInput.text.isNullOrBlank()) {
                            draftReplyInput.setText(cleaned)
                        }
                    }
                }
            }
        }, "IGGeminiBridge")

        aiWebView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                progressBar.visibility = View.GONE
                view.postDelayed({
                    view.evaluateJavascript(EXTRACT_AI_REPLY_JS, null)
                }, 900L)
            }
        }

        aiWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }
        }

        // Bottom Draft Reply Bar ("Type to Chat" -> types into DM input without clicking Send!)
        val replyBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }

        draftReplyInput = EditText(activity).apply {
            hint = "AI reply draft (tap Type to Chat)..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A909A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(Color.parseColor("#1D2028"))
                setStroke(dp(1), Color.parseColor("#2E323C"))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val grabBtn = TextView(activity).apply {
            text = "Grab"
            setTextColor(Color.parseColor("#D0D4DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#262A34"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                draftReplyInput.setText("")
                aiWebView.evaluateJavascript(EXTRACT_AI_REPLY_JS, null)
            }
        }

        val typeToChatBtn = TextView(activity).apply {
            text = "Type to Chat"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#2E7D32"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val reply = draftReplyInput.text.toString().trim()
                if (reply.isEmpty()) {
                    Toast.makeText(activity, "No reply drafted yet", Toast.LENGTH_SHORT).show()
                } else {
                    typeReplyIntoDmComposer(reply)
                }
            }
        }

        replyBar.addView(draftReplyInput)
        replyBar.addView(grabBtn)
        replyBar.addView(typeToChatBtn)

        panelRoot.addView(header)
        panelRoot.addView(midBar)
        panelRoot.addView(contextChipRow)
        panelRoot.addView(progressBar)
        panelRoot.addView(aiWebView)
        panelRoot.addView(replyBar)

        contentRoot.addView(panelRoot)
    }

    private fun askGoogleAi(rawPrompt: String) {
        val q = rawPrompt.trim()
        if (q.isEmpty()) return
        hideKeyboard(promptInput)
        draftReplyInput.setText("")
        val ctx = importedContext
        val fullQuery = if (!ctx.isNullOrBlank() && !q.contains(ctx)) {
            "Chat messages: $ctx\n\nQuestion: $q"
        } else {
            q
        }
        val aiUrl = "https://www.google.com/search?udm=50&q=${URLEncoder.encode(fullQuery, "UTF-8")}"
        aiWebView.loadUrl(aiUrl)
    }

    private fun importLast10Messages() {
        val collected = mutableListOf<String>()
        collectChatMessages(contentRoot, collected)
        val last10 = collected.distinct().takeLast(10)
        if (last10.isEmpty()) {
            Toast.makeText(activity, "No chat messages found on screen", Toast.LENGTH_SHORT).show()
            return
        }
        importedContext = last10.joinToString(" | ")
        contextStatusChip.text = "${last10.size} msgs imported ×"
        contextChipRow.visibility = View.VISIBLE
        promptInput.hint = "Ask anything about the ${last10.size} messages..."
        promptInput.requestFocus()
    }

    private fun collectChatMessages(view: View, out: MutableList<String>) {
        if (view.tag == PANEL_TAG || view.tag == BrowserOverlayController.OVERLAY_ROOT_TAG) return
        if (view.visibility != View.VISIBLE) return

        if (view is TextView && view !is EditText) {
            val txt = view.text?.toString()?.trim().orEmpty()
            if (txt.length in 2..400 && !isUiNoise(txt)) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val sh = activity.resources.displayMetrics.heightPixels
                // Only messages in the main chat area (below header, above composer)
                if (loc[1] in dp(90)..(sh - dp(90))) {
                    out.add(txt)
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                collectChatMessages(child, out)
            }
        }
    }

    private fun isUiNoise(txt: String): Boolean {
        val lower = txt.lowercase()
        return lower == "seen" ||
            lower == "delivered" ||
            lower == "sent" ||
            lower.startsWith("you replied to") ||
            lower.matches(Regex("^\\d{1,2}:\\d{2}\\s?(am|pm)?$"))
    }

    private fun typeReplyIntoDmComposer(reply: String) {
        val composer = findDmComposerEditText(contentRoot)
        if (composer == null) {
            Toast.makeText(activity, "Chat input box not found", Toast.LENGTH_SHORT).show()
            return
        }
        composer.requestFocus()
        composer.setText(reply)
        composer.setSelection(reply.length)
        hide()
        Toast.makeText(activity, "Typed into chat — tap Send when ready", Toast.LENGTH_SHORT).show()
    }

    private fun findDmComposerEditText(view: View): EditText? {
        if (view.tag == PANEL_TAG || view.tag == BrowserOverlayController.OVERLAY_ROOT_TAG) return null
        if (view.visibility != View.VISIBLE) return null

        if (view is EditText) {
            val hint = view.hint?.toString()?.lowercase().orEmpty()
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val sh = activity.resources.displayMetrics.heightPixels
            if (hint.contains("message") || loc[1] > sh * 0.65f) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                val found = findDmComposerEditText(child)
                if (found != null) return found
            }
        }
        return null
    }

    private fun hideKeyboard(view: View) {
        val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }
}
