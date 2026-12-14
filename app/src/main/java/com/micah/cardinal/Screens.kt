package com.micah.cardinal

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.media3.ui.PlayerView
import androidx.compose.ui.text.font.FontWeight
import androidx.media3.common.C
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- Theme: Nightfall (deep navy + cyan + violet) ----------
private val CardBlack = Color(0xFF070B14)
private val CardSurface = Color(0xFF111827)
private val CardMaroon = Color(0xFF22D3EE)   // accent (electric cyan)
private val CardFill = Color(0xFF0E7490)     // accent as a fill behind white text
private val CardMaroonSoft = Color(0xFF15303F)

@Composable
fun CardinalTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = CardFill,
            onPrimary = Color.White,
            background = CardBlack,
            onBackground = Color.White,
            surface = CardSurface,
            onSurface = Color.White,
            error = Color(0xFFFF6B6B)
        ),
        content = content
    )
}

// White outline on whatever the remote has selected. Put it BEFORE .clickable
@Composable
fun Modifier.focusBorder(onFocusChange: (Boolean) -> Unit = {}): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged {
            focused = it.isFocused
            onFocusChange(it.isFocused)
        }
        .border(
            width = if (focused) 3.dp else 0.dp,
            color = if (focused) Color.White else Color.Transparent,
            shape = RoundedCornerShape(8.dp)
        )
}

private class HoldState {
    var job: Job? = null
    var held = false
}

// Remote's Select button: a quick press does onClick, pressing and HOLDING (about 0.6 s) does onHold.
// Put it BEFORE .clickable
@Composable
fun Modifier.selectOrHold(onHold: () -> Unit, onClick: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val st = remember { HoldState() }
    return this.onPreviewKeyEvent { e ->
        if (e.key != Key.DirectionCenter && e.key != Key.Enter) return@onPreviewKeyEvent false
        when (e.type) {
            KeyEventType.KeyDown -> {
                if (e.nativeKeyEvent.repeatCount == 0 && st.job == null) {
                    st.held = false
                    st.job = scope.launch {
                        delay(600)
                        st.held = true
                        onHold()
                    }
                }
                true
            }
            KeyEventType.KeyUp -> {
                val wasHeld = st.held
                st.job?.cancel()
                st.job = null
                st.held = false
                if (!wasHeld) onClick()
                true
            }
            else -> false
        }
    }
}

// Text box that does NOT start typing (or open the keyboard) just because the remote lands on it.
// Press Select to start typing; press Done on the keyboard, or move away, to finish.
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    focusRequester: FocusRequester? = null
) {
    var editing by remember { mutableStateOf(false) }
    var everEdited by remember { mutableStateOf(false) }
    val ownRequester = remember { FocusRequester() }
    val outer = focusRequester ?: ownRequester
    val inner = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(editing) {
        if (editing) {
            everEdited = true
            delay(50)
            try { inner.requestFocus() } catch (e: Exception) { }
            keyboard?.show()
        } else if (everEdited) {
            keyboard?.hide()
            try { outer.requestFocus() } catch (e: Exception) { }
        }
    }

    Box(
        modifier
            .focusRequester(outer)
            .focusBorder()
            .clickable { editing = true }
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = !editing,
            singleLine = true,
            label = label?.let { { Text(it) } },
            placeholder = placeholder?.let { { Text(it) } },
            visualTransformation = visualTransformation,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { editing = false }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(inner)
                .focusProperties { canFocus = editing }
                .onFocusChanged { if (!it.isFocused && editing) editing = false }
        )
    }
}

// ---------- Login ----------
@Composable
fun LoginScreen(vm: AppViewModel) {
    var tabName by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    // When adding another login, Back returns to the channels
    ExitConfirm(enabled = !vm.canCancelLogin())
    BackHandler(enabled = vm.canCancelLogin()) { vm.cancelAdd() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 600.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Extreme IPTV", style = MaterialTheme.typography.displayMedium, color = CardMaroon)
            TvTextField(
                value = tabName, onValueChange = { tabName = it },
                label = "Tab name (optional)",
                modifier = Modifier.fillMaxWidth()
            )
            TvTextField(
                value = user, onValueChange = { user = it },
                label = "Username",
                modifier = Modifier.fillMaxWidth()
            )
            TvTextField(
                value = pass, onValueChange = { pass = it },
                label = "Password",
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            TvTextField(
                value = server, onValueChange = { server = it },
                label = "Server (e.g. http://example.com:8080)",
                modifier = Modifier.fillMaxWidth()
            )
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = { vm.login(tabName, server, user, pass) },
                enabled = !vm.loading,
                modifier = Modifier.focusBorder()
            ) { Text(if (vm.loading) "Connecting..." else "Sign in") }
        }
    }
}

