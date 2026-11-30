package com.micah.cardinal

import android.app.Activity
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateListOf
import com.google.gson.JsonParser

// ---------------------------------------------------------------------------------------------
// "Are you sure you want to exit?", the "add to Favorites?" question, and the Kids tab
// ---------------------------------------------------------------------------------------------

private val KidsInk = Color(0xFF0B1F4A)
private val KidsYellow = Color(0xFFFACC15)
private val KidsColors = listOf(
    Color(0xFFFF6B6B), Color(0xFFFFA62B), Color(0xFF34D399), Color(0xFF38BDF8),
    Color(0xFFA78BFA), Color(0xFFF472B6), Color(0xFFFACC15)
)

// Back on the last screen asks before closing the app
@Composable
fun ExitConfirm(enabled: Boolean) {
    var ask by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    BackHandler(enabled = enabled) { ask = true }
    if (ask) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(150)
            try { first.requestFocus() } catch (e: Exception) { }
        }
        Dialog(onDismissRequest = { ask = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Are you sure you want to exit?", style = MaterialTheme.typography.titleLarge)
                    Button(
                        onClick = { ask = false },
                        modifier = Modifier.focusRequester(first).focusBorder()
                    ) { Text("Stay") }
                    OutlinedButton(
                        onClick = {
                            var c = ctx
                            while (c is ContextWrapper) {
                                if (c is Activity) { c.finish(); break }
                                c = c.baseContext
                            }
                        },
                        modifier = Modifier.focusBorder()
                    ) { Text("Exit") }
                }
            }
        }
    }
}

// Shown once a channel has been watched a few times and is not a favorite yet
@Composable
fun FavAskDialog(vm: AppViewModel) {
    val ch = vm.favAsk ?: return
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = { vm.answerFavAsk(false) }) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Add to Favorites?", style = MaterialTheme.typography.titleLarge)
                Text(
                    "You watch ${vm.chTitle(ch, Section.Live)} a lot. Want it in your Favorites?",
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = { vm.answerFavAsk(true) },
                    modifier = Modifier.focusRequester(first).focusBorder()
                ) { Text("Add to Favorites") }
                OutlinedButton(
                    onClick = { vm.answerFavAsk(false) },
                    modifier = Modifier.focusBorder()
                ) { Text("No thanks") }
            }
        }
    }
}

// ---------- Kids tab (rebuilt) ----------

// Online poster lookup for shows and movies the provider has no (or a broken) picture for
private val kidsArtCache = java.util.concurrent.ConcurrentHashMap<String, String>()   // "" = looked up, nothing found
private val kidsArtGate = Semaphore(2)

