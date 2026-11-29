# IG Recon (`com.mod.igrecon`)

Minimal diagnostic LSPosed / Vector Xposed module targeting `com.instagram.android` for inspecting Activity launches, Intent extras, WebView/BrowserLite lifecycle, and BrowserLite toolbar view hierarchy.

## Features
- Hooks `com.instagram.android` (main process and `:browser` process)
- Tracks `Activity.onResume` foreground activities
- Intercepts `Instrumentation.execStartActivity` (ComponentName, Action, Data URI, Bundle extras)
- Inspects `WebView.loadUrl` and `WebView.addJavascriptInterface`
- Dumps top-anchored toolbar/header view hierarchy on `BrowserLiteActivity.onPostCreate`
- Injects a draggable `"📋 Logs"` floating pill button into the active Activity window with Copy All / Clear / Close actions