// ---------- Category picker (used for Live TV, Movies and Series) ----------
@Composable
fun CategoryScreen(vm: AppViewModel) {
    ExitConfirm(enabled = !vm.canCancelPicker())
    BackHandler(enabled = vm.canCancelPicker()) { vm.cancelPicker() }

    val err = vm.error
    val ctx = LocalContext.current
    // Wrap-around: Down on the last category jumps to "Save and continue"; Up on the top buttons jumps to the last category
    val saveFr = remember { FocusRequester() }
    val lastFr = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val pickerScope = rememberCoroutineScope()
    val goToEnd: () -> Unit = {
        pickerScope.launch {
            listState.scrollToItem((vm.categories.size - 1).coerceAtLeast(0))
            delay(80)
            try { lastFr.requestFocus() } catch (e: Exception) { }
        }
    }
    val upToEnd = Modifier.onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && vm.categories.isNotEmpty()) { goToEnd(); true } else false
    }
    Column(Modifier.fillMaxSize().padding(48.dp)) {
        Text("Choose your ${vm.section.label} categories", style = MaterialTheme.typography.headlineMedium)
        Text("${vm.selected.size} selected", color = MaterialTheme.colorScheme.primary)
        Row(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(
                onClick = { vm.save() },
                enabled = vm.selected.isNotEmpty(),
                modifier = Modifier.focusRequester(saveFr).then(upToEnd).focusBorder()
            ) { Text("Save and continue") }
            OutlinedButton(
                onClick = { vm.selectAll() },
                modifier = Modifier.then(upToEnd).focusBorder()
            ) { Text("Select all") }
            OutlinedButton(
                onClick = { vm.clearAll() },
                modifier = Modifier.then(upToEnd).focusBorder()
            ) { Text("Clear all") }
            if (vm.section == Section.Live) {
                OutlinedButton(
                    onClick = {
                        val n = vm.selectUs()
                        Toast.makeText(
                            ctx,
                            if (n > 0) "Selected $n US categories" else "No US categories found",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.then(upToEnd).focusBorder()
                ) { Text("Select US") }
            }
        }
        when {
            vm.loading -> Text("Loading categories...")
            err != null -> Text(err, color = MaterialTheme.colorScheme.error)
            else -> LazyColumn(state = listState) {
                itemsIndexed(vm.categories, key = { _, c -> c.category_id }) { idx, cat ->
                    val isLast = idx == vm.categories.size - 1
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (isLast) Modifier
                                    .focusRequester(lastFr)
                                    .onPreviewKeyEvent { e ->
                                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                                            try { saveFr.requestFocus() } catch (ex: Exception) { }
                                            true
                                        } else false
                                    }
                                else Modifier
                            )
                            .focusBorder()
                            .clickable { vm.toggle(cat.category_id) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = cat.category_id in vm.selected, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(cat.category_name)
                    }
                }
            }
        }
    }
}

// Sends focus to the search box. Returns false (so the normal arrow movement carries on) if the box is not on screen.
private fun focusSearch(search: FocusRequester): Boolean =
    try { search.requestFocus() } catch (e: Exception) { false }

// ---------- Home: sections, categories, list, player ----------
@Composable
fun HomeScreen(vm: AppViewModel) {
    // One search box shared by the three panes so Left / Right can always reach it
    val searchFr = remember { FocusRequester() }
    ExitConfirm(
        enabled = !vm.fullscreen && !vm.sportsOpen && !vm.kidsOpen && !vm.localOpen && vm.movingId == null && !vm.multiOpen &&
            !(vm.section == Section.Series && vm.openSeries != null)
    )
    BackHandler(enabled = vm.fullscreen) { vm.exitFullscreen() }
    BackHandler(enabled = vm.movingId != null && !vm.fullscreen) { vm.cancelMove() }
    BackHandler(enabled = vm.sportsOpen && !vm.fullscreen) { vm.sportsOpen = false }

    Column(Modifier.fillMaxSize()) {
        if (!vm.fullscreen) TopBar(vm)
        if (vm.localOpen && !vm.fullscreen && !vm.sportsOpen && !vm.kidsOpen) {
            LocalScreen(vm, Modifier.weight(1f).fillMaxWidth())
        } else if (vm.kidsOpen && !vm.fullscreen && !vm.sportsOpen) {
            KidsScreen(vm, Modifier.weight(1f).fillMaxWidth())
        } else if (vm.sportsOpen && !vm.fullscreen) {
            SportsScreen(vm, Modifier.weight(1f).fillMaxWidth())
        } else Row(Modifier.weight(1f).fillMaxWidth()) {
            if (!vm.fullscreen) {
                CategoryPane(vm, searchFr)
                ChannelPane(vm, searchFr)
            }
            // Right side: the player, with the program guide underneath on Live TV only
            val showGuide = !vm.fullscreen && vm.section == Section.Live
            val showDesc = !vm.fullscreen && vm.section != Section.Live     // Movies and Series: description under the player
            Column(Modifier.weight(1f).fillMaxHeight()) {
                PlayerPane(
                    vm,
                    if (showGuide || showDesc) Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    else Modifier.weight(1f).fillMaxWidth(),
                    searchFr
                )
                if (showGuide) EpgPanel(vm, Modifier.weight(1f).fillMaxWidth())
                if (showDesc) DescriptionPanel(vm, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }

    vm.resumeAsk?.let { ResumeDialog(vm, it) }
    vm.menuChannel?.let { ChannelMenuDialog(vm, it) }
    vm.menuCategory?.let { CategoryMenuDialog(vm, it) }
    if (vm.multiOpen) MultiView(vm)
    if (vm.favAsk != null && !vm.fullscreen && !vm.multiOpen) FavAskDialog(vm)
    AlertHost(vm)
}

@Composable
fun TopBar(vm: AppViewModel) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(Color(0xFF0C1220))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // One tab per login, with a "+" tab to add another
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(vm.accounts, key = { it.id }) { a ->
                AccountTab(a.name, a.id == vm.activeId) { vm.switchAccount(a.id) }
            }
            item { AccountTab("+", false) { vm.startAddAccount() } }
        }
        Spacer(Modifier.width(12.dp))
        OutlinedButton(
            onClick = { vm.updateList() },
            enabled = !vm.refreshing,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            modifier = Modifier.focusBorder()
        ) { Text(if (vm.refreshing) "Updating..." else "Update list") }
        Spacer(Modifier.width(12.dp))
        Button(
            onClick = { vm.openSettings() },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            modifier = Modifier.focusBorder()
        ) { Text("Settings") }
    }
}

