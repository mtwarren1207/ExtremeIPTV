package com.micah.cardinal

import android.view.LayoutInflater
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

// ---------------------------------------------------------------------------------------------
// Two games at once, and the "your team scored" banner
// ---------------------------------------------------------------------------------------------

private val XCyan = Color(0xFF22D3EE)
private val XFill = Color(0xFF0E7490)
private val XLine = Color(0xFF1F2A3D)

// Full-screen split view. Left / Right (or Select) moves the sound to the other game. Back closes it.
@Composable
fun MultiView(vm: AppViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        try { focus.requestFocus() } catch (e: Exception) { }
    }
    Dialog(
        onDismissRequest = { if (vm.multiFull != null) vm.multiFull = null else vm.closeMulti() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { e ->
                    val n = vm.multiChans.size.coerceAtLeast(1)
                    if (e.type != KeyEventType.KeyDown) {
                        false
                    } else if (vm.multiFull != null) {
                        // Full screen: nothing to move; Back returns to the split screen
                        e.key != Key.Back
                    } else when (e.key) {
                        Key.DirectionLeft, Key.DirectionUp -> { vm.switchMultiAudio((vm.multiAudio + n - 1) % n); true }
                        Key.DirectionRight, Key.DirectionDown -> { vm.switchMultiAudio((vm.multiAudio + 1) % n); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { vm.multiFull = vm.multiAudio; true }
                        else -> false
                    }
                }
        ) {
            val n = vm.multiChans.size.coerceIn(1, 4)
            val line = Modifier.background(XLine)
            @Composable
            fun pane(i: Int, m: Modifier) =
                MultiPane(vm.multiPlayer(i), vm.multiNames.getOrElse(i) { "" }, vm.multiAudio == i, m)
            val full = vm.multiFull
            if (full != null && full < vm.multiChans.size) {
                MultiPane(vm.multiPlayer(full), "", true, Modifier.fillMaxSize(), full = true)
            } else when (n) {
                1, 2 -> Row(Modifier.fillMaxSize()) {
                    for (i in 0 until n) {
                        if (i > 0) Spacer(Modifier.width(2.dp).fillMaxHeight().then(line))
                        pane(i, Modifier.weight(1f).fillMaxHeight())
                    }
                }
                3 -> Row(Modifier.fillMaxSize()) {
                    pane(0, Modifier.weight(1f).fillMaxHeight())
                    Spacer(Modifier.width(2.dp).fillMaxHeight().then(line))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        pane(1, Modifier.weight(1f).fillMaxWidth())
                        Spacer(Modifier.height(2.dp).fillMaxWidth().then(line))
                        pane(2, Modifier.weight(1f).fillMaxWidth())
                    }
                }
                else -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        pane(0, Modifier.weight(1f).fillMaxHeight())
                        Spacer(Modifier.width(2.dp).fillMaxHeight().then(line))
                        pane(1, Modifier.weight(1f).fillMaxHeight())
                    }
                    Spacer(Modifier.height(2.dp).fillMaxWidth().then(line))
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        pane(2, Modifier.weight(1f).fillMaxHeight())
                        Spacer(Modifier.width(2.dp).fillMaxHeight().then(line))
                        pane(3, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            vm.sports.alert?.let { ScoreBanner(it, Modifier.align(Alignment.TopCenter)) }
        }
    }
}

@Composable
private fun MultiPane(exo: ExoPlayer, name: String, hasSound: Boolean, modifier: Modifier, full: Boolean = false) {
    Box(modifier.border(if (hasSound && !full) 3.dp else 0.dp, XCyan)) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_texture, null) as PlayerView).apply {
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    player = exo
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        if (!full) Text(
            (if (hasSound) "SOUND ON  ·  " else "MUTED  ·  ") + name,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (hasSound) XFill else Color(0xAA000000))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

// Small banner at the top of the screen when a pinned team scores
@Composable
fun ScoreBanner(a: ScoreAlert, modifier: Modifier = Modifier) {
    Column(
        modifier
            .padding(top = 18.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xEE0E7490))
            .border(1.dp, XCyan, RoundedCornerShape(12.dp))
            .padding(horizontal = 22.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(a.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        Text(a.line, color = Color(0xFFE8EEF8), fontSize = 14.sp, maxLines = 1)
    }
}

// Shows the banner over whatever screen you are on (it never takes the remote's focus)
@Composable
fun AlertHost(vm: AppViewModel) {
    val a = vm.sports.alert ?: return
    Popup(alignment = Alignment.TopCenter, properties = PopupProperties(focusable = false)) {
        ScoreBanner(a)
    }
}
