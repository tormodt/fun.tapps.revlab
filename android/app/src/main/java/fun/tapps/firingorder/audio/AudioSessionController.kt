package `fun`.tapps.firingorder.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat

class AudioSessionController(
    private val context: Context,
    private val onStartPlayback: () -> Unit,
    private val onPausePlayback: () -> Unit,
    private val onDuckFactorChanged: (Double) -> Unit,
    private val onNoisyDisconnect: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var receiverRegistered = false
    private var focusGranted = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusGranted = true
                onDuckFactorChanged(1.0)
                onStartPlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                onDuckFactorChanged(0.25)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                onDuckFactorChanged(0.0)
                onPausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusGranted = false
                onPausePlayback()
            }
        }
    }

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .setWillPauseWhenDucked(false)
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onNoisyDisconnect()
            }
        }
    }

    fun start() {
        registerNoisyReceiver()
        val res = audioManager.requestAudioFocus(focusRequest)
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusGranted = true
            onDuckFactorChanged(1.0)
            onStartPlayback()
        } else {
            // Still start in case system delays focus (e.g., transient prompt), with ducking disabled once granted.
            focusGranted = false
            onStartPlayback()
        }
    }

    fun stop() {
        unregisterNoisyReceiver()
        onPausePlayback()
        audioManager.abandonAudioFocusRequest(focusRequest)
        focusGranted = false
    }

    private fun registerNoisyReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(noisyReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        receiverRegistered = false
    }
}