@Composable
fun AccountTab(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = Color.White,
        modifier = Modifier
            .widthIn(max = 160.dp)
            .background(
                if (active) MaterialTheme.colorScheme.primary else CardMaroonSoft,
                RoundedCornerShape(8.dp)
            )
            .focusBorder()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaneRow(
    text: String,
    selected: Boolean,
    strong: Boolean = false,
    onMenu: (() -> Unit)? = null,
    moving: Boolean = false,
    onMove: (Int) -> Unit = {},
    onPlace: () -> Unit = {},
    index: Int = 0,
    onClick: () -> Unit
) {
    val fr = remember { FocusRequester() }
    val biv = remember { BringIntoViewRequester() }
    // While moving: keep the row focused and scrolled into view as it slides
    LaunchedEffect(moving) {
        if (moving) {
            delay(100)
            try { fr.requestFocus() } catch (e: Exception) { }
        }
    }
    LaunchedEffect(moving, index) {
        if (moving) {
            delay(50)
            try { biv.bringIntoView() } catch (e: Exception) { }
        }
    }
    val bg = when {
        moving -> Color(0xFF8B5CF6)
        !selected -> Color.Transparent
        strong -> MaterialTheme.colorScheme.primary
        else -> CardMaroonSoft
    }
    Text(
        if (moving) "↕ $text" else text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = Color.White,
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(biv)
            .background(bg, RoundedCornerShape(8.dp))
            .focusRequester(fr)
            .focusBorder()
            .onPreviewKeyEvent { e ->
                if (moving) {
                    // Everything is captured while a category is being moved
                    when (e.key) {
                        Key.DirectionUp -> { if (e.type == KeyEventType.KeyDown) onMove(-1); true }
                        Key.DirectionDown -> { if (e.type == KeyEventType.KeyDown) onMove(1); true }
                        Key.DirectionCenter, Key.Enter -> { if (e.type == KeyEventType.KeyDown) onPlace(); true }
                        Key.DirectionLeft, Key.DirectionRight, Key.Menu -> true
                        else -> false
                    }
                } else
                    if (onMenu != null && e.type == KeyEventType.KeyDown && e.key == Key.Menu) {
                        onMenu()
                        true
                    } else false
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    )
}

@Composable
fun CategoryPane(vm: AppViewModel, search: FocusRequester) {
    LazyColumn(
        Modifier
            .width(220.dp)
            .fillMaxHeight()
            .background(Color(0xFF0C1220))
            .padding(8.dp)
            // Right from anywhere in this list goes to the search box (not while a category is being moved)
            .onPreviewKeyEvent { e ->
                if (vm.movingId == null && e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) {
                    focusSearch(search)
                } else false
            }
    ) {
        // Switch between Live TV / Movies / Series
        items(Section.values().toList()) { s ->
            PaneRow(s.label, vm.section == s, strong = true) { vm.switchSection(s) }
        }
        item { PaneRow("Sports", false, strong = true) { vm.kidsOpen = false; vm.localOpen = false; vm.sportsOpen = true } }
        item {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1F2A3D)))
            Spacer(Modifier.height(8.dp))
        }
        item {
            PaneRow("Favorites", vm.activeCategory == FAVORITES) { vm.selectCategory(FAVORITES) }
        }
        if (vm.section.hasRecent) {
            item {
                PaneRow("Recently watched", vm.activeCategory == RECENT) { vm.selectCategory(RECENT) }
            }
        }
        itemsIndexed(vm.homeCategories, key = { _, c -> c.category_id }) { i, c ->
            PaneRow(
                vm.catName(c),
                vm.activeCategory == c.category_id,
                onMenu = { vm.menuCategory = c },
                moving = vm.movingId == c.category_id,
                onMove = { vm.moveHeld(it) },
                onPlace = { vm.placeMove() },
                index = i
            ) { vm.selectCategory(c.category_id) }
        }
        item {
            Text(
                if (vm.movingId != null) "Up/Down to move, Select to place, Back to cancel"
                else "Menu button on a category: move or rename it",
                style = MaterialTheme.typography.labelSmall,
                color = if (vm.movingId != null) Color(0xFFA78BFA) else Color(0xFF7C8AA3),
                modifier = Modifier.padding(8.dp)
            )
        }
    }
}

