package `fun`.tapps.firingorder

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.getValue
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import `fun`.tapps.firingorder.audio.AudioSessionController
import `fun`.tapps.firingorder.ui.FiringOrderScreen
import `fun`.tapps.firingorder.ui.theme.FiringOrderTheme
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: FiringOrderViewModel by viewModels()
    private lateinit var audioSession: AudioSessionController

    private val speedPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.values.any { it }
        viewModel.onSpeedPermissionResult(granted)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        audioSession = AudioSessionController(
            context = this,
            onStartPlayback = { viewModel.startAudio() },
            onPausePlayback = { viewModel.stopAudio() },
            onDuckFactorChanged = { viewModel.setDuckFactor(it) },
            onNoisyDisconnect = { viewModel.onHeadphonesDisconnected() },
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.shareRecordingEvent.collect { file ->
                        shareWavFile(file)
                    }
                }
                launch {
                    viewModel.requestSpeedPermEvent.collect {
                        val perms = arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                        speedPermLauncher.launch(perms)
                    }
                }
            }
        }

        setContent {
            FiringOrderTheme {
                val windowSizeClass = calculateWindowSizeClass(this)
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                FiringOrderScreen(
                    state = state,
                    telemetryFlow = viewModel.telemetryState,
                    windowWidthClass = windowSizeClass.widthSizeClass,
                    viewModel = viewModel,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        audioSession.start()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            audioSession.stop()
        }
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && viewModel.onKeyDown(keyCode, event.repeatCount)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (viewModel.onKeyUp(keyCode)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun shareWavFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "${applicationContext.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share engine recording"))
    }
}
