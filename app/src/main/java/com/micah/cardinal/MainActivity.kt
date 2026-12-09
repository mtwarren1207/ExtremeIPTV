package com.micah.cardinal

import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.view.WindowManager
import androidx.media3.common.Player
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import java.io.File
import java.util.Date

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var crashText by mutableStateOf<String?>(null)
    private var mediaSession: MediaSession? = null
    private val sessionListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) { setSessionState(isPlaying) }
    }

    private fun setSessionState(playing: Boolean) {
        try {
            mediaSession?.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0L, 1f)
                    .build()
            )
        } catch (e: Exception) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep the TV awake while the app is open, so the Fire TV screensaver / sleep timer (about 5 minutes
        // of no remote presses) does not pause the show and black out the screen
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Tell the Fire TV that media is playing (it ignores idle timers while a media session is playing)
        try {
            mediaSession = MediaSession(this, "ExtremeIPTV").apply { isActive = true }
            setSessionState(vm.player.isPlaying)
            vm.player.addListener(sessionListener)
        } catch (e: Exception) {
        }

        // If the app crashes, save what happened and show it the next time it opens
        val crashFile = File(filesDir, "crash.txt")
        try {
            if (crashFile.exists()) {
                crashText = crashFile.readText()
                crashFile.delete()
            }
        } catch (e: Exception) {
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                crashFile.writeText("${Date()}\n" + e.stackTraceToString().take(3500))
            } catch (x: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }

        setContent {
            CardinalTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (vm.screen) {
                        Screen.Login -> LoginScreen(vm)
                        Screen.Categories -> CategoryScreen(vm)
                        Screen.Home -> HomeScreen(vm)
                        Screen.Settings -> SettingsScreen(vm)
                    }
                    crashText?.let { CrashDialog(it) { crashText = null } }

                    // Look for a newer build a few seconds after start; offer to install it inside the app
                    var update by remember { mutableStateOf<UpdateInfo?>(null) }
                    var updStatus by remember { mutableStateOf("") }
                    var updBusy by remember { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()
                    LaunchedEffect(Unit) {
                        delay(4000)
                        update = withContext(Dispatchers.IO) { Updater.check(applicationContext) }
                    }
                    update?.let { u ->
                        UpdateDialog(u, updStatus, updBusy,
                            onUpdate = {
                                if (!Updater.canInstall(this@MainActivity)) {
                                    updStatus = "Turn on 'Install unknown apps' for Extreme IPTV, press Back, then press Update now again."
                                    Updater.openInstallPermission(this@MainActivity)
                                } else {
                                    updBusy = true
                                    updStatus = "Downloading 0%"
                                    scope.launch {
                                        try {
                                            val f = withContext(Dispatchers.IO) {
                                                Updater.download(applicationContext, u) { pct -> updStatus = "Downloading $pct%" }
                                            }
                                            updStatus = "Opening the installer..."
                                            Updater.install(this@MainActivity, f)
                                        } catch (e: Exception) {
                                            updStatus = "Update failed: ${e.message ?: "download error"}. Try again later."
                                        }
                                        updBusy = false
                                    }
                                }
                            },
                            onLater = { update = null; updStatus = "" })
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        try { vm.player.removeListener(sessionListener) } catch (e: Exception) { }
        try { mediaSession?.release() } catch (e: Exception) { }
        mediaSession = null
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        vm.pausePlayer()
    }
}