@Composable
fun ChannelPane(vm: AppViewModel, search: FocusRequester) {
    if (vm.section == Section.Series && vm.openSeries != null) EpisodePane(vm)
    else ChannelListPane(vm, search)
}

@Composable
private fun ChannelListPane(vm: AppViewModel, search: FocusRequester) {
    // After Back from full screen (or from an episode list), go back to the row that was highlighted
    val restoreId = remember { if (vm.restoreList) vm.lastListId else null }
    val restoreFr = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.restoreList = false }

    val list = vm.visibleChannels()
    val title = when {
        vm.query.isNotBlank() -> "Search results"
        vm.activeCategory == FAVORITES -> "Favorites"
        vm.activeCategory == RECENT -> "Recently watched"
        else -> vm.homeCategories.firstOrNull { it.category_id == vm.activeCategory }?.let { vm.catName(it) } ?: ""
    }
    val noun = when (vm.section) {
        Section.Live -> "a channel"
        Section.Movies -> "a movie"
        Section.Series -> "a series"
    }
    LaunchedEffect(list.isNotEmpty()) {
        if (restoreId != null && !restored && list.isNotEmpty()) {
            val idx = list.indexOfFirst { it.id == restoreId }
            restored = true
            if (idx >= 0) {
                listState.scrollToItem(idx)
                delay(150)
                try { restoreFr.requestFocus() } catch (e: Exception) { }
            }
        }
    }
    Column(
        Modifier
            .width(340.dp)
            .fillMaxHeight()
            .padding(8.dp)
    ) {
        TvTextField(
            value = vm.query,
            onValueChange = { vm.query = it },
            placeholder = "Search ${vm.section.label}",
            modifier = Modifier.fillMaxWidth(),
            focusRequester = search
        )
        Text(
            "$title (${list.size})",
            modifier = Modifier.padding(vertical = 8.dp),
            color = MaterialTheme.colorScheme.primary
        )
        when {
            list.isEmpty() && vm.refreshing && vm.channels.isEmpty() -> Text("Loading...")
            list.isEmpty() && vm.activeCategory == FAVORITES && vm.query.isBlank() ->
                Text("No favorites yet. Open a category, highlight $noun, and press and hold Select on your remote.")
            list.isEmpty() && vm.activeCategory == RECENT && vm.query.isBlank() ->
                Text("Nothing watched yet. ${vm.section.label} you play will show up here.")
            list.isEmpty() -> Text("Nothing here.")
            else -> LazyColumn(state = listState) {
                itemsIndexed(list) { _, ch -> ChannelRow(vm, ch, if (ch.id == restoreId) restoreFr else null) }
            }
        }
    }
}