private fun kidsLookupName(t: String): String =
    t.replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
        .replace(Regex("^[A-Za-z]{2,4}\\s*[-:|]\\s*"), "")
        .replace(Regex("\\b(HD|FHD|UHD|4K|SD)\\b", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s+(19|20)\\d\\d$"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun kidsHttp(url: String): String? {
    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    c.connectTimeout = 6000
    c.readTimeout = 6000
    return try {
        if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
    } finally {
        c.disconnect()
    }
}

private suspend fun kidsLookupArt(title: String, movie: Boolean): String? = withContext(Dispatchers.IO) {
    val q = kidsLookupName(title)
    if (q.length < 2) return@withContext null
    val key = (if (movie) "m:" else "s:") + q.lowercase()
    kidsArtCache[key]?.let { return@withContext it.ifEmpty { null } }
    var failed = false
    val found: String? = kidsArtGate.withPermit {
        try {
            val enc = java.net.URLEncoder.encode(q, "UTF-8")
            if (movie) {
                val body = kidsHttp("https://itunes.apple.com/search?term=$enc&media=movie&entity=movie&limit=1")
                if (body == null) { failed = true; null } else {
                    val arr = JsonParser.parseString(body).asJsonObject.getAsJsonArray("results")
                    if (arr != null && arr.size() > 0) {
                        val u = arr[0].asJsonObject.get("artworkUrl100")
                        if (u != null && !u.isJsonNull) u.asString.replace("100x100bb", "400x600bb") else null
                    } else null
                }
            } else {
                val body = kidsHttp("https://api.tvmaze.com/singlesearch/shows?q=$enc")
                if (body == null) { failed = true; null } else {
                    val img = JsonParser.parseString(body).asJsonObject.get("image")
                    if (img != null && img.isJsonObject) {
                        val m = img.asJsonObject.get("medium")
                        if (m != null && !m.isJsonNull) m.asString.replace("http://", "https://") else null
                    } else null
                }
            }
        } catch (e: Exception) {
            failed = true
            null
        }
    }
    if (!failed) kidsArtCache[key] = found.orEmpty()
    found
}

@Composable
fun KidsScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { vm.loadKidsData() }
    val (live, shows, movies) = vm.kidsLists
    val favs = remember(vm.kidsLists, vm.kidsFavs) {
        (live.map { Section.Live to it } + shows.map { Section.Series to it } + movies.map { Section.Movies to it })
            .filter { vm.kidsIsFav(it.first, it.second) }
    }
    val addFr = remember { FocusRequester() }
    var askExit by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        try { addFr.requestFocus() } catch (e: Exception) { }
    }
    BackHandler(enabled = !askExit && vm.kidsMenu == null && !vm.kidsAddOpen) { askExit = true }

    Box(modifier.background(Brush.verticalGradient(listOf(Color(0xFF2563EB), Color(0xFF1E3A8A), Color(0xFF070B14))))) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (c in KidsColors) {
                    Box(Modifier.size(16.dp).background(c, CircleShape))
                    Spacer(Modifier.width(5.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text("KIDS ZONE", color = KidsYellow, fontSize = 32.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { vm.kidsAddOpen = true },
                    modifier = Modifier.focusRequester(addFr).focusBorder()
                ) { Text("＋  Find & add a show") }
            }
            Spacer(Modifier.height(8.dp))
            if (live.isEmpty() && shows.isEmpty() && movies.isEmpty()) {
                Text(
                    "Nothing here yet.\nOpen Series and Movies once so they load, then come back. Bluey, Blippi, Meekah and other little-kid favorites show up on their own.\nOr use \"Find & add a show\" above. Hold Select on any picture to remove it or star it.",
                    color = Color.White,
                    fontSize = 16.sp,
                    modifier = Modifier.padding(top = 24.dp)
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (favs.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { KidsHeader("⭐  My Favorites", KidsColors[6]) }
                    gridItems(favs) { (sec, ch) -> KidsTile(vm, sec, ch, KidsColors[6]) }
                }
                if (shows.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { KidsHeader("📺  Shows", KidsColors[2]) }
                    gridItems(shows) { ch -> KidsTile(vm, Section.Series, ch, KidsColors[(ch.title.length) % KidsColors.size]) }
                }
                if (movies.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { KidsHeader("🍿  Movies", KidsColors[5]) }
                    gridItems(movies) { ch -> KidsTile(vm, Section.Movies, ch, KidsColors[(ch.title.length + 3) % KidsColors.size]) }
                }
                if (live.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { KidsHeader("📡  Live Channels", KidsColors[3]) }
                    gridItems(live) { ch -> KidsTile(vm, Section.Live, ch, KidsColors[(ch.title.length + 1) % KidsColors.size]) }
                }
            }
        }
    }
    vm.kidsMenu?.let { KidsMenuDialog(vm, it.first, it.second) }
    if (vm.kidsAddOpen) KidsAddDialog(vm)
    if (askExit) KidsExitDialog(onYes = { askExit = false; vm.kidsOpen = false }, onNo = { askExit = false })
}

@Composable
private fun KidsHeader(text: String, color: Color) {
    Text(
        text,
        color = KidsInk,
        fontWeight = FontWeight.Black,
        fontSize = 20.sp,
        modifier = Modifier
            .background(color, RoundedCornerShape(50))
            .padding(horizontal = 18.dp, vertical = 5.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KidsTile(vm: AppViewModel, sec: Section, ch: Channel, color: Color) {
    var focused by remember { mutableStateOf(false) }
    val bad = remember { mutableStateListOf<String>() }
    val title = vm.chTitle(ch, sec)
    val art by produceState<String?>(ch.art, ch.id, bad.size) {
        val orig = ch.art
        if (sec != Section.Live && (orig == null || orig in bad)) {
            value = kidsLookupArt(title, sec == Section.Movies)
        }
    }
    val open: () -> Unit = { vm.openKidsItem(sec, ch) }
    val shape = RoundedCornerShape(22.dp)
    val poster = sec != Section.Live
    Column(
        Modifier
            .fillMaxWidth()
            .scale(if (focused) 1.07f else 1f)
            .clip(shape)
            .background(color)
            .border(if (focused) 4.dp else 0.dp, Color.White, shape)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.key == Key.Menu) {
                    vm.kidsMenu = sec to ch
                    true
                } else false
            }
            .selectOrHold(onHold = { vm.kidsMenu = sec to ch }, onClick = open)
            .clickable { open() }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (poster) 190.dp else 100.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.92f)),
            contentAlignment = Alignment.Center
        ) {
            val a = art
            if (a != null && a !in bad) {
                AsyncImage(
                    model = a,
                    contentDescription = null,
                    contentScale = if (poster) ContentScale.Crop else ContentScale.Fit,
                    onError = { bad.add(a) },
                    modifier = Modifier.fillMaxSize().padding(if (poster) 0.dp else 8.dp)
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when (sec) { Section.Live -> "📺"; Section.Movies -> "🍿"; else -> "🎬" },
                        fontSize = 40.sp
                    )
                    Text(
                        title.take(1).uppercase(),
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Black,
                        color = color
                    )
                }
            }
            if (vm.kidsIsFav(sec, ch)) {
                Text("⭐", fontSize = 22.sp, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            title,
            color = KidsInk,
            fontWeight = FontWeight.Black,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().height(40.dp)
        )
    }
}

