package com.mod.igbrowser

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

object MediaSessionHelper {
    private const val CHANNEL_ID = "ig_browser_media"
    private const val NOTIFICATION_ID = 94821
    private const val ACTION_PLAY_PAUSE = "com.mod.igbrowser.MEDIA_PLAY_PAUSE"
    private const val ACTION_REWIND = "com.mod.igbrowser.MEDIA_REWIND"
    private const val ACTION_FORWARD = "com.mod.igbrowser.MEDIA_FORWARD"
    private const val ACTION_STOP = "com.mod.igbrowser.MEDIA_STOP"

    const val MEDIA_OBSERVER_JS = """
        (function() {
            if (window.__igBrowserMediaHooked) return;
            window.__igBrowserMediaHooked = true;
            window.__igLastMediaEl = null;

            function findActiveMedia() {
                if (window.__igLastMediaEl && !window.__igLastMediaEl.paused && !window.__igLastMediaEl.ended) {
                    return window.__igLastMediaEl;
                }
                var els = document.querySelectorAll('video, audio');
                for (var i = 0; i < els.length; i++) {
                    if (!els[i].paused && !els[i].ended) return els[i];
                }
                return window.__igLastMediaEl || (els.length > 0 ? els[0] : null);
            }

            function reportFrom(el) {
                try {
                    if (!el) el = findActiveMedia();
                    var ms = navigator.mediaSession && navigator.mediaSession.metadata;
                    var title = (ms && ms.title) ? ms.title : (document.title || location.hostname || 'Playing Media');
                    var artist = (ms && ms.artist) ? ms.artist : (location.hostname || 'IG Browser');
                    var playing = el ? (!el.paused && !el.ended) : (navigator.mediaSession && navigator.mediaSession.playbackState === 'playing');
                    if (!el && !ms) return;
                    var dur = (el && el.duration && isFinite(el.duration)) ? Math.floor(el.duration * 1000) : 0;
                    var pos = (el && el.currentTime && isFinite(el.currentTime)) ? Math.floor(el.currentTime * 1000) : 0;
                    if (window.IGBrowserMediaBridge) {
                        window.IGBrowserMediaBridge.onMediaState(!!playing, String(title), String(artist), dur, pos);
                    }
                } catch (e) {}
            }

            // Hook HTMLMediaElement.prototype.play/pause to catch detached `new Audio()` players too!
            try {
                var origPlay = HTMLMediaElement.prototype.play;
                HTMLMediaElement.prototype.play = function() {
                    window.__igLastMediaEl = this;
                    var self = this;
                    setTimeout(function() { reportFrom(self); }, 150);
                    return origPlay.apply(this, arguments);
                };
                var origPause = HTMLMediaElement.prototype.pause;
                HTMLMediaElement.prototype.pause = function() {
                    window.__igLastMediaEl = this;
                    var self = this;
                    setTimeout(function() { reportFrom(self); }, 100);
                    return origPause.apply(this, arguments);
                };
            } catch (e) {}

            document.addEventListener('play', function(e) {
                if (e && e.target) window.__igLastMediaEl = e.target;
                reportFrom(e && e.target);
            }, true);
            document.addEventListener('pause', function(e) { reportFrom(e && e.target); }, true);
            document.addEventListener('ended', function(e) { reportFrom(e && e.target); }, true);
            document.addEventListener('loadedmetadata', function(e) { reportFrom(e && e.target); }, true);

            setInterval(function() {
                var el = findActiveMedia();
                if ((el && !el.paused && !el.ended) || (navigator.mediaSession && navigator.mediaSession.playbackState === 'playing')) {
                    reportFrom(el);
                }
            }, 1200);
        })();
    """

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private var appContext: Context? = null
    private var mediaSession: MediaSession? = null
    private var receiverRegistered = false
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile var activeWebViewRef: WeakReference<WebView>? = null
    @Volatile var activeTabId: Int = -1
    @Volatile var hasMedia: Boolean = false
    @Volatile var isPlaying: Boolean = false
    @Volatile var title: String = ""
    @Volatile var artist: String = ""
    @Volatile var durationMs: Long = 0L
    @Volatile var positionMs: Long = 0L