// Small picture beside a row: a wide logo for channels, a tall poster for movies and series
@Composable
fun Artwork(url: String?, poster: Boolean) {
    val w = if (poster) 40.dp else 56.dp
    val h = if (poster) 58.dp else 40.dp
    Box(
        Modifier
            .size(w, h)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF172033))
    ) {
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = if (poster) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelRow(vm: AppViewModel, ch: Channel, focusReq: FocusRequester? = null) {
    val live = vm.section == Section.Live
    val playing = vm.section != Section.Series &&
            vm.playingKind == vm.section && vm.nowPlaying?.id == ch.id
    val fav = ch.id in vm.favoriteIds
    var rowFocused by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val open: () -> Unit = {
        when (vm.section) {
            Section.Live -> if (playing) vm.fullscreen = true else vm.play(ch)
            Section.Movies -> vm.openMovie(ch)
            Section.Series -> vm.showSeries(ch)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (playing) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(8.dp)
            )
            .then(if (focusReq != null) Modifier.focusRequester(focusReq) else Modifier)
            .focusBorder {
                rowFocused = it
                if (it) {
                    vm.lastListId = ch.id
                    if (!live) { vm.detailItem = ch; vm.detailSec = vm.section }
                }
            }
            // Menu button: more options (move up/down in Favorites, remove from Recently watched)
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.key == Key.Menu) {
                    vm.menuChannel = ch
                    true
                } else false
            }
            // Hold Select: add to / remove from Favorites. Quick press: play / open.
            .selectOrHold(
                onHold = {
                    val wasFav = ch.id in vm.favoriteIds
                    vm.toggleFavorite(ch.id)
                    Toast.makeText(
                        ctx,
                        if (wasFav) "Removed from favorites" else "Added to favorites",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onClick = open
            )
            .clickable { open() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(ch.art, poster = !live)
        Spacer(Modifier.width(10.dp))
        // A long title scrolls sideways while the row is highlighted
        Text(
            vm.chTitle(ch),
            modifier = Modifier
                .weight(1f)
                .then(if (rowFocused) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier),
            maxLines = 1,
            overflow = if (rowFocused) TextOverflow.Clip else TextOverflow.Ellipsis
        )
        if (live && ch.id in vm.hidden) {
            Text("HIDDEN", color = Color(0xFF7C8AA3), fontSize = 10.sp, modifier = Modifier.padding(start = 6.dp))
        } else if (live && vm.isDead(ch.id)) {
            Text("NO SIGNAL", color = Color(0xFFFFB300), fontSize = 10.sp, modifier = Modifier.padding(start = 6.dp))
        }
        if (vm.section == Section.Movies && vm.isWatched(Section.Movies, ch.id)) WatchedDot()
        if (fav) Text("\u2605", color = Color(0xFFFFC857))
    }
}

// Small blue circle with a black check: this movie or episode has been watched
@Composable
fun WatchedDot(modifier: Modifier = Modifier) {
    Box(
        modifier.padding(start = 6.dp).size(18.dp).background(Color(0xFF3B82F6), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text("\u2713", color = Color.Black, fontSize = 12.sp, lineHeight = 12.sp, fontWeight = FontWeight.Black)
    }
}

// ---------- Episode list for a series ----------
@Composable
fun EpisodePane(vm: AppViewModel) {
    BackHandler { vm.restoreList = true; vm.closeSeries() }
    // Coming back from watching an episode: land on that episode
    var restoreEpId by remember { mutableStateOf(if (vm.restoreList) vm.lastEpisodeId else null) }
    val epFr = remember { FocusRequester() }
    val epState = rememberLazyListState()
    var epRestored by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.restoreList = false }
    // Opening a series you have watched before: land on the episode you played last
    LaunchedEffect(vm.jumpEpisodeId) {
        val j = vm.jumpEpisodeId
        if (j != null) {
            restoreEpId = j
            epRestored = false
            vm.jumpEpisodeId = null
        }
    }

    val err = vm.episodesError
    Column(
        Modifier
            .width(340.dp)
            .fillMaxHeight()
            .padding(8.dp)
    ) {
        Text(
            vm.openSeries?.let { vm.chTitle(it, Section.Series) } ?: "",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            "Press Back to return to the list",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        val seasons = remember(vm.episodes) {
            vm.episodes.map { it.season?.trim().takeUnless { x -> x.isNullOrEmpty() } ?: "?" }.distinct()
                .sortedWith(compareBy<String>({ it.toIntOrNull() == null }, { it.toIntOrNull() ?: 0 }, { it }))
        }
        val curSeason = vm.selectedSeason ?: seasons.firstOrNull()
        var seasonMenu by remember { mutableStateOf(false) }
        if (!vm.episodesLoading && err == null && seasons.size > 1) {
            OutlinedButton(
                onClick = { seasonMenu = !seasonMenu },
                modifier = Modifier.fillMaxWidth().focusBorder()
            ) { Text("Season $curSeason   " + if (seasonMenu) "\u25B2" else "\u25BC") }
            if (seasonMenu) {
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(seasons) { sn ->
                        Text(
                            "Season $sn" + if (sn == curSeason) "  \u2713" else "",
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusBorder()
                                .clickable { vm.selectedSeason = sn; seasonMenu = false }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        val shown = remember(vm.episodes, curSeason) {
            if (seasons.size > 1) vm.episodes.filter { (it.season?.trim().takeUnless { x -> x.isNullOrEmpty() } ?: "?") == curSeason } else vm.episodes
        }
        LaunchedEffect(shown.size, vm.episodesLoading, restoreEpId) {
            if (restoreEpId != null && !epRestored && !vm.episodesLoading) {
                val idx = shown.indexOfFirst { it.id == restoreEpId }
                if (idx >= 0) {
                    epRestored = true
                    epState.scrollToItem(idx)
                    delay(150)
                    try { epFr.requestFocus() } catch (e: Exception) { }
                }
            }
        }
        when {
            vm.episodesLoading -> Text("Loading episodes...")
            err != null -> Text(err, color = MaterialTheme.colorScheme.error)
            else -> LazyColumn(state = epState) {
                items(shown) { ep ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (ep.id == restoreEpId) Modifier.focusRequester(epFr) else Modifier)
                            .focusBorder { if (it) vm.detailEpisode = ep }
                            .clickable { vm.openEpisode(ep) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ep.label,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (vm.isWatched(Section.Series, ep.id)) WatchedDot()
                    }
                }
            }
        }
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// ---------- Video player ----------
@Composable
fun PlayerPane(vm: AppViewModel, modifier: Modifier, search: FocusRequester) {
    val fr = remember { FocusRequester() }
    val ctx = LocalContext.current
    var barKey by remember { mutableStateOf(0) }
    var barVisible by remember { mutableStateOf(false) }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var behind by remember { mutableStateOf(0L) }       // live only: how far behind the live edge
    var paused by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(false) }
    var playerFocused by remember { mutableStateOf(false) }

    // Channel name for 5 seconds each time you change channel with Up/Down
    LaunchedEffect(vm.zapCount) {
        if (vm.zapCount > 0) {
            bannerVisible = true
            delay(5000)
            bannerVisible = false
        }
    }

    // Leaving fullscreen (Back) cancels the "next episode" countdown
    LaunchedEffect(vm.fullscreen) {
        if (!vm.fullscreen) vm.cancelNextUp()
    }

    LaunchedEffect(vm.fullscreen) {
        if (vm.fullscreen) {
            delay(100)
            try { fr.requestFocus() } catch (e: Exception) { }
        }
    }

    // Progress bar after you seek or pause; it stays up for as long as playback is paused
    LaunchedEffect(barKey) {
        if (barKey > 0) {
            barVisible = true
            val end = System.currentTimeMillis() + 4000
            while (true) {
                val p = vm.player
                pos = p.currentPosition
                dur = p.duration.coerceAtLeast(0L)
                behind = p.currentLiveOffset.let { if (it == C.TIME_UNSET) 0L else it.coerceAtLeast(0L) }
                paused = !p.playWhenReady
                if (!paused && System.currentTimeMillis() >= end) break
                delay(250)
            }
            barVisible = false
        }
    }

    fun seekBy(ms: Long) {
        val p = vm.player
        if (!p.isCurrentMediaItemSeekable) {
            Toast.makeText(ctx, "This stream can't be rewound", Toast.LENGTH_SHORT).show()
            barKey++
            return
        }
        val t = p.currentPosition + ms
        val end = p.duration
        p.seekTo(if (end > 0) t.coerceIn(0L, end) else t.coerceAtLeast(0L))
        barKey++
    }

    fun togglePlay() {
        val p = vm.player
        if (p.playWhenReady) p.pause() else p.play()
        barKey++
    }

    Box(
        modifier
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val vod = vm.playingKind != Section.Live
                when (e.key) {
                    Key.DirectionCenter, Key.Enter -> when {
                        vm.nextUp != null && vm.fullscreen -> { vm.playNextNow(); true }
                        vm.nowPlaying == null -> false
                        !vm.fullscreen -> { vm.fullscreen = true; true }
                        else -> { togglePlay(); true }
                    }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause ->
                        if (vm.fullscreen && vm.nowPlaying != null) { togglePlay(); true } else false
                    Key.Menu -> if (vm.fullscreen) {
                        vm.toggleSubtitles()
                        Toast.makeText(
                            ctx,
                            if (vm.subtitlesOn) "Subtitles on" else "Subtitles off",
                            Toast.LENGTH_SHORT
                        ).show()
                        true
                    } else false
                    Key.DirectionLeft, Key.MediaRewind ->
                        if (vm.fullscreen && vm.nowPlaying != null) { seekBy(-10_000); true }
                        else if (!vm.fullscreen && e.key == Key.DirectionLeft) focusSearch(search)   // small player: Left goes to the search box
                        else false
                    Key.DirectionRight, Key.MediaFastForward ->
                        if (vm.fullscreen && vm.nowPlaying != null) { seekBy(10_000); true } else false
                    Key.DirectionUp -> if (!vod && vm.fullscreen) { if (!vm.zapSportsGame(-1)) vm.zap(-1); true } else false
                    Key.DirectionDown -> if (!vod && vm.fullscreen) { if (!vm.zapSportsGame(1)) vm.zap(1); true } else false
                    else -> false
                }
            }
            .focusRequester(fr)
            .onFocusChanged { playerFocused = it.isFocused }
            .focusable()
    ) {
        AndroidView(
            factory = { ctx ->
                (android.view.LayoutInflater.from(ctx).inflate(R.layout.player_texture, null) as PlayerView).apply {
                    useController = false
                    keepScreenOn = true
                    player = vm.player
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        // Movies and Series: show the artwork of the highlighted title in the mini player.
        // The video comes back when the highlighted movie is the one playing, or while you browse
        // the episodes of a series that is already playing.
        val artSec = vm.section
        val artItem: Channel? = if (artSec == Section.Series && vm.openSeries != null) vm.openSeries
            else if (vm.detailSec == artSec) vm.detailItem else null
        val artUrl = artItem?.art
        val isPlayingIt = vm.nowPlaying != null && when {
            artSec == Section.Movies -> vm.playingKind == Section.Movies && vm.nowPlaying?.id == artItem?.id
            artSec == Section.Series && vm.openSeries != null -> true
            else -> false
        }
        val showArt = !vm.fullscreen && artSec != Section.Live && artUrl != null && !isPlayingIt
        if (showArt) {
            Box(Modifier.matchParentSize().background(Color(0xFF0C1220))) {
                AsyncImage(
                    model = artUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(6.dp)
                )
            }
        }
        if (vm.nowPlaying == null && !showArt) {
            Text("Pick something to start watching", modifier = Modifier.align(Alignment.Center))
        }
        // Burgundy highlight on the mini player while the cursor is on it
        if (playerFocused && !vm.fullscreen) {
            Box(Modifier.matchParentSize().border(5.dp, CardMaroon))
        }
        vm.playerError?.let {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
                    .widthIn(max = 760.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                vm.playerDetail?.let { d ->
                    Text(d, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
                Text(
                    "Select the channel again to retry.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (vm.playingKind == Section.Live) {
                    Text(
                        "To hide a channel that never works, press Menu on it in the list.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        vm.retryNote?.let {
            if (vm.playerError == null) {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium.copy(shadow = Shadow(Color.Black, Offset(2f, 2f), 10f)),
                    modifier = Modifier.align(Alignment.TopEnd).padding(24.dp)
                )
            }
        }
        // Channel name when you flip channels with Up/Down
        if (bannerVisible && vm.fullscreen && vm.playingKind == Section.Live) {
            vm.nowPlaying?.let { ch ->
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(32.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(ch.art, poster = false)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        vm.chTitle(ch, vm.playingKind),
                        style = MaterialTheme.typography.titleLarge.copy(
                            shadow = Shadow(Color.Black, Offset(2f, 2f), 10f)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 600.dp)
                    )
                }
            }
        }
        // Next episode countdown
        vm.nextUp?.let { nx ->
            if (vm.fullscreen) {
                Column(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(48.dp)
                        .background(Color(0xCC000000), RoundedCornerShape(12.dp))
                        .border(2.dp, CardMaroon, RoundedCornerShape(12.dp))
                        .padding(20.dp)
                        .widthIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Up next in ${vm.nextUpSecs}", style = MaterialTheme.typography.labelLarge, color = Color(0xFFA9B8D0))
                    Text(nx.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("Select: play now    Back: stop", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA9B8D0))
                }
            }
        }
        // Pause / scrub bar (movies, episodes and live TV)
        if (barVisible && vm.fullscreen) {
            val live = vm.playingKind == Section.Live
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color(0x99000000))
                    .padding(32.dp)
            ) {
                LinearProgressIndicator(
                    progress = {
                        if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f)
                        else if (live) 1f else 0f
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                val status = when {
                    live && behind > 5_000L -> "${fmt(behind)} behind live"
                    live -> "LIVE"
                    else -> "${fmt(pos)} / ${fmt(dur)}"
                }
                Text(
                    (if (paused) "Paused  •  " else "") + status,
                    style = MaterialTheme.typography.bodySmall
                )
                if (live) {
                    Text(
                        "Select: pause    ◀ ▶: 10 sec    ▲ ▼: change channel",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFA9B8D0)
                    )
                }
            }
        }
    }
}

// ---------- Menu button options for a channel, movie or series ----------
@Composable
fun ChannelMenuDialog(vm: AppViewModel, ch: Channel) {
    val first = remember { FocusRequester() }
    var renaming by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(vm.chTitle(ch)) }
    LaunchedEffect(renaming) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    val fav = ch.id in vm.favoriteIds
    val canMove = fav && vm.activeCategory == FAVORITES && vm.query.isBlank()
    val canForget = vm.activeCategory == RECENT && vm.query.isBlank()

    Dialog(onDismissRequest = { vm.menuChannel = null }) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(vm.chTitle(ch), style = MaterialTheme.typography.titleLarge)
                if (renaming) {
                    Box(Modifier.focusRequester(first)) {
                        TvTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = "Name",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = { vm.renameChannel(ch, text); vm.menuChannel = null },
                        modifier = Modifier.focusBorder()
                    ) { Text("Save name") }
                    OutlinedButton(
                        onClick = { renaming = false },
                        modifier = Modifier.focusBorder()
                    ) { Text("Cancel") }
                } else {
                    Button(
                        onClick = { vm.toggleFavorite(ch.id); vm.menuChannel = null },
                        modifier = Modifier.focusRequester(first).focusBorder()
                    ) { Text(if (fav) "Remove from favorites" else "Add to favorites") }

                    Button(
                        onClick = { text = vm.chTitle(ch); renaming = true },
                        modifier = Modifier.focusBorder()
                    ) { Text("Rename") }
                    if (vm.hasCustomChannelName(ch)) {
                        Button(
                            onClick = { vm.renameChannel(ch, ""); vm.menuChannel = null },
                            modifier = Modifier.focusBorder()
                        ) { Text("Use original name (${ch.title})") }
                    }
                    if (canMove) {
                        Button(
                            onClick = { vm.moveFavorite(ch.id, -1) },
                            modifier = Modifier.focusBorder()
                        ) { Text("Move up") }
                        Button(
                            onClick = { vm.moveFavorite(ch.id, 1) },
                            modifier = Modifier.focusBorder()
                        ) { Text("Move down") }
                    }
                    if (canForget) {
                        Button(
                            onClick = { vm.removeRecent(ch.id); vm.menuChannel = null },
                            modifier = Modifier.focusBorder()
                        ) { Text("Remove from recently watched") }
                    }
                    if (vm.section == Section.Live) {
                        if (ch.id in vm.hidden) {
                            Button(
                                onClick = { vm.unhideChannel(ch); vm.menuChannel = null },
                                modifier = Modifier.focusBorder()
                            ) { Text("Show this channel again") }
                        } else {
                            Button(
                                onClick = { vm.hideChannel(ch); vm.menuChannel = null },
                                modifier = Modifier.focusBorder()
                            ) { Text(if (vm.isDead(ch.id)) "Hide this channel (it keeps failing)" else "Hide this channel") }
                        }
                    }
                    OutlinedButton(
                        onClick = { vm.menuChannel = null },
                        modifier = Modifier.focusBorder()
                    ) { Text("Close") }
                }
            }
        }
    }
}

// ---------- Menu button options for a category: move or rename ----------
@Composable
fun CategoryMenuDialog(vm: AppViewModel, cat: Category) {
    val first = remember { FocusRequester() }
    var renaming by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(vm.catName(cat)) }
    LaunchedEffect(renaming) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }

    Dialog(onDismissRequest = { vm.menuCategory = null }) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(vm.catName(cat), style = MaterialTheme.typography.titleLarge)
                if (renaming) {
                    Box(Modifier.focusRequester(first)) {
                        TvTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = "Category name",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = { vm.renameCategory(cat, text); vm.menuCategory = null },
                        modifier = Modifier.focusBorder()
                    ) { Text("Save name") }
                    OutlinedButton(
                        onClick = { renaming = false },
                        modifier = Modifier.focusBorder()
                    ) { Text("Cancel") }
                } else {
                    Button(
                        onClick = { vm.startMove(cat) },
                        modifier = Modifier.focusRequester(first).focusBorder()
                    ) { Text("Move (Up/Down, then Select)") }
                    Button(
                        onClick = { text = vm.catName(cat); renaming = true },
                        modifier = Modifier.focusBorder()
                    ) { Text("Rename") }
                    if (vm.hasCustomName(cat)) {
                        Button(
                            onClick = { vm.renameCategory(cat, ""); vm.menuCategory = null },
                            modifier = Modifier.focusBorder()
                        ) { Text("Use original name (${cat.category_name})") }
                    }
                    OutlinedButton(
                        onClick = { vm.menuCategory = null },
                        modifier = Modifier.focusBorder()
                    ) { Text("Close") }
                }
            }
        }
    }
}

// ---------- Settings ----------
@Composable
fun SettingsButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .focusBorder()
    ) { Text(text) }
}