@Composable
private fun KidsMenuDialog(vm: AppViewModel, sec: Section, ch: Channel) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    // The Select button is still being held when this menu opens. Ignore its key repeats and its release,
    // otherwise the release "clicks" the first button and the menu vanishes. A fresh press works normally.
    val armed = remember { booleanArrayOf(false) }
    Dialog(onDismissRequest = { vm.kidsMenu = null }) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionCenter && e.key != Key.Enter) false
                else {
                    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) armed[0] = true
                    !armed[0]
                }
            }
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(vm.chTitle(ch, sec), style = MaterialTheme.typography.titleLarge)
                Button(
                    onClick = { vm.kidsRemove(sec, ch); vm.kidsMenu = null },
                    modifier = Modifier.focusRequester(first).focusBorder()
                ) { Text("Remove from Kids") }
                OutlinedButton(
                    onClick = { vm.kidsToggleFav(sec, ch); vm.kidsMenu = null },
                    modifier = Modifier.focusBorder()
                ) { Text(if (vm.kidsIsFav(sec, ch)) "Take off My Favorites" else "⭐ Add to My Favorites") }
                OutlinedButton(
                    onClick = { vm.kidsMenu = null },
                    modifier = Modifier.focusBorder()
                ) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun KidsExitDialog(onYes: () -> Unit, onNo: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = onNo) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Leave Kids Zone?", style = MaterialTheme.typography.titleLarge)
                Button(onClick = onNo, modifier = Modifier.focusRequester(first).focusBorder()) { Text("Stay") }
                OutlinedButton(onClick = onYes, modifier = Modifier.focusBorder()) { Text("Leave") }
            }
        }
    }
}

// Search the lists already on this device and add a show, movie or channel to Kids
@Composable
private fun KidsAddDialog(vm: AppViewModel) {
    var sec by remember { mutableStateOf(Section.Series) }
    var q by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val results = remember(sec, q, vm.kidsTick, vm.kidsAdded, vm.kidsRemoved) { vm.kidsSearch(sec, q) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(
        onDismissRequest = { vm.kidsAddOpen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            Modifier.width(640.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Find & add to Kids Zone", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tabs = listOf(Section.Series to "Shows", Section.Movies to "Movies", Section.Live to "Channels")
                    for ((i, t) in tabs.withIndex()) {
                        val m = if (i == 0) Modifier.focusRequester(first).focusBorder() else Modifier.focusBorder()
                        if (sec == t.first) Button(onClick = { sec = t.first }, modifier = m) { Text(t.second) }
                        else OutlinedButton(onClick = { sec = t.first }, modifier = m) { Text(t.second) }
                    }
                }
                TvTextField(
                    value = q,
                    onValueChange = { q = it },
                    label = "Search by name",
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (results.isEmpty()) "Nothing found. Only lists already loaded on this device are searched, so open that section once first."
                    else "Select one to add it",
                    style = MaterialTheme.typography.bodySmall
                )
                LazyColumn(Modifier.height(250.dp)) {
                    items(results) { ch ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .focusBorder()
                                .clickable {
                                    vm.kidsAdd(sec, ch)
                                    Toast.makeText(ctx, "Added to Kids", Toast.LENGTH_SHORT).show()
                                }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Artwork(ch.art, poster = sec != Section.Live)
                            Spacer(Modifier.width(10.dp))
                            Text(vm.chTitle(ch, sec), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                OutlinedButton(
                    onClick = { vm.kidsAddOpen = false },
                    modifier = Modifier.focusBorder()
                ) { Text("Done") }
            }
        }
    }
}


// Shown after the app crashed, so the cause can be read without a computer
@Composable
fun CrashDialog(text: String, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.width(900.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The app closed unexpectedly last time", style = MaterialTheme.typography.titleLarge)
                Text(
                    text.take(1800),
                    fontSize = 11.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    maxLines = 28
                )
                Button(onClick = onClose, modifier = Modifier.focusRequester(first).focusBorder()) { Text("Close") }
            }
        }
    }
}
