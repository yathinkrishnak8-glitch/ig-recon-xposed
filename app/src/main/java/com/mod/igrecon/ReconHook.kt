package com.mod.igrecon

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

class ReconHook : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PACKAGE = "com.instagram.android"
        private const val LOG_PREFIX = "[IG-Recon]"
        private const val MAX_LOG_LINES = 200
        private const val PILL_TAG = "ig_recon_floating_pill"

        private val logBuffer = ConcurrentLinkedQueue<String>()
        private val dumpedActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
        private val timeFormat = ThreadLocal.withInitial {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        }

        @Volatile
        private var processLabel: String = "main"

        fun log(category: String, message: String) {
            val ts = timeFormat.get()?.format(Date()) ?: ""
            val line = "$ts $LOG_PREFIX [$processLabel] [$category] $message"
            logBuffer.add(line)
            while (logBuffer.size > MAX_LOG_LINES) {
                logBuffer.poll()
            }
            XposedBridge.log(line)
        }

        fun dumpLogs(): String {
            val snapshot = logBuffer.toList()
            return if (snapshot.isEmpty()) {
                "(No [IG-Recon] logs captured yet)"
            } else {
                snapshot.joinToString("\n")
            }
        }

        fun clearLogs() {
            logBuffer.clear()
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return

        processLabel = lpparam.processName.substringAfter(':', "main")
        log("Init", "Loaded in process=${lpparam.processName}")

        hookActivityLifecycle()
        hookInstrumentationExecStartActivity()
        hookWebView()
    }

    private fun hookActivityLifecycle() {
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val name = activity.javaClass.name
                        log("Activity", "onResume -> $name")
                        attachFloatingPill(activity)
                    }
                }
            )
        } catch (t: Throwable) {
            log("Error", "Failed hooking Activity.onResume: ${t.message}")
        }

        try {
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "onPostCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val className = activity.javaClass.name
                        if (!className.contains("BrowserLite", ignoreCase = true)) return
                        if (!dumpedActivities.add(activity)) return

                        val content = activity.findViewById<View>(android.R.id.content) ?: return
                        content.post {
                            try {
                                dumpBrowserToolbarHierarchy(activity, content)
                            } catch (t: Throwable) {
                                log("Error", "Hierarchy dump failed: ${t.message}")
                            }
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            log("Error", "Failed hooking Activity.onPostCreate: ${t.message}")
        }
    }

    private fun hookInstrumentationExecStartActivity() {
        try {
            XposedBridge.hookAllMethods(
                Instrumentation::class.java,
                "execStartActivity",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val intent = param.args?.firstOrNull { it is Intent } as? Intent ?: return
                        val component = intent.component?.flattenToShortString() ?: "<none>"
                        val action = intent.action ?: "<none>"
                        val data = intent.dataString ?: "<none>"

                        val sb = StringBuilder()
                        sb.append("component=").append(component)
                        sb.append(" action=").append(action)
                        sb.append(" data=").append(data)

                        val extrasSummary = formatExtras(intent.extras)
                        if (extrasSummary.isNotEmpty()) {
                            sb.append(" extras={").append(extrasSummary).append("}")
                        }
                        log("Intent", sb.toString())
                    }
                }
            )
        } catch (t: Throwable) {
            log("Error", "Failed hooking Instrumentation.execStartActivity: ${t.message}")
        }
    }

    private fun formatExtras(extras: Bundle?): String {
        if (extras == null) return ""
        return try {
            val keys = extras.keySet() ?: return ""
            keys.joinToString(", ") { key ->
                val valueStr = try {
                    @Suppress("DEPRECATION")
                    val v = extras.get(key)
                    when (v) {
                        is Bundle -> "Bundle(${v.keySet()?.joinToString(",") ?: ""})"
                        is Array<*> -> v.contentToString()
                        else -> v.toString()
                    }
                } catch (t: Throwable) {
                    "<unreadable:${t.javaClass.simpleName}>"
                }
                "$key=$valueStr"
            }
        } catch (t: Throwable) {
            "<extras_error:${t.message}>"
        }
    }

    private fun hookWebView() {
        try {
            XposedBridge.hookAllMethods(
                WebView::class.java,
                "loadUrl",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val webView = param.thisObject as? WebView ?: return
                        val url = param.args?.firstOrNull() as? String ?: return
                        log("WebView", "loadUrl(${webView.javaClass.name}) -> $url")
                    }
                }
            )
        } catch (t: Throwable) {
            log("Error", "Failed hooking WebView.loadUrl: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                WebView::class.java,
                "addJavascriptInterface",
                Any::class.java,
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val webView = param.thisObject as? WebView ?: return
                        val obj = param.args[0]
                        val bridgeName = param.args[1] as? String ?: "<null>"
                        val objClass = obj?.javaClass?.name ?: "<null>"
                        log("WebView", "addJavascriptInterface(${webView.javaClass.name}) name='$bridgeName' obj=$objClass")
                    }
                }
            )
        } catch (t: Throwable) {
            log("Error", "Failed hooking WebView.addJavascriptInterface: ${t.message}")
        }
    }

    private fun dumpBrowserToolbarHierarchy(activity: Activity, root: View) {
        log("BrowserUI", "=== Toolbar/Header Hierarchy for ${activity.javaClass.name} ===")
        val density = activity.resources.displayMetrics.density
        val topThresholdPx = (240f * density).toInt()
        traverseViewTree(activity, root, depth = 0, topThresholdPx = topThresholdPx)
    }

    private fun traverseViewTree(
        context: Context,
        view: View,
        depth: Int,
        topThresholdPx: Int
    ) {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val left = loc[0]
        val top = loc[1]
        val right = left + view.width
        val bottom = top + view.height

        val idName = if (view.id != View.NO_ID) {
            try {
                val entry = context.resources.getResourceEntryName(view.id)
                "$entry(0x${Integer.toHexString(view.id)})"
            } catch (_: Throwable) {
                "0x${Integer.toHexString(view.id)}"
            }
        } else {
            "NO_ID"
        }

        val className = view.javaClass.name
        val looksLikeHeader = className.contains("Toolbar", ignoreCase = true) ||
            className.contains("Header", ignoreCase = true) ||
            className.contains("ActionBar", ignoreCase = true) ||
            className.contains("Chrome", ignoreCase = true) ||
            idName.contains("toolbar", ignoreCase = true) ||
            idName.contains("header", ignoreCase = true) ||
            idName.contains("title", ignoreCase = true) ||
            idName.contains("close", ignoreCase = true) ||
            idName.contains("url", ignoreCase = true)

        val isTopAnchored = top <= topThresholdPx && view.height in 1..topThresholdPx
        if (depth <= 4 || looksLikeHeader || isTopAnchored) {
            val vis = when (view.visibility) {
                View.VISIBLE -> "V"
                View.INVISIBLE -> "I"
                else -> "G"
            }
            val indent = "  ".repeat(depth.coerceAtMost(8))
            log(
                "BrowserUI",
                "${indent}$className id=$idName bounds=[$left,$top,$right,$bottom] (${view.width}x${view.height}) vis=$vis"
            )
        }

        if (view is ViewGroup && depth < 12) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                traverseViewTree(context, child, depth + 1, topThresholdPx)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingPill(activity: Activity) {
        val decorView = activity.window?.decorView as? FrameLayout ?: return
        if (decorView.findViewWithTag<View>(PILL_TAG) != null) return

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val pill = TextView(activity).apply {
            tag = PILL_TAG
            text = "\uD83D\uDCCB Logs"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(6), dp(10), dp(6))
            elevation = 16f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#CC181818"))
                setStroke(dp(1), Color.parseColor("#66FFFFFF"))
            }
        }

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(48)
            rightMargin = dp(12)
        }

        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startTransX = 0f
        var startTransY = 0f
        var isDragging = false

        pill.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransX = v.translationX
                    startTransY = v.translationY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        v.translationX = startTransX + dx
                        v.translationY = startTransY + dy
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        showLogsDialog(activity)
                    }
                    true
                }
                else -> false
            }
        }

        decorView.post {
            if (decorView.findViewWithTag<View>(PILL_TAG) == null && !activity.isFinishing && !activity.isDestroyed) {
                decorView.addView(pill, params)
            }
        }
    }

    private fun showLogsDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val rootLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }

        val titleView = TextView(activity).apply {
            text = "IG-Recon Diagnostic Logs ($processLabel)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        }
        rootLayout.addView(titleView)

        val logTextView = TextView(activity).apply {
            text = dumpLogs()
            setTextColor(Color.parseColor("#D8E6D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.parseColor("#1C1C1C"))
        }

        val scrollView = ScrollView(activity).apply {
            addView(logTextView)
            post { fullScroll(View.FOCUS_DOWN) }
        }
        val scrollParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(360)
        )
        rootLayout.addView(scrollView, scrollParams)

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }

        val dialog = AlertDialog.Builder(activity)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        fun makeButton(label: String, bgColor: String, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(Color.parseColor(bgColor))
                }
                setOnClickListener { onClick() }
            }
        }

        val btnMargin = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(8)
        }

        val copyBtn = makeButton("Copy All", "#2E7D32") {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("IG-Recon Logs", dumpLogs()))
            Toast.makeText(activity, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        val clearBtn = makeButton("Clear", "#C62828") {
            clearLogs()
            logTextView.text = "(Logs cleared)"
        }

        val closeBtn = makeButton("Close", "#424242") {
            dialog.dismiss()
        }

        buttonRow.addView(copyBtn, btnMargin)
        buttonRow.addView(clearBtn, btnMargin)
        buttonRow.addView(closeBtn, btnMargin)
        rootLayout.addView(buttonRow)

        dialog.show()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(Color.parseColor("#121212"))
            cornerRadius = dp(12).toFloat()
        })
    }
}
