package `fun`.tapps.revlab.auto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.media.MediaBrowserService
import `fun`.tapps.revlab.audio.EngineMetadata
import `fun`.tapps.revlab.audio.NativeEngineBridge

/**
 * Android Automotive OS MediaBrowserService so drivers can switch engines and play/pause
 * safely from the steering wheel and car home screen while driving.
 */
class RevLabMediaService : MediaBrowserService() {

    private lateinit var mediaSession: MediaSession
    private lateinit var speedSource: VehicleSpeedSource
    private val speedFollower = SpeedFollower()
    private val handler = Handler(Looper.getMainLooper())
    private var engines: List<EngineMetadata> = emptyList()
    private var currentIndex = 0
    private var isPlaying = false

    private val driveTick = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val engine = engines.getOrNull(currentIndex)
            if (engine != null && speedSource.speedFlow.value.active) {
                val reading = speedSource.speedFlow.value
                val out = speedFollower.update(
                    kmh = reading.kmh,
                    dtSeconds = 0.05,
                    redline = engine.redline,
                    idle = engine.idle,
                    gears = engine.gears,
                    propeller = engine.propeller,
                )
                NativeEngineBridge.nativeSetHold(out.rpm, out.gas, out.cut, true)
            }
            handler.postDelayed(this, 50L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        NativeEngineBridge.nativeInit()
        engines = NativeEngineBridge.loadEngines()
        speedSource = VehicleSpeedSource(this)
        ensureNotificationChannel()

        mediaSession = MediaSession(this, "RevLabMediaService").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = startEnginePlayback()
                override fun onPause() = pauseEnginePlayback()
                override fun onStop() = pauseEnginePlayback()
                override fun onSkipToNext() = selectAndPlay(currentIndex + 1)
                override fun onSkipToPrevious() = selectAndPlay(currentIndex - 1)
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    val idx = mediaId?.removePrefix(ITEM_PREFIX)?.toIntOrNull() ?: return
                    selectAndPlay(idx)
                }
            })
            setPlaybackState(buildPlaybackState(PlaybackState.STATE_PAUSED))
            isActive = true
        }
        sessionToken = mediaSession.sessionToken
        updateMetadata()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        return BrowserRoot(ROOT_ID, null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        if (parentId != ROOT_ID) {
            result.sendResult(mutableListOf())
            return
        }
        val items = engines.map { engine ->
            val desc = MediaDescription.Builder()
                .setMediaId("$ITEM_PREFIX${engine.index}")
                .setTitle("${engine.index + 1}. ${engine.name}")
                .setSubtitle(engine.blurb)
                .build()
            MediaBrowser.MediaItem(desc, MediaBrowser.MediaItem.FLAG_PLAYABLE)
        }.toMutableList()
        result.sendResult(items)
    }

    private fun selectAndPlay(index: Int) {
        if (engines.isEmpty()) return
        currentIndex = ((index % engines.size) + engines.size) % engines.size
        NativeEngineBridge.nativeSelectEngine(currentIndex)
        speedFollower.reset(engines[currentIndex].idle)
        updateMetadata()
        startEnginePlayback()
    }

    private fun startEnginePlayback() {
        isPlaying = true
        NativeEngineBridge.nativeStartAudio()
        if (speedSource.start()) {
            engines.getOrNull(currentIndex)?.let { speedFollower.reset(it.idle) }
            handler.removeCallbacks(driveTick)
            handler.post(driveTick)
        }
        mediaSession.setPlaybackState(buildPlaybackState(PlaybackState.STATE_PLAYING))
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun pauseEnginePlayback() {
        isPlaying = false
        handler.removeCallbacks(driveTick)
        speedSource.stop()
        NativeEngineBridge.nativeReleaseHold()
        NativeEngineBridge.nativeStopAudio()
        mediaSession.setPlaybackState(buildPlaybackState(PlaybackState.STATE_PAUSED))
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun updateMetadata() {
        val engine = engines.getOrNull(currentIndex) ?: return
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "$ITEM_PREFIX${engine.index}")
            .putString(MediaMetadata.METADATA_KEY_TITLE, engine.name)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Rev Lab · Meenic/firing-order")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, engine.blurb)
            .build()
        mediaSession.setMetadata(meta)
    }

    private fun buildPlaybackState(state: Int): PlaybackState {
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_PLAY_FROM_MEDIA_ID
        return PlaybackState.Builder()
            .setActions(actions)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Rev Lab Engine Audio", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val engineName = engines.getOrNull(currentIndex)?.name ?: "Rev Lab"
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(engineName)
            .setContentText("Rev Lab live engine sound (physics by Meenic/firing-order)")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        pauseEnginePlayback()
        mediaSession.release()
        super.onDestroy()
    }

    companion object {
        private const val ROOT_ID = "engines"
        private const val ITEM_PREFIX = "engine_"
        private const val CHANNEL_ID = "revlab_media"
        private const val NOTIFICATION_ID = 1001
    }
}