    fun addListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        mainHandler.post {
            listeners.forEach { it.invoke() }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun ensureInitialized(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
        val ctx = appContext ?: return

        if (mediaSession == null) {
            mediaSession = MediaSession(ctx, "IGBrowserMediaSession").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() = play()
                    override fun onPause() = pause()
                    override fun onRewind() = seekBy(-10)
                    override fun onFastForward() = seekBy(10)
                    override fun onSkipToPrevious() = seekBy(-10)
                    override fun onSkipToNext() = seekBy(10)
                    override fun onSeekTo(pos: Long) = seekToMs(pos)
                    override fun onStop() = stopMedia()
                })
                isActive = true
            }
        }

        if (!receiverRegistered) {
            receiverRegistered = true
            val filter = IntentFilter().apply {
                addAction(ACTION_PLAY_PAUSE)
                addAction(ACTION_REWIND)
                addAction(ACTION_FORWARD)
                addAction(ACTION_STOP)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    when (intent?.action) {
                        ACTION_PLAY_PAUSE -> togglePlayPause()
                        ACTION_REWIND -> seekBy(-10)
                        ACTION_FORWARD -> seekBy(10)
                        ACTION_STOP -> stopMedia()
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter)
            }
        }
    }

    fun attachBridge(context: Context, webView: WebView, tabId: Int) {
        ensureInitialized(context)
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onMediaState(playing: Boolean, mediaTitle: String, mediaArtist: String, durMs: Long, posMs: Long) {
                mainHandler.post {
                    activeWebViewRef = WeakReference(webView)
                    activeTabId = tabId
                    hasMedia = true
                    isPlaying = playing
                    title = mediaTitle.ifBlank { "Playing Media" }
                    artist = mediaArtist.ifBlank { "IG Browser" }
                    durationMs = durMs
                    positionMs = posMs
                    if (playing) requestAudioFocus()
                    updateSystemMediaSession()
                    notifyListeners()
                }
            }
        }, "IGBrowserMediaBridge")
    }

    fun togglePlayPause() {
        if (isPlaying) pause() else play()
    }

    fun play() {
        val wv = activeWebViewRef?.get() ?: return
        isPlaying = true
        requestAudioFocus()
        wv.post {
            wv.evaluateJavascript(
                "(function(){var e=window.__igLastMediaEl||document.querySelector('video,audio');if(e){e.play();}else{var b=document.querySelector('[aria-label*=\"Play\" i],[title*=\"Play\" i]');if(b)b.click();}})();",
                null
            )
        }
        updateSystemMediaSession()
        notifyListeners()
    }

    fun pause() {
        val wv = activeWebViewRef?.get() ?: return
        isPlaying = false
        wv.post {
            wv.evaluateJavascript(
                "(function(){if(window.__igLastMediaEl)window.__igLastMediaEl.pause();document.querySelectorAll('video,audio').forEach(function(e){e.pause();});})();",
                null
            )
        }
        updateSystemMediaSession()
        notifyListeners()
    }

    fun seekBy(deltaSec: Int) {
        val wv = activeWebViewRef?.get() ?: return
        wv.post {
            wv.evaluateJavascript(
                "(function(){var e=window.__igLastMediaEl||document.querySelector('video,audio');if(e){e.currentTime=Math.max(0,(e.currentTime||0)+($deltaSec));}})();",
                null
            )
        }
    }

    fun seekToMs(posMs: Long) {
        val wv = activeWebViewRef?.get() ?: return
        val sec = (posMs / 1000.0).coerceAtLeast(0.0)
        wv.post {
            wv.evaluateJavascript(
                "(function(){var e=window.__igLastMediaEl||document.querySelector('video,audio');if(e){e.currentTime=$sec;}})();",
                null
            )
        }
    }

    fun stopMedia() {
        val wv = activeWebViewRef?.get()
        wv?.post {
            wv.evaluateJavascript(
                "(function(){if(window.__igLastMediaEl)window.__igLastMediaEl.pause();document.querySelectorAll('video,audio').forEach(function(e){e.pause();});})();",
                null
            )
        }
        hasMedia = false
        isPlaying = false
        activeTabId = -1
        activeWebViewRef = null
        abandonAudioFocus()
        mediaSession?.isActive = false
        val nm = appContext?.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID)
        notifyListeners()
    }

    private fun requestAudioFocus() {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest == null) {
                audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            pause()
                        }
                    }
                    .build()
            }
            audioFocusRequest?.let { am.requestAudioFocus(it) }
        }
    }

    private fun abandonAudioFocus() {
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        }
    }

    private fun updateSystemMediaSession() {
        val ctx = appContext ?: return
        val session = mediaSession ?: return
        session.isActive = hasMedia

        val stateCode = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP

        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(stateCode, positionMs, if (isPlaying) 1.0f else 0f)
                .build()
        )

        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build()
        )

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "IG Browser Media", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    setSound(null, null)
                }
            )
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val rewIntent = PendingIntent.getBroadcast(ctx, 1, Intent(ACTION_REWIND).setPackage(ctx.packageName), flags)
        val ppIntent = PendingIntent.getBroadcast(ctx, 2, Intent(ACTION_PLAY_PAUSE).setPackage(ctx.packageName), flags)
        val fwdIntent = PendingIntent.getBroadcast(ctx, 3, Intent(ACTION_FORWARD).setPackage(ctx.packageName), flags)
        val stopIntent = PendingIntent.getBroadcast(ctx, 4, Intent(ACTION_STOP).setPackage(ctx.packageName), flags)

        val ppIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val ppLabel = if (isPlaying) "Pause" else "Play"

        @Suppress("DEPRECATION")
        val notif = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(artist)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_rew, "-10s", rewIntent)
            .addAction(ppIcon, ppLabel, ppIntent)
            .addAction(android.R.drawable.ic_media_ff, "+10s", fwdIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()

        nm.notify(NOTIFICATION_ID, notif)
    }
}