@Composable
fun SettingsScreen(vm: AppViewModel) {
    BackHandler { vm.closeSettings() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Settings", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
            SettingsButton("Edit Live TV categories") { vm.editCategories(Section.Live) }
            SettingsButton("Edit Movies categories") { vm.editCategories(Section.Movies) }
            SettingsButton("Edit Series categories") { vm.editCategories(Section.Series) }
            SettingsButton("Subtitles: ${if (vm.subtitlesOn) "On" else "Off"}") { vm.toggleSubtitles() }
            SettingsButton("Sign out of this login") { vm.signOut() }
            OutlinedButton(
                onClick = { vm.closeSettings() },
                modifier = Modifier.fillMaxWidth().focusBorder()
            ) { Text("Back") }
        }
    }
}

// ---------- Program guide (under the mini player) ----------
@Composable
fun EpgPanel(vm: AppViewModel, modifier: Modifier) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val ch = if (vm.playingKind == Section.Live) vm.nowPlaying else null
    val playingId = ch?.id
    val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }

    // Loads the guide for the playing channel, then keeps the clock and guide fresh
    LaunchedEffect(playingId) {
        delay(250)
        while (true) {
            now = System.currentTimeMillis()
            vm.loadGuide(ch)
            delay(30_000)
        }
    }

    val ready = vm.guideFor == (playingId ?: "")
    val upcoming = if (ready) vm.guide.filter { it.endMs > now } else emptyList()
    val current = upcoming.firstOrNull()?.takeIf { it.startMs <= now }
    val later = if (current != null) upcoming.drop(1) else upcoming

    Column(
        modifier
            .background(Color(0xFF0C1220))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text("Program guide", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (ch != null) {
            Text(vm.chTitle(ch, Section.Live), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))

        when {
            ch == null -> Text("Pick a live channel to see what's on.", style = MaterialTheme.typography.bodyMedium)
            !ready || vm.guideLoading -> Text("Loading guide...", style = MaterialTheme.typography.bodyMedium)
            upcoming.isEmpty() ->
                Text(vm.guideError ?: "No guide data for this channel.", style = MaterialTheme.typography.bodyMedium)
            else -> {
                if (current != null) {
                    val left = ((current.endMs - now) + 59_999L) / 60_000L
                    Text("ON NOW", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA78BFA))
                    Text(
                        current.title.ifBlank { "No title" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${timeFmt.format(Date(current.startMs))} - ${timeFmt.format(Date(current.endMs))}  •  $left min left",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = {
                            ((now - current.startMs).toFloat() / (current.endMs - current.startMs).toFloat())
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (current.description.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            current.description,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (later.isNotEmpty()) {
                    Text("COMING UP", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA78BFA))
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items(later) { p ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Text(
                                    timeFmt.format(Date(p.startMs)),
                                    modifier = Modifier.width(80.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFA9B8D0)
                                )
                                Text(
                                    p.title.ifBlank { "No title" },
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- "Resume or start over?" for movies and episodes you were partway through ----------
@Composable
fun ResumeDialog(vm: AppViewModel, ask: AppViewModel.ResumeAsk) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = { vm.resumeAsk = null }) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(ask.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("You stopped at ${fmt(ask.posMs)}.", style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = { vm.answerResume(true) },
                    modifier = Modifier.focusRequester(first).focusBorder()
                ) { Text("Resume from ${fmt(ask.posMs)}") }
                Button(
                    onClick = { vm.answerResume(false) },
                    modifier = Modifier.focusBorder()
                ) { Text("Start over") }
                OutlinedButton(
                    onClick = { vm.resumeAsk = null },
                    modifier = Modifier.focusBorder()
                ) { Text("Cancel") }
            }
        }
    }
}
