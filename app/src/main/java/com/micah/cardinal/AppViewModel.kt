package com.micah.cardinal

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

enum class Screen { Login, Categories, Home, Settings }

const val FAVORITES = "__favorites__"
const val RECENT = "__recent__"

// A category counts as "US" when its name has US, USA, U.S. or United States as a separate word,
// for example "US | News", "|US| Sports", "USA - Movies" or "News (US)".
private val US_NAME = Regex(
    "(^|[^A-Za-z0-9])(US|USA|U\\.S\\.A?\\.?|UNITED STATES)([^A-Za-z0-9]|\$)",
    RegexOption.IGNORE_CASE
)

fun isUsCategory(name: String): Boolean = US_NAME.containsMatchIn(name)

// Everything remembered for one section (Live TV, Movies, or Series)
class SectionState {
    var categories by mutableStateOf<List<Category>>(emptyList())      // all categories (for the picker)
    var selected by mutableStateOf<Set<String>>(emptySet())            // categories being picked
    var homeCategories by mutableStateOf<List<Category>>(emptyList())  // your saved categories
    var items by mutableStateOf<List<Channel>>(emptyList())
    var activeCategory by mutableStateOf(FAVORITES)                    // Favorites, Recently watched, or a category id
    var favorites by mutableStateOf<List<String>>(emptyList())         // ordered favorite ids
    var recents by mutableStateOf<List<String>>(emptyList())           // recently watched ids, newest first
    var order by mutableStateOf<List<String>>(emptyList())             // your own category order (ids)
    var names by mutableStateOf<Map<String, String>>(emptyMap())       // your own category names (id -> name)
    var chNames by mutableStateOf<Map<String, String>>(emptyMap())     // your own channel names (id -> name)
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val appCtx = app
    private val prefs = Prefs(app)
    private val gson = Gson()
    private val states = Section.values().associateWith { SectionState() }
    private val inFlight = mutableSetOf<Section>()   // sections being downloaded right now

    // A section's list is re-downloaded automatically at most once a day
    private fun isStale(sec: Section): Boolean =
        System.currentTimeMillis() - prefs.lastRefresh(sec) > 24 * 60 * 60 * 1000L

    // Puts categories in your own order (anything new goes to the end)
    private fun ordered(sec: Section, list: List<Category>): List<Category> {
        val idx = states.getValue(sec).order.withIndex().associate { it.value to it.index }
        return list.sortedBy { idx[it.category_id] ?: Int.MAX_VALUE }
    }

    // Saved copy of the lists, kept separately for each login
    private fun cache(sec: Section, accId: String = prefs.active?.id ?: "none") =
        ChannelCache(appCtx, "${accId}_${sec.key}")

    var section by mutableStateOf(Section.Live)
    var sportsOpen by mutableStateOf(false)                 // Sports tab is showing
    var previewing by mutableStateOf(false)                 // muted Sports preview is using the player
    var previewName by mutableStateOf("")
    var sportsReturn by mutableStateOf(false)               // watching a game from Sports: Back goes back there
    val sports = SportsModel(app, viewModelScope)
    private val cur: SectionState get() = states.getValue(section)

    // Logins (the tabs across the top)
    var accounts by mutableStateOf(prefs.accounts)
    var activeId by mutableStateOf(prefs.active?.id ?: "")

    // Login / category picker state
    var screen by mutableStateOf(startScreen())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    // These always point at the section you are currently in
    val categories: List<Category> get() = cur.categories
    var selected: Set<String>
        get() = cur.selected
        set(v) { cur.selected = v }
    val homeCategories: List<Category> get() = cur.homeCategories
    val channels: List<Channel> get() = cur.items
    var activeCategory: String
        get() = cur.activeCategory
        set(v) { cur.activeCategory = v }

    // Browsing / playback state
    // Favorites of the section you are currently in
    val favoriteIds: List<String> get() = cur.favorites
    var query by mutableStateOf("")
    var nowPlaying by mutableStateOf<Channel?>(null)
    var playingKind by mutableStateOf(Section.Live)
    var fullscreen by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var playerError by mutableStateOf<String?>(null)
    var playerDetail by mutableStateOf<String?>(null)   // plain-English reason shown under the error
    var retryNote by mutableStateOf<String?>(null)      // "Reconnecting... (2 of 10)" while it tries again
    var menuChannel by mutableStateOf<Channel?>(null)
    var resumeAsk by mutableStateOf<ResumeAsk?>(null)   // "Resume or start over?" question
    var nextUp by mutableStateOf<Episode?>(null)         // episode that starts by itself when this one ends
    var nextUpSecs by mutableStateOf(0)                  // countdown shown on screen
    private var nextJob: kotlinx.coroutines.Job? = null
    var menuCategory by mutableStateOf<Category?>(null)
    var zapCount by mutableStateOf(0)       // goes up each time you change channel with Up/Down

    // Live channels you have hidden, and channels that keep failing to load
    var hidden by mutableStateOf(prefs.hiddenChannels())
    var failTick by mutableStateOf(0)       // goes up when a failure count changes, so lists redraw
    private val DEAD_AFTER = 3              // this many failed attempts in a row marks a channel as not working

    fun isDead(id: String): Boolean {
        failTick
        return id.isNotEmpty() && prefs.failCount(id) >= DEAD_AFTER
    }

    fun hideChannel(ch: Channel) {
        hidden = hidden + ch.id
        prefs.setHiddenChannels(hidden)
    }

    fun unhideChannel(ch: Channel) {
        hidden = hidden - ch.id
        prefs.setHiddenChannels(hidden)
        prefs.setFailCount(ch.id, 0)
        failTick++
    }
    var subtitlesOn by mutableStateOf(prefs.subtitlesOn)

    // Program guide for the channel that is playing
    var guide by mutableStateOf<List<Program>>(emptyList())
    var guideFor by mutableStateOf("")          // which channel the guide above belongs to
    var guideLoading by mutableStateOf(false)
    var guideError by mutableStateOf<String?>(null)
    private val guideCache = mutableMapOf<String, Pair<Long, List<Program>>>()

    // Series drill-down
    var openSeries by mutableStateOf<Channel?>(null)
    var episodes by mutableStateOf<List<Episode>>(emptyList())
    var episodesLoading by mutableStateOf(false)
    var episodesError by mutableStateOf<String?>(null)
    var selectedSeason by mutableStateOf<String?>(null)   // season shown in the episode list
    // Watched movies and episodes (a small blue check shows in the lists)
    var watchedSet by mutableStateOf(prefs.watched())
    fun isWatched(sec: Section, id: String?): Boolean = !id.isNullOrEmpty() && "${sec.key}:$id" in watchedSet
    private fun markWatched(sec: Section, id: String) {
        val k = "${sec.key}:$id"
        if (k in watchedSet) return
        watchedSet = watchedSet + k
        prefs.setWatched(watchedSet)
    }

    // Coming back from full screen (or from a series' episode list): return to the same spot in the list
    var restoreList = false
    var lastListId: String? = null
    var lastEpisodeId: String? = null
    var jumpEpisodeId by mutableStateOf<String?>(null)   // set when a series opens: the episode to land on

    // ---------- Description of the highlighted movie / series / episode ----------
    var detailItem by mutableStateOf<Channel?>(null)
    var detailSec by mutableStateOf(Section.Movies)
    var detailEpisode by mutableStateOf<Episode?>(null)
    val infoCache = mutableStateMapOf<String, ItemInfo>()
    private val infoLoading = mutableSetOf<String>()

    fun infoKey(sec: Section, id: String) = "${prefs.active?.id}:${sec.key}:$id"

    // Reads the plot, year, genre and cast once per title (a failed read is tried again next time)
    fun loadInfo(sec: Section, ch: Channel) {
        val acc = prefs.active ?: return
        val key = infoKey(sec, ch.id)
        val have = infoCache[key]
        if ((have != null && !have.failed) || !infoLoading.add(key)) return
        viewModelScope.launch {
            try {
                val api = XtreamClient.create(acc.server)
                val el = if (sec == Section.Movies)
                    api.vodInfo(acc.username, acc.password, "get_vod_info", ch.id)
                else
                    api.seriesInfoRaw(acc.username, acc.password, "get_series_info", ch.id)
                infoCache[key] = parseItemInfo(el)
            } catch (e: Exception) {
                infoCache[key] = ItemInfo(failed = true)
            } finally {
                infoLoading.remove(key)
            }
        }
    }

    // A slightly bigger buffer (60 s ahead, 30 s kept behind) so live TV can be paused and rewound a bit
    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 60_000, 1_000, 2_500)   // starts playing after 1 s of video instead of 2.5 s
                .setBackBuffer(30_000, true)
                .build()
        )
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
    private var triedTs = false

    // ---------- Retry settings ----------
    // If the picture does not move for FREEZE_MS, the stream is reloaded. After MAX_RESTARTS
    // reloads in a row (with no picture in between) it gives up and works out what went wrong.
    private val FREEZE_MS = 60_000L
    private val MAX_RESTARTS = 5
    private val RETRY_DELAY_MS = 3_000L
    private var lastCause = ""

    init {
        loadSaved()
        applySubtitles()
        sports.watchingIds = {
            val ids = HashSet<String>()
            if (nowPlaying != null && player.playWhenReady) ids.add(nowPlaying!!.id)
            if (multiOpen) for (c in multiChans) ids.add(c.id)
            ids
        }
        sports.startScoreWatch()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveProgress()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) startNextEpisodeCountdown()
                // A live channel that plays: remember which stream type worked, and clear its failure count
                if (state == Player.STATE_READY && playingKind == Section.Live) {
                    val c = nowPlaying
                    if (c != null && c.id.isNotEmpty()) {
                        prefs.setStreamExt(c.id, lastExt)
                        if (prefs.failCount(c.id) != 0) {
                            prefs.setFailCount(c.id, 0)
                            failTick++
                        }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val ch = nowPlaying ?: return
                // Paused so long that the stream moved on: jump back to the live edge
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                lastCause = describe(error)
                // Live channels: try the other stream type once before counting retries
                if (playingKind == Section.Live && !triedTs) {
                    triedTs = true
                    start(ch, Section.Live, if (lastExt == "ts") "m3u8" else "ts")   // swap to the other stream type
                    return
                }
                retryOrFail(ch, playingKind)
            }
        })

        when (screen) {
            Screen.Categories -> loadCategoriesOnly()
            Screen.Home -> enterSection(Section.Live)
            else -> {}
        }
        startWatchdog()
        startProgressSaver()
    }

    // ---------- Resume where you left off (movies and episodes) ----------
    private val MIN_RESUME_MS = 15_000L        // shorter than this is not worth asking about
    private val FINISHED_MARGIN_MS = 90_000L   // within the last 90 s counts as finished

    class ResumeAsk(val ch: Channel, val kind: Section, val posMs: Long, val title: String, val episode: Episode? = null)

    private fun startProgressSaver() {
        viewModelScope.launch {
            while (true) {
                delay(5000)
                saveProgress()
            }
        }
    }

    // Remembers how far you are in the movie / episode that is playing (forgets it once finished)
    fun saveProgress() {
        val ch = nowPlaying ?: return
        if (playingKind == Section.Live || playerError != null) return
        val dur = player.duration
        val pos = player.currentPosition
        if (dur <= 0L || player.playbackState == Player.STATE_IDLE) return
        // Watched = it finished, or you got into the end credits (roughly the last 10%, at most 8 minutes)
        val ended = player.playbackState == Player.STATE_ENDED
        val remaining = dur - pos
        val creditsLine = maxOf(FINISHED_MARGIN_MS, minOf(dur / 10, 480_000L))
        val inCredits = remaining <= creditsLine && pos >= dur / 2
        if (ended || inCredits) markWatched(playingKind, ch.id)
        if (ended || inCredits || pos >= dur - FINISHED_MARGIN_MS) {
            prefs.setResumePos(playingKind, ch.id, 0L)
        } else if (pos >= MIN_RESUME_MS) {
            prefs.setResumePos(playingKind, ch.id, pos)
        }
    }

    // ---------- Next episode autoplay ----------
    private val NEXT_COUNTDOWN_SECS = 10

    fun cancelNextUp() {
        nextJob?.cancel()
        nextJob = null
        nextUp = null
    }

    fun playNextNow() {
        val e = nextUp ?: return
        cancelNextUp()
        playEpisode(e)
    }

    // When an episode finishes, line up the next one (same season, then the next season)
    private fun startNextEpisodeCountdown() {
        if (playingKind != Section.Series || !fullscreen) return
        val curId = nowPlaying?.id ?: return
        val i = episodes.indexOfFirst { it.id == curId }
        val next = if (i >= 0) episodes.getOrNull(i + 1) else null
        if (next == null) return
        cancelNextUp()
        nextUp = next
        nextJob = viewModelScope.launch {
            for (s in NEXT_COUNTDOWN_SECS downTo 1) {
                nextUpSecs = s
                delay(1000)
            }
            val e = nextUp
            nextUp = null
            if (e != null) playEpisode(e)
        }
    }

    // Selecting a movie: ask first if you were partway through it
    fun openMovie(ch: Channel) {
        val pos = prefs.resumePos(Section.Movies, ch.id)
        if (pos >= MIN_RESUME_MS) resumeAsk = ResumeAsk(ch, Section.Movies, pos, chTitle(ch, Section.Movies))
        else playFullscreen(ch)
    }

    // Selecting an episode: ask first if you were partway through it
    fun openEpisode(ep: Episode) {
        val pos = prefs.resumePos(Section.Series, ep.id.orEmpty())
        if (pos >= MIN_RESUME_MS) {
            val ch = Channel(stream_id = ep.id, name = ep.label, container_extension = ep.container_extension)
            resumeAsk = ResumeAsk(ch, Section.Series, pos, ep.label, ep)
        } else {
            playEpisode(ep)
        }
    }

    fun answerResume(resume: Boolean) {
        val a = resumeAsk ?: return
        resumeAsk = null
        val startAt = if (resume) (a.posMs - 5_000L).coerceAtLeast(0L) else 0L
        if (!resume) prefs.setResumePos(a.kind, a.ch.id, 0L)
        if (a.episode != null) playEpisode(a.episode, startAt) else playFullscreen(a.ch, startAt)
    }

    // Loads each section's saved categories, favorites and recently watched for the current login
    private fun loadSaved() {
        Section.values().forEach {
            val st = states.getValue(it)
            st.selected = prefs.selected(it)
            st.favorites = prefs.favorites(it)
            st.recents = prefs.recents(it)
            st.order = prefs.catOrder(it)
            st.names = prefs.catNames(it)
            st.chNames = prefs.chNames(it)
            st.activeCategory = FAVORITES
        }
    }

    private fun startScreen() = when {
        !prefs.isLoggedIn -> Screen.Login
        prefs.selected(Section.Live).isEmpty() -> Screen.Categories
        else -> Screen.Home
    }

    // ---------- Logins (tabs) ----------
    // Wipes everything on screen so a different login starts clean
    private fun resetForAccount() {
        saveProgress()
        watchedSet = prefs.watched()
        hidden = prefs.hiddenChannels()
        kidsAdded = prefs.kidsAdded()
        kidsRemoved = prefs.kidsRemoved()
        localOpen = false
        localReturn = false
        localCities = emptyList()
        kidsOpen = false
        kidsReturn = false
        kidsSeriesReturn = false
        kidsLib.clear(); kidsAll.clear(); kidsCatMap.clear(); kidsSynced = false
        favAsk = null
        resumeAsk = null
        player.stop()
        player.clearMediaItems()
        nowPlaying = null
        fullscreen = false
        playerError = null
        playerDetail = null
        retryNote = null
        menuChannel = null
        menuCategory = null
        movingId = null
        query = ""
        states.values.forEach {
            it.categories = emptyList()
            it.homeCategories = emptyList()
            it.items = emptyList()
        }
        loadSaved()
        inFlight.clear()
        guideCache.clear()
        guide = emptyList()
        guideFor = ""
        guideError = null
        guideLoading = false
        closeSeries()
        section = Section.Live
        accounts = prefs.accounts
        activeId = prefs.active?.id ?: ""
        refreshing = false
        error = null
    }

    private fun enterAccount() {
        if (prefs.selected(Section.Live).isEmpty()) {
            screen = Screen.Categories
            loadCategoriesOnly()
        } else {
            screen = Screen.Home
            enterSection(Section.Live)
        }
    }

    fun switchAccount(id: String) {
        if (id == activeId) return
        prefs.setActive(id)
        resetForAccount()
        enterAccount()
    }

    // The "+" tab: opens the sign-in screen to add another login
    fun startAddAccount() {
        player.pause()
        error = null
        screen = Screen.Login
    }

    fun canCancelLogin(): Boolean = accounts.isNotEmpty()

    fun cancelAdd() {
        error = null
        screen = Screen.Home
        if (nowPlaying != null) player.play()
    }

    fun login(name: String, server: String, user: String, pass: String) {
        if (server.isBlank() || user.isBlank() || pass.isBlank()) {
            error = "Fill in username, password and server."
            return
        }
        viewModelScope.launch {
            loading = true
            error = null
            try {
                val r = XtreamClient.create(server).login(user.trim(), pass.trim())
                if (r.user_info?.auth != "1") {
                    error = "Login failed. Check your details."
                } else {
                    prefs.addAccount(name.trim(), server.trim(), user.trim(), pass.trim())
                    resetForAccount()
                    if (prefs.selected(Section.Live).isEmpty()) {
                        screen = Screen.Categories
                        fetchCategories(Section.Live)
                        autoSelectUs(Section.Live)
                    } else {
                        screen = Screen.Home
                        enterSection(Section.Live)
                    }
                }
            } catch (e: Exception) {
                error = "Could not connect: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    // ---------- Category picker ----------
    private suspend fun fetchCategories(sec: Section) {
        val acc = prefs.active ?: return
        try {
            val list = XtreamClient.create(acc.server)
                .categories(acc.username, acc.password, sec.catsAction)
                .sortedBy { it.category_name }
            if (prefs.active?.id != acc.id) return
            states.getValue(sec).categories = list
            error = null
        } catch (e: Exception) {
            if (prefs.active?.id == acc.id) error = "Could not load categories: ${e.message}"
        }
    }

    private fun loadCategoriesOnly() {
        val sec = section
        viewModelScope.launch {
            loading = true
            fetchCategories(sec)
            autoSelectUs(sec)
            loading = false
        }
    }

    fun toggle(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun clearAll() {
        selected = emptySet()
    }

    fun selectAll() {
        selected = categories.map { it.category_id }.toSet()
    }

    // Ids of the categories in a section whose names look like US categories
    private fun usCategoryIds(sec: Section): Set<String> =
        states.getValue(sec).categories
            .filter { isUsCategory(it.category_name) }
            .map { it.category_id }
            .toSet()

    // "Select US" button: adds every US category to your selection. Returns how many it found.
    fun selectUs(): Int {
        val ids = usCategoryIds(section)
        if (ids.isNotEmpty()) selected = selected + ids
        return ids.size
    }

    // First time through the Live TV picker (nothing saved yet): start with the US categories ticked
    private fun autoSelectUs(sec: Section) {
        if (sec != Section.Live) return
        val st = states.getValue(sec)
        if (st.selected.isNotEmpty() || prefs.selected(sec).isNotEmpty()) return
        val ids = usCategoryIds(sec)
        if (ids.isNotEmpty()) st.selected = ids
    }

    fun save() {
        val sec = section
        val st = cur
        prefs.setSelected(sec, st.selected)
        st.homeCategories = ordered(sec, st.categories.filter { it.category_id in st.selected })
        st.items = st.items.filter { it.category_id in st.selected }
        fixActive(sec)
        screen = Screen.Home
        refresh(sec)
    }

    fun editCategories(sec: Section = section) {
        if (sec != section) {
            closeSeries()
            query = ""
            section = sec
        }
        selected = prefs.selected(sec)
        error = null
        screen = Screen.Categories
        if (categories.isEmpty()) loadCategoriesOnly()
    }

    // ---------- Settings ----------
    fun openSettings() {
        player.pause()
        screen = Screen.Settings
    }

    fun closeSettings() {
        screen = Screen.Home
        if (nowPlaying != null) player.play()
    }

    private fun applySubtitles() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesOn)
            .setPreferredTextLanguage("en")
            .build()
    }

    fun toggleSubtitles() {
        subtitlesOn = !subtitlesOn
        prefs.subtitlesOn = subtitlesOn
        applySubtitles()
    }

    // Back button in the picker: only allowed once there is somewhere to go back to
    fun canCancelPicker(): Boolean = prefs.selected(section).isNotEmpty() || section != Section.Live

    fun cancelPicker() {
        if (prefs.selected(section).isEmpty()) section = Section.Live
        selected = prefs.selected(section)
        error = null
        screen = Screen.Home
    }

    // ---------- Switching between Live TV / Movies / Series ----------
    // Sports mode: all loaded live channels, and open one fullscreen
    // Category names for live channels (used to match a network such as FOX to a category called "USA local-fox")
    fun liveCategoryNames(): Map<String, String> {
        val st = states.getValue(Section.Live)
        val m = HashMap<String, String>()
        for (c in st.categories) m[c.category_id] = c.category_name
        for (c in st.homeCategories) m[c.category_id] = c.category_name
        return m
    }

    fun liveFavoriteIds(): List<String> = states.getValue(Section.Live).favorites

    fun liveRecentIds(): List<String> = states.getValue(Section.Live).recents

    fun liveChannelsAll(): List<Channel> = states.getValue(Section.Live).items.filter { it.id !in hidden }

    fun openHomeTab() {
        localOpen = false
        localReturn = false
        sportsOpen = false
        sportsReturn = false
        kidsOpen = false
        kidsReturn = false
    }

    // Back out of fullscreen. If the game was opened from the Sports tab, return there and stop the stream.
    fun exitFullscreen() {
        saveProgress()   // backing out in the end credits still counts as watched
        fullscreen = false
        restoreList = true
        if (sportsReturn) {
            sportsReturn = false
            // Show the Sports screen first; shut the stream down a moment later so Back feels instant
            sportsOpen = true
            playerError = null
            playerDetail = null
            retryNote = null
            viewModelScope.launch {
                delay(120)
                if (!fullscreen && !previewing) {
                    saveProgress()
                    player.stop()
                    player.clearMediaItems()
                    nowPlaying = null
                }
            }
        } else if (localReturn) {
            localReturn = false
            localOpen = true
            playerError = null
            playerDetail = null
            retryNote = null
            viewModelScope.launch {
                delay(120)
                if (!fullscreen) {
                    saveProgress()
                    player.stop()
                    player.clearMediaItems()
                    nowPlaying = null
                }
            }
        } else if (kidsReturn) {
            kidsReturn = false
            kidsOpen = true
            playerError = null
            playerDetail = null
            retryNote = null
            viewModelScope.launch {
                delay(120)
                if (!fullscreen) {
                    saveProgress()
                    player.stop()
                    player.clearMediaItems()
                    nowPlaying = null
                }
            }
        }
    }

    // Muted preview in the Sports tab: plays through the same player, no history, no sound
    fun startPreview(ch: Channel) {
        if (fullscreen || multiOpen) return
        previewing = true
        previewName = ch.name ?: ""
        player.volume = 0f
        play(ch, Section.Live, 0L, "ts")   // direct stream starts much faster than the playlist (m3u8) route
    }

    fun stopPreview() {
        if (!previewing) return
        previewing = false
        previewName = ""
        player.stop()
        player.clearMediaItems()
        player.volume = 1f
        nowPlaying = null
        playerError = null
        playerDetail = null
        retryNote = null
    }

    // ---------- Ask about Favorites when a channel keeps getting watched ----------
    var favAsk by mutableStateOf<Channel?>(null)
    private val FAV_ASK_AFTER = 3
    private val lastWatchAt = HashMap<String, Long>()

    private fun noteWatch(ch: Channel) {
        val id = ch.id
        if (id.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - (lastWatchAt[id] ?: 0L) < 120_000L) return   // channel surfing past it does not count
        lastWatchAt[id] = now
        val n = prefs.watchCount(id) + 1
        prefs.setWatchCount(id, n)
        if (n >= FAV_ASK_AFTER && favAsk == null && id !in hidden &&
            id !in states.getValue(Section.Live).favorites && id !in prefs.favDeclined()) {
            favAsk = ch
        }
    }

    fun answerFavAsk(yes: Boolean) {
        val ch = favAsk ?: return
        favAsk = null
        if (yes) {
            val st = states.getValue(Section.Live)
            val list = st.favorites + ch.id
            st.favorites = list
            prefs.setFavorites(Section.Live, list)
        } else {
            prefs.setFavDeclined(prefs.favDeclined() + ch.id)   // never asked about this channel again
        }
    }

    // ---------- Kids tab ----------
    var kidsOpen by mutableStateOf(false)
    var kidsReturn = false             // watching a channel or movie from Kids: Back returns there
    var kidsSeriesReturn = false       // looking at a show's episodes from Kids: Back returns there
    var kidsAdded by mutableStateOf(prefs.kidsAdded())
    var kidsRemoved by mutableStateOf(prefs.kidsRemoved())
    var kidsTick by mutableStateOf(0)
    var kidsLists by mutableStateOf(Triple<List<Channel>, List<Channel>, List<Channel>>(emptyList(), emptyList(), emptyList()))

    private var kidsRefreshGen = 0
    fun refreshKids() {
        val gen = ++kidsRefreshGen
        viewModelScope.launch {
            val r = try {
                withContext(Dispatchers.Default) {
                    Triple(kidsItems(Section.Live), kidsItems(Section.Series), kidsItems(Section.Movies))
                }
            } catch (e: Exception) {
                null
            }
            if (r != null && gen == kidsRefreshGen) kidsLists = r   // an older, slower refresh never overwrites a newer one
        }
    }
    var kidsAddOpen by mutableStateOf(false)
    var kidsFavs by mutableStateOf(prefs.kidsFavs())
    fun kidsIsFav(sec: Section, ch: Channel): Boolean = kidsKey(sec, ch) in kidsFavs
    fun kidsToggleFav(sec: Section, ch: Channel) {
        val k = kidsKey(sec, ch)
        kidsFavs = if (k in kidsFavs) kidsFavs - k else kidsFavs + k
        prefs.setKidsFavs(kidsFavs)
    }
    var kidsMenu by mutableStateOf<Pair<Section, Channel>?>(null)

    private val KIDS_CAT = Regex("KIDS|KID'S|CHILD|CARTOON|ANIMAT|DISNEY|NICK|PBS|TODDLER|BABY|JUNIOR|TOON")
    private val KIDS_CH = Regex("(^|[^A-Z0-9])(NICK(ELODEON)?|NICKTOONS|NICK ?JR|DISNEY( JR| JUNIOR| CHANNEL| XD)?|DISNEYJR|CARTOON( NETWORK)?|CARTOONITO|BOOMERANG|PBS KIDS|BABY ?TV|UNIVERSAL KIDS|TOONS?|SPROUT|DUCK TV|KIDS?)([^A-Z0-9]|\$)")

    // ---- Built-in little-kid favorites (about age 5), found by name in whatever lists you have ----
    private fun kidsNorm(t: String): String =
        t.uppercase()
            .replace("’", "").replace("'", "")
            .replace("&", " AND ")
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("^[A-Z]{2,4}\\s*[-:|]\\s*"), "")
            .replace(Regex("\\b(HD|FHD|UHD|4K|SD)\\b"), " ")
            .replace(Regex("[^A-Z0-9 ]"), " ")
            .replace(Regex("\\s+(19|20)\\d\\d\$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    private val KIDS_NAMES: List<String> = listOf(
        // shows and channels
        "BLUEY", "BLIPPI", "MEEKAH", "MEEKA", "PAW PATROL",
        "SESAME STREET", "BUBBLE GUPPIES", "OCTONAUTS", "LITTLE BABY BUM", "SUPER SIMPLE",
        "PINKFONG", "BABY SHARK", "THOMAS AND FRIENDS", "THOMAS THE TANK", "GABBYS DOLLHOUSE", "DORA", "THE WIGGLES",
        "HEY DUGGEE", "NUMBERBLOCKS", "MICKEY MOUSE", "MICKEY AND FRIENDS", "DOC MCSTUFFINS", "SOFIA THE FIRST",
        "PJ MASKS", "CARE BEARS", "MY LITTLE PONY", "CURIOUS GEORGE", "WORD WORLD", "SUPER WHY", "WILD KRATTS",
        "CLIFFORD", "ELMO", "TEAM UMIZOOMI", "SHIMMER AND SHINE", "VAMPIRINA", "BLAZE AND THE MONSTER MACHINES",
        "FIREMAN SAM", "BOB THE BUILDER", "LITTLE EINSTEINS", "SPIDEY AND HIS AMAZING FRIENDS", "RYANS WORLD",
        "MICKEY MOUSE CLUBHOUSE", "PUPPY DOG PALS", "TOP WING", "ODD SQUAD", "PEG PLUS CAT", "NATURE CAT", "DINOSAUR TRAIN", "ELINOR WONDERS WHY", "MOLLY OF DENALI", "RUBBLE AND CREW", "TOT COP", "ARTHUR", "SID THE SCIENCE KID", "CHUCHU TV", "VLAD AND NIKI", "MORPHLE", "MASHA AND THE BEAR", "STRAWBERRY SHORTCAKE", "TROLLS",
        // movies
        "MOANA", "FROZEN", "ENCANTO", "TOY STORY", "FINDING NEMO", "FINDING DORY", "THE LION KING", "LILO AND STITCH",
        "WINNIE THE POOH", "PADDINGTON", "THE LITTLE MERMAID", "TANGLED", "BEAUTY AND THE BEAST", "ALADDIN",
        "CINDERELLA", "SLEEPING BEAUTY", "SNOW WHITE", "BAMBI", "DUMBO", "THE JUNGLE BOOK", "101 DALMATIANS",
        "KUNG FU PANDA", "MADAGASCAR", "ICE AGE", "HOW TO TRAIN YOUR DRAGON", "DESPICABLE ME", "MINIONS", "WALL E",
        "RATATOUILLE", "INSIDE OUT", "ZOOTOPIA", "THE GRUFFALO", "CLOUDY WITH A CHANCE OF MEATBALLS",
        "THE SECRET LIFE OF PETS", "CHARLOTTES WEB", "THE CAT IN THE HAT", "THE SMURFS", "ALVIN AND THE CHIPMUNKS",
        "BARBIE", "THE BAD GUYS", "MONSTERS INC", "A BUGS LIFE", "THE GOOD DINOSAUR", "THE LAND BEFORE TIME",
        "THE MUPPETS", "PINOCCHIO", "MULAN", "BIG HERO 6", "RAYA AND THE LAST DRAGON", "THE WILD ROBOT"
    ).map { kidsNorm(it) }
    private val KIDS_NAME_RX = Regex("(^| )(" + KIDS_NAMES.joinToString("|") { Regex.escape(it) } + ")( |\$)")
    // Short titles only count when they are the whole title (so "Up" does not match every "Up ...")
    private val KIDS_EXACT = setOf("UP", "COCO", "CARS", "CARS 2", "CARS 3", "LUCA", "BOLT", "RIO", "SING", "SING 2", "HOME", "BRAVE", "ONWARD", "HOP", "WISH", "ELEMENTAL", "TURBO", "SHREK")
    // Never added on their own (you can still add them by hand)
    private val KIDS_BLOCK_RX = Regex("COCOMELON|COCO MELON|MS RACHEL|MISS RACHEL|PEPPA|DANIEL TIGER")
    private val KIDS_FIRST_RX = Regex("(^| )(BLUEY|BLIPPI|MEEKAH|MEEKA)( |\$)")

    private fun kidsKey(sec: Section, ch: Channel) = "${sec.name.take(1)}:${ch.id}"

    private fun kidsCatNames(sec: Section): Map<String, String> {
        val st = states.getValue(sec)
        val m = HashMap<String, String>()
        for (c in st.categories) m[c.category_id] = c.category_name.uppercase()
        for (c in st.homeCategories) m[c.category_id] = c.category_name.uppercase()
        kidsCatMap[sec]?.let { m.putAll(it) }
        return m
    }

    // ---- The Kids tab looks through the provider's WHOLE Series and Movies lists, not just your picked categories ----
    var kidsLoading by mutableStateOf(false)
    private val kidsLib = HashMap<Section, List<Channel>>()       // kids picks found in the whole list (saved on disk)
    private val kidsAll = HashMap<Section, List<Channel>>()       // everything, kept only this session for the Add search
    private val kidsCatMap = HashMap<Section, Map<String, String>>()
    private var kidsSynced = false

    private fun kidsSource(sec: Section): List<Channel> =
        (kidsLib[sec].orEmpty() + states.getValue(sec).items).distinctBy { it.id }

    // The Kids tab only looks at lists already on this device (no whole-library scans), which keeps it stable
    fun loadKidsLibrary() { loadKidsData() }

    // ---- US only: leave out anything tagged for another country or language ----
    private val NON_US_CODES = "UK|GB|FR|DE|ES|IT|PT|BR|NL|TR|AR|IN|PL|RU|SE|NO|DK|FI|GR|IL|CA|AU|NZ|MX|LAT|LATAM|NORDIC|BE|CH|AT|IE|PK|IR|KR|JP|CN|ASIA|AFR|AL|RO|HU|CZ|BG|RS|HR|SK|UA|PH|VN|TH|ID|MY|SA|AE|EG|MA|DZ|TN"
    private val KIDS_NON_US_PREFIX_STRICT = Regex("^\\W*($NON_US_CODES)\\s*[-:|\\]\\)]")
    private val KIDS_NON_US_SUFFIX = Regex("[-:|]\\s*($NON_US_CODES)\\s*\$")
    private val KIDS_NON_US_BRACKET = Regex("[\\[(]\\s*($NON_US_CODES)\\s*[\\])]")
    private val KIDS_NON_US_WORDS = Regex("\\b(FRENCH|FRANCAIS|FRANCE|GERMAN|GERMANY|DEUTSCH|SPANISH|ESPANOL|LATINO|ITALIAN|ITALIANO|PORTUGUESE|BRAZIL\\w*|DUTCH|TURKISH|ARABIC|HINDI|TAMIL|TELUGU|URDU|PUNJABI|KOREAN|JAPANESE|CHINESE|RUSSIAN|POLISH|NORDIC|SWEDISH|NORWEGIAN|DANISH|FINNISH|GREEK|HEBREW|BRITISH|UK|ENGLAND|AUSTRALIA\\w*|CANADA|CANADIAN|IRISH|INDIA\\w*|ASIAN?|VOSTFR|MULTISUB)\\b")
    // No anime in the built-in list (you can still add any by hand)
    private val KIDS_ANIME_RX = Regex("\\b(ANIMES?|MANGA|CRUNCHYROLL|FUNIMATION|POKEMON|DIGIMON|YU ?GI ?OH|DRAGON ?BALL|NARUTO|ONE PIECE|SAILOR MOON|BEYBLADE|DORAEMON|SHIN ?CHAN|GHIBLI|TOTORO|PRECURE|BAKUGAN|GUNDAM|BLEACH|MY HERO ACADEMIA|DEMON SLAYER|ATTACK ON TITAN)\\b")
    private fun kidsNonUs(title: String, cat: String): Boolean {
        val t = title.uppercase()
        val c = cat.uppercase()
        // an explicit US tag wins
        if (Regex("^\\W*(US|USA)\\s*[-:|\\]\\)]").containsMatchIn(t) || Regex("^\\W*(US|USA)\\s*[-:|\\]\\)]").containsMatchIn(c)) return false
        return KIDS_NON_US_PREFIX_STRICT.containsMatchIn(t) || KIDS_NON_US_PREFIX_STRICT.containsMatchIn(c) ||
            KIDS_NON_US_SUFFIX.containsMatchIn(t) || KIDS_NON_US_SUFFIX.containsMatchIn(c) ||
            KIDS_NON_US_BRACKET.containsMatchIn(t) || KIDS_NON_US_BRACKET.containsMatchIn(c) ||
            KIDS_NON_US_WORDS.containsMatchIn(t) || KIDS_NON_US_WORDS.containsMatchIn(c)
    }

    // Kids things are found by their category or channel name; you can add or remove any by hand
    private fun kidsAuto(sec: Section, ch: Channel, names: Map<String, String>): Boolean {
        if (KIDS_BLOCK_RX.containsMatchIn(kidsNorm(ch.title))) return false
        if (kidsNonUs(ch.title, names[ch.category_id].orEmpty())) return false
        if (KIDS_ANIME_RX.containsMatchIn(ch.title.uppercase()) || KIDS_ANIME_RX.containsMatchIn(names[ch.category_id].orEmpty().uppercase())) return false
        if (KIDS_CAT.containsMatchIn(names[ch.category_id].orEmpty())) return true
        if (sec == Section.Live && KIDS_CH.containsMatchIn(ch.title.uppercase())) return true
        val n = kidsNorm(ch.title)
        return n in KIDS_EXACT || KIDS_NAME_RX.containsMatchIn(n)
    }

    fun kidsIn(sec: Section, ch: Channel): Boolean {
        val k = kidsKey(sec, ch)
        if (k in kidsAdded) return true
        if (k in kidsRemoved) return false
        return kidsAuto(sec, ch, kidsCatNames(sec))
    }

    fun kidsItems(sec: Section): List<Channel> {
        val names = kidsCatNames(sec)
        val hit = ArrayList<Channel>()
        val first = ArrayList<Channel>()
        val seen = HashSet<String>()
        for (ch in kidsSource(sec)) {
            if (sec == Section.Live && ch.id in hidden) continue
            val k = kidsKey(sec, ch)
            if (k in kidsAdded || (k !in kidsRemoved && kidsAuto(sec, ch, names))) {
                val n = kidsNorm(ch.title)
                if (n.isNotEmpty() && !seen.add(n)) continue   // the same show listed in several categories shows once
                if (KIDS_FIRST_RX.containsMatchIn(n)) first.add(ch) else hit.add(ch)
            }
        }
        return (first + hit).take(150)   // Bluey, Blippi and Meekah come first
    }

    fun kidsSearch(sec: Section, q: String): List<Channel> {
        val names = kidsCatNames(sec)
        val t = q.trim()
        val out = ArrayList<Channel>()
        for (ch in (kidsAll[sec]?.takeIf { it.isNotEmpty() } ?: kidsSource(sec))) {
            if (sec == Section.Live && ch.id in hidden) continue
            if (t.isNotEmpty() && !ch.title.contains(t, ignoreCase = true)) continue
            val k = kidsKey(sec, ch)
            if (k in kidsAdded || (k !in kidsRemoved && kidsAuto(sec, ch, names))) continue
            out.add(ch)
            if (out.size >= 40) break
        }
        return out
    }

    fun kidsAdd(sec: Section, ch: Channel) {
        val k = kidsKey(sec, ch)
        kidsRemoved = kidsRemoved - k
        kidsAdded = kidsAdded + k
        prefs.setKidsRemoved(kidsRemoved)
        prefs.setKidsAdded(kidsAdded)
        kidsTick++
        refreshKids()
    }

    // Removes the show everywhere it is listed (the same title often exists under several ids / categories)
    fun kidsRemove(sec: Section, ch: Channel) {
        val n = kidsNorm(ch.title)
        // Disappears from the screen at once
        val cur = kidsLists
        kidsLists = Triple(
            if (sec == Section.Live) cur.first.filter { kidsNorm(it.title) != n } else cur.first,
            if (sec == Section.Series) cur.second.filter { kidsNorm(it.title) != n } else cur.second,
            if (sec == Section.Movies) cur.third.filter { kidsNorm(it.title) != n } else cur.third
        )
        val k0 = kidsKey(sec, ch)
        kidsAdded = kidsAdded - k0
        kidsRemoved = kidsRemoved + k0
        prefs.setKidsAdded(kidsAdded)
        prefs.setKidsRemoved(kidsRemoved)
        viewModelScope.launch {
            val names = kidsCatNames(sec)
            val same = withContext(Dispatchers.Default) { kidsSource(sec).filter { kidsNorm(it.title) == n } }
            var added = kidsAdded
            var removed = kidsRemoved
            for (c in same) {
                val kk = kidsKey(sec, c)
                added = added - kk
                removed = removed + kk
            }
            kidsAdded = added
            kidsRemoved = removed
            prefs.setKidsAdded(added)
            prefs.setKidsRemoved(removed)
            kidsTick++
            refreshKids()
        }
    }

    // Reads the saved lists from disk if they have not been opened yet (Movies and Series load when you first visit them)
    fun loadKidsData() {
        viewModelScope.launch {
            for (sec in listOf(Section.Live, Section.Movies, Section.Series)) {
                val st = states.getValue(sec)
                if (st.items.isEmpty()) {
                    val c = withContext(Dispatchers.IO) { cache(sec).load() }
                    if (c != null && st.items.isEmpty()) {
                        st.items = c.channels
                        st.homeCategories = ordered(sec, c.categories)
                    }
                }
            }
            kidsTick++
            refreshKids()
        }
    }

    // ---------- Local channels tab ----------
    var localOpen by mutableStateOf(false)
    var localReturn = false            // watching a local channel: Back returns to the Local tab
    var localCities by mutableStateOf<List<LocalCity>>(emptyList())
    var localLoading by mutableStateOf(false)

    fun loadLocal() {
        localLoading = true
        viewModelScope.launch {
            try {
                val st = states.getValue(Section.Live)
                if (st.items.isEmpty()) {
                    val c = withContext(Dispatchers.IO) { cache(Section.Live).load() }
                    if (c != null && st.items.isEmpty()) {
                        st.items = c.channels
                        st.homeCategories = ordered(Section.Live, c.categories)
                    }
                }
                val chans = kidsSource(Section.Live).filter { it.id !in hidden }
                val cats = kidsCatNames(Section.Live)
                localCities = withContext(Dispatchers.Default) { LocalParse.build(chans, cats) { chTitle(it, Section.Live) } }
            } catch (e: Exception) {
            } finally {
                localLoading = false
            }
        }
    }

    fun openLocalChannel(ch: Channel) {
        localOpen = false
        if (section != Section.Live) switchSection(Section.Live)
        localReturn = true
        fullscreen = true   // let the player screen appear first so the video has a surface to draw on
        viewModelScope.launch {
            delay(500)
            if (!fullscreen) return@launch
            playFullscreen(ch, 0L, "ts")
        }
    }

    fun openKidsItem(sec: Section, ch: Channel) {
        kidsOpen = false
        when (sec) {
            Section.Live -> {
                if (section != Section.Live) switchSection(Section.Live)
                kidsReturn = true
                fullscreen = true   // let the player screen appear first so the video has a surface to draw on
                viewModelScope.launch {
                    delay(500)
                    if (!fullscreen) return@launch
                    playFullscreen(ch, 0L, "ts")
                }
            }
            Section.Movies -> {
                switchSection(Section.Movies)
                kidsReturn = true
                viewModelScope.launch {
                    delay(300)
                    openMovie(ch)
                }
            }
            Section.Series -> {
                switchSection(Section.Series)
                kidsSeriesReturn = true
                showSeries(ch)
            }
        }
    }

    // ---------- Several games at once (2 to 4) ----------
    val multiChans = mutableStateListOf<Channel>()
    val multiNames = mutableStateListOf<String>()
    var multiTarget by mutableStateOf(2)              // how many games this split screen will hold
    var multiOpen by mutableStateOf(false)
    var multiFull by mutableStateOf<Int?>(null)       // a game opened full screen from the split screen
    var multiAudio by mutableStateOf(0)               // which game has the sound
    private val extraPlayers = arrayOfNulls<ExoPlayer>(4)   // slot 0 is the main player, slots 1-3 are created when needed
    private val extraExt = Array(4) { "ts" }
    private val extraTried = BooleanArray(4)

    fun multiPlayer(i: Int): ExoPlayer {
        if (i == 0) return player
        extraPlayers[i]?.let { return it }
        val p = ExoPlayer.Builder(appCtx).setWakeMode(C.WAKE_MODE_NETWORK).build()
        extraPlayers[i] = p
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val c = multiChans.getOrNull(i) ?: return
                if (!extraTried[i]) {
                    extraTried[i] = true
                    startSlot(i, c, if (extraExt[i] == "ts") "m3u8" else "ts")
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                val c = multiChans.getOrNull(i) ?: return
                if (state == Player.STATE_READY) prefs.setStreamExt(c.id, extraExt[i])
            }
        })
        return p
    }

    // Each call adds one game; when the chosen number of games is reached the split screen opens
    fun addToMulti(ch: Channel, name: String) {
        multiChans.add(ch)
        multiNames.add(name)
        if (multiChans.size >= multiTarget) openMulti()
    }

    fun cancelMultiPick() {
        multiChans.clear()
        multiNames.clear()
    }

    private fun startSlot(i: Int, ch: Channel, ext: String) {
        extraExt[i] = ext
        val p = multiPlayer(i)
        p.setMediaItem(MediaItem.fromUri(streamUrl(ch, Section.Live, ext)))
        p.prepare()
        p.volume = if (multiAudio == i) 1f else 0f
        p.playWhenReady = true
    }

    private fun openMulti() {
        if (multiChans.isEmpty()) return
        stopPreview()
        multiAudio = 0
        multiFull = null
        multiOpen = true
        play(multiChans[0], Section.Live)
        player.volume = 1f
        for (i in 1 until multiChans.size) {
            extraTried[i] = false
            startSlot(i, multiChans[i], prefs.streamExt(multiChans[i].id) ?: "ts")
        }
    }

    fun switchMultiAudio(i: Int) {
        if (i < 0 || i >= multiChans.size) return
        multiAudio = i
        player.volume = if (i == 0) 1f else 0f
        for (k in 1 until multiChans.size) multiPlayer(k).volume = if (k == i) 1f else 0f
    }

    fun closeMulti() {
        multiOpen = false
        multiFull = null
        startJob?.cancel()
        for (k in 1..3) extraPlayers[k]?.let { it.stop(); it.clearMediaItems() }
        cancelMultiPick()
        player.stop()
        player.clearMediaItems()
        player.volume = 1f
        nowPlaying = null
        playerError = null
        playerDetail = null
        retryNote = null
    }

    fun watchLiveChannel(ch: Channel) {
        // Already previewing this channel: just go fullscreen with sound, no re-buffering
        if (previewing && nowPlaying?.id == ch.id && player.playbackState == Player.STATE_READY) {
            previewing = false
            previewName = ""
            player.volume = 1f
            sportsOpen = false
            sportsReturn = true
            if (section != Section.Live) switchSection(Section.Live)
            addRecent(Section.Live, ch.id)
            fullscreen = true
            return
        }
        previewing = false
        previewName = ""
        sportsOpen = false
        sportsReturn = true
        if (section != Section.Live) switchSection(Section.Live)
        fullscreen = true   // let the player screen appear first so the video has a surface to draw on
        viewModelScope.launch {
            delay(500)
            if (!fullscreen) return@launch      // backed out already
            playFullscreen(ch, 0L, "ts")   // direct stream starts much faster than the playlist route
            // Safety net: sound but no picture after 3 s -> pause and play again
            delay(3000)
            if (nowPlaying?.id == ch.id && player.playbackState == Player.STATE_READY && player.videoSize.width == 0) {
                player.pause()
                delay(200)
                player.play()
            }
        }
    }

    fun switchSection(s: Section) {
        kidsReturn = false
        localReturn = false
        kidsSeriesReturn = false
        if (s == section) return
        placeMove()
        closeSeries()
        query = ""
        section = s
        if (prefs.selected(s).isEmpty()) editCategories() else enterSection(s)
    }

    fun selectCategory(id: String) {
        closeSeries()
        activeCategory = id
        query = ""
    }

    private fun enterSection(sec: Section) {
        val st = states.getValue(sec)
        if (st.items.isEmpty()) {
            cache(sec).load()?.let {
                st.items = it.channels
                st.homeCategories = ordered(sec, it.categories)
            }
        }
        fixActive(sec)
        // Switching tabs does NOT re-download; the list is refreshed at most once a day
        if (st.items.isEmpty() || isStale(sec)) refresh(sec)
    }

    private fun fixActive(sec: Section) {
        val st = states.getValue(sec)
        val valid = st.activeCategory == FAVORITES ||
                (sec.hasRecent && st.activeCategory == RECENT) ||
                st.homeCategories.any { it.category_id == st.activeCategory }
        if (!valid) st.activeCategory = FAVORITES
    }

    // Downloads ONLY the categories you picked, then saves them for instant startup next time
    private fun refresh(sec: Section) {
        val acc = prefs.active ?: return
        if (!inFlight.add(sec)) return
        viewModelScope.launch {
            val st = states.getValue(sec)
            refreshing = true
            fetchCategories(sec)
            if (prefs.active?.id != acc.id) return@launch
            val sel = prefs.selected(sec)
            val home = st.categories.filter { it.category_id in sel }
            if (home.isNotEmpty()) {
                val api = XtreamClient.create(acc.server)
                val results = coroutineScope {
                    home.map { cat ->
                        async {
                            try {
                                api.items(acc.username, acc.password, sec.itemsAction, cat.category_id)
                                    .filter { it.id.isNotBlank() }
                                    .map { if (it.category_id.isNullOrBlank()) it.copy(category_id = cat.category_id) else it }
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }.awaitAll()
                }
                if (prefs.active?.id != acc.id) return@launch
                val merged = home.mapIndexed { i, cat ->
                    results[i] ?: st.items.filter { it.category_id == cat.category_id }
                }.flatten()
                st.items = merged
                st.homeCategories = ordered(sec, home)
                cache(sec, acc.id).save(LiveCache(home, merged))
                if (results.any { it != null }) prefs.setLastRefresh(sec, System.currentTimeMillis())
                fixActive(sec)
            }
            refreshing = false
        }.invokeOnCompletion { inFlight.remove(sec) }
    }

    // ---------- Category order and names (Menu button on a category) ----------
    fun catName(c: Category): String = cur.names[c.category_id]?.takeIf { it.isNotBlank() } ?: c.category_name

    fun hasCustomName(c: Category): Boolean = !cur.names[c.category_id].isNullOrBlank()

    // ---------- Your own names for individual channels, movies and series ----------
    fun chTitle(ch: Channel, sec: Section = section): String =
        states.getValue(sec).chNames[ch.id]?.takeIf { it.isNotBlank() } ?: ch.title

    fun hasCustomChannelName(ch: Channel, sec: Section = section): Boolean =
        !states.getValue(sec).chNames[ch.id].isNullOrBlank()

    // Blank name = back to the original name
    fun renameChannel(ch: Channel, name: String) {
        val st = states.getValue(section)
        val m = st.chNames.toMutableMap()
        if (name.isBlank()) m.remove(ch.id) else m[ch.id] = name.trim()
        st.chNames = m
        prefs.setChNames(section, m)
    }

    // Blank name = back to the original name
    fun renameCategory(c: Category, name: String) {
        val m = cur.names.toMutableMap()
        if (name.isBlank()) m.remove(c.category_id) else m[c.category_id] = name.trim()
        cur.names = m
        prefs.setCatNames(section, m)
    }

    // Move mode: pick a category up with Menu > Move, slide it with Up/Down, press Select to drop it
    var movingId by mutableStateOf<String?>(null)
    private var moveBackup: List<Category> = emptyList()

    fun startMove(c: Category) {
        moveBackup = cur.homeCategories
        movingId = c.category_id
        menuCategory = null
    }

    fun moveHeld(delta: Int) {
        val id = movingId ?: return
        val list = cur.homeCategories.toMutableList()
        val i = list.indexOfFirst { it.category_id == id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        val t = list[i]
        list[i] = list[j]
        list[j] = t
        cur.homeCategories = list
    }

    // Select: keep the new spot and remember it
    fun placeMove() {
        if (movingId == null) return
        cur.order = cur.homeCategories.map { it.category_id }
        prefs.setCatOrder(section, cur.order)
        movingId = null
    }

    // Back: put everything back where it was
    fun cancelMove() {
        if (movingId == null) return
        cur.homeCategories = moveBackup
        movingId = null
    }

    // Top-bar button: re-download the list for the section you are in (your picked categories only)
    fun updateList() {
        if (refreshing) return
        refresh(section)
    }

    fun visibleChannels(): List<Channel> {
        val q = query.trim()
        if (q.isNotEmpty()) return channels.filter {
            it.title.contains(q, ignoreCase = true) || chTitle(it).contains(q, ignoreCase = true)
        }
        val byId = channels.associateBy { it.id }
        val base = when (activeCategory) {
            FAVORITES -> cur.favorites.mapNotNull { byId[it] }
            RECENT -> cur.recents.mapNotNull { byId[it] }
            else -> channels.filter { it.category_id == activeCategory }
        }
        return if (section == Section.Live) base.filter { it.id !in hidden } else base
    }

    // ---------- Favorites (each section keeps its own) ----------
    private fun setFavorites(list: List<String>) {
        cur.favorites = list
        prefs.setFavorites(section, list)
    }

    fun toggleFavorite(id: String) {
        setFavorites(if (id in favoriteIds) favoriteIds - id else favoriteIds + id)
    }

    fun moveFavorite(id: String, delta: Int) {
        val visible = favoriteIds.filter { fid -> channels.any { it.id == fid } }
        val i = visible.indexOf(id)
        val j = i + delta
        if (i < 0 || j !in visible.indices) return
        val list = favoriteIds.toMutableList()
        val a = list.indexOf(visible[i])
        val b = list.indexOf(visible[j])
        list[a] = visible[j]
        list[b] = visible[i]
        setFavorites(list)
    }

    // ---------- Recently watched (Movies and Series) ----------
    // Newest first, no repeats, keeps the last 30
    private fun addRecent(sec: Section, id: String) {
        if (!sec.hasRecent || id.isBlank()) return
        val st = states.getValue(sec)
        val list = (listOf(id) + st.recents.filter { it != id }).take(30)
        st.recents = list
        prefs.setRecents(sec, list)
    }

    fun removeRecent(id: String) {
        val list = cur.recents.filter { it != id }
        cur.recents = list
        prefs.setRecents(section, list)
    }

    // ---------- Series ----------
    fun showSeries(s: Channel) {
        val acc = prefs.active ?: return
        openSeries = s
        detailEpisode = null
        jumpEpisodeId = null
        episodes = emptyList()
        episodesLoading = true
        episodesError = null
        selectedSeason = null
        viewModelScope.launch {
            try {
                val resp = XtreamClient.create(acc.server)
                    .seriesInfo(acc.username, acc.password, "get_series_info", s.id)
                val out = mutableListOf<Episode>()
                val el = resp.episodes
                if (el != null && el.isJsonObject) {
                    for ((seasonKey, arr) in el.asJsonObject.entrySet()) {
                        if (arr.isJsonArray) {
                            arr.asJsonArray.forEach { e ->
                                val ep = gson.fromJson(e, Episode::class.java)
                                if (ep != null && !ep.id.isNullOrBlank()) {
                                    out.add(if (ep.season.isNullOrBlank()) ep.copy(season = seasonKey) else ep)
                                }
                            }
                        }
                    }
                }
                val sorted = out.sortedWith(
                    compareBy<Episode>({ it.season?.trim()?.toIntOrNull() ?: 0 }, { it.episode_num?.toIntOrNull() ?: 0 })
                )
                if (openSeries?.id == s.id) {
                    episodes = sorted
                    selectedSeason = (sorted.firstOrNull { (it.season?.trim()?.toIntOrNull() ?: 0) >= 1 } ?: sorted.firstOrNull())?.season?.trim()   // Season 1 first, not "specials"
                    if (sorted.isEmpty()) episodesError = "No episodes found."
                    // Land on the episode you watched last in this series
                    val savedId = prefs.lastEpisode(s.id)
                    val savedEp = if (savedId != null) sorted.firstOrNull { it.id == savedId } else null
                    if (savedEp != null) {
                        savedEp.season?.trim()?.takeIf { it.isNotEmpty() }?.let { selectedSeason = it }
                        jumpEpisodeId = savedEp.id
                    }
                }
            } catch (e: Exception) {
                if (openSeries?.id == s.id) episodesError = "Could not load episodes: ${e.message}"
            } finally {
                if (openSeries?.id == s.id) episodesLoading = false
            }
        }
    }

    fun closeSeries() {
        val backToKids = kidsSeriesReturn
        kidsSeriesReturn = false
        if (backToKids) kidsOpen = true
        openSeries = null
        detailEpisode = null
        episodes = emptyList()
        episodesError = null
        episodesLoading = false
        selectedSeason = null
    }

    // A channel's current guide without touching the on-screen guide (used by Sports "on now" shows)
    suspend fun fetchPrograms(ch: Channel): List<Program> {
        val acc = prefs.active ?: return emptyList()
        val now = System.currentTimeMillis()
        guideCache[ch.id]?.let { if (now - it.first < 5 * 60_000L) return it.second }
        val el = XtreamClient.create(acc.server)
            .shortEpg(acc.username, acc.password, "get_short_epg", ch.id, 6)
        val list = parsePrograms(el)
        guideCache[ch.id] = now to list
        return list
    }

    // ---------- Program guide ----------
    // Cheap to call repeatedly: a channel's guide is only re-downloaded after 5 minutes
    fun loadGuide(ch: Channel?) {
        if (ch == null) {
            guide = emptyList()
            guideFor = ""
            guideError = null
            guideLoading = false
            return
        }
        val acc = prefs.active ?: return
        val now = System.currentTimeMillis()
        val cached = guideCache[ch.id]
        guideFor = ch.id
        guide = cached?.second ?: emptyList()
        if (cached != null && now - cached.first < 5 * 60_000L) {
            guideLoading = false
            guideError = if (cached.second.isEmpty()) "No guide data for this channel." else null
            return
        }
        guideLoading = cached == null
        guideError = null
        viewModelScope.launch {
            try {
                val el = XtreamClient.create(acc.server)
                    .shortEpg(acc.username, acc.password, "get_short_epg", ch.id, 12)
                val list = parsePrograms(el)
                if (prefs.active?.id == acc.id) {
                    guideCache[ch.id] = System.currentTimeMillis() to list
                    if (guideFor == ch.id) {
                        guide = list
                        guideError = if (list.isEmpty()) "No guide data for this channel." else null
                    }
                }
            } catch (e: Exception) {
                if (guideFor == ch.id && guide.isEmpty()) guideError = "Could not load the guide."
            } finally {
                if (guideFor == ch.id) guideLoading = false
            }
        }
    }

    // ---------- Auto-restart a frozen live channel ----------
    // Every 2 seconds: if a live channel is supposed to be playing but the picture has not
    // moved for 60 seconds, reload it. After 10 failed reloads in a row it stops and explains why.
    private var lastExt = "m3u8"
    private var lastPos = -1L
    private var lastMoveAt = 0L
    private var restarts = 0

    private fun startWatchdog() {
        viewModelScope.launch {
            while (true) {
                delay(2000)
                val ch = nowPlaying
                if (ch == null || playingKind != Section.Live || !player.playWhenReady || playerError != null) {
                    lastPos = -1L
                    continue
                }
                val now = System.currentTimeMillis()
                val pos = player.currentPosition
                val moving = player.playbackState == Player.STATE_READY && pos != lastPos
                if (lastPos < 0L || moving) {
                    lastMoveAt = now
                    if (moving) {
                        restarts = 0
                        retryNote = null
                    }
                }
                lastPos = pos
                if (now - lastMoveAt > FREEZE_MS) {
                    lastCause = when (player.playbackState) {
                        Player.STATE_BUFFERING -> "The stream kept buffering for a minute without getting enough data."
                        Player.STATE_READY -> "The picture froze even though the stream looked connected."
                        else -> "The stream stopped sending data."
                    }
                    retryOrFail(ch, Section.Live)
                    lastMoveAt = System.currentTimeMillis()
                    lastPos = -1L
                }
            }
        }
    }

    // Reload the stream, or give up after MAX_RESTARTS and find out why
    private fun retryOrFail(ch: Channel, kind: Section) {
        if (restarts < MAX_RESTARTS) {
            restarts++
            val n = restarts
            retryNote = "Reconnecting... (attempt $n of $MAX_RESTARTS)"
            val resumeAt = if (kind == Section.Live) 0L else player.currentPosition
            viewModelScope.launch {
                delay(RETRY_DELAY_MS)
                if (nowPlaying?.id == ch.id && playerError == null) {
                    start(ch, kind, if (kind == Section.Live) lastExt else "mp4")
                    if (resumeAt > 0) player.seekTo(resumeAt)
                }
            }
        } else {
            fail(ch, kind)
        }
    }

    private fun fail(ch: Channel, kind: Section) {
        if (kind == Section.Live && ch.id.isNotEmpty()) {
            prefs.setFailCount(ch.id, prefs.failCount(ch.id) + 1)
            failTick++
        }
        player.stop()
        retryNote = null
        playerError = "This could not be played after $MAX_RESTARTS tries."
        playerDetail = "Checking what went wrong..."
        val cause = lastCause
        val url = streamUrl(ch, kind, lastExt)
        viewModelScope.launch {
            val why = withContext(Dispatchers.IO) { diagnose(url) }
            if (nowPlaying?.id == ch.id && playerError != null) {
                playerDetail = if (cause.isBlank()) why else "$why\n\nPlayer said: $cause"
            }
        }
    }

    // Turns a player error into plain English
    private fun describe(e: PlaybackException): String {
        val http = e.cause as? HttpDataSource.InvalidResponseCodeException
        return when {
            http != null -> httpMeaning(http.responseCode)
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                "Could not connect to the provider's server."
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "The provider's server took too long to answer."
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                "The stream's data was garbled, usually a problem on the provider's side."
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                "This Fire Stick could not decode the video."
            else -> e.errorCodeName
        }
    }

    private fun httpMeaning(code: Int): String = when (code) {
        401, 403 -> "The provider refused the stream (HTTP $code). Your login may be expired, or too many devices may be using it at once."
        404 -> "The provider says this channel does not exist (HTTP 404). It may have been removed or renamed."
        in 500..599 -> "The provider's server had an error (HTTP $code)."
        else -> "The provider answered with HTTP $code."
    }

    // Runs a few quick checks and says which link in the chain is broken. Runs off the main thread.
    private fun diagnose(streamUrl: String): String {
        fun open(url: String, readTimeout: Int = 6000): Int {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 6000
                c.readTimeout = readTimeout
                c.instanceFollowRedirects = true
                return c.responseCode
            } finally {
                c.disconnect()
            }
        }
        // 1. Is the internet working at all?
        val internet = try { open("https://www.gstatic.com/generate_204") in 200..399 } catch (e: Exception) { false }
        if (!internet) return "Your Fire Stick cannot reach the internet right now. Check the Wi-Fi or router."
        // 2. Does the provider's server answer?
        try {
            open(prefs.server)
        } catch (e: Exception) {
            return "The internet works, but your provider's server is not answering. It is probably down or blocking this connection."
        }
        // 3. Does this particular stream open?
        return try {
            val code = open(streamUrl)
            if (code in 200..299) {
                "The provider's server answered and this stream opened fine just now. It was most likely a short outage on the provider's side or a weak Wi-Fi signal. Try again."
            } else {
                httpMeaning(code)
            }
        } catch (e: Exception) {
            "The provider's server is up, but this stream would not open (${e.javaClass.simpleName}). The channel may be offline."
        }
    }

    // ---------- Playback ----------
    private fun streamUrl(ch: Channel, kind: Section, ext: String): String {
        val ext2 = ch.container_extension?.takeIf { it.isNotBlank() } ?: "mp4"
        return when (kind) {
            Section.Live -> XtreamClient.liveUrl(prefs.server, prefs.username, prefs.password, ch.id, ext)
            Section.Movies -> XtreamClient.vodUrl(prefs.server, "movie", prefs.username, prefs.password, ch.id, ext2)
            Section.Series -> XtreamClient.vodUrl(prefs.server, "series", prefs.username, prefs.password, ch.id, ext2)
        }
    }

    private var startJob: kotlinx.coroutines.Job? = null

    private fun start(ch: Channel, kind: Section, ext: String, startAt: Long = 0L) {
        lastExt = ext
        // A live channel that is still not playing after 8 s gets one try with the other stream type
        // (some channels never show an error, they just sit loading on the wrong type)
        startJob?.cancel()
        if (kind == Section.Live) {
            startJob = viewModelScope.launch {
                delay(8_000)
                if (nowPlaying?.id == ch.id && playingKind == Section.Live && !triedTs &&
                    player.playbackState != Player.STATE_READY) {
                    triedTs = true
                    start(ch, Section.Live, if (ext == "ts") "m3u8" else "ts")
                }
            }
        }
        if (startAt > 0L) player.setMediaItem(MediaItem.fromUri(streamUrl(ch, kind, ext)), startAt)
        else player.setMediaItem(MediaItem.fromUri(streamUrl(ch, kind, ext)))
        player.prepare()
        player.playWhenReady = true
    }

    fun play(ch: Channel, kind: Section = section, startAt: Long = 0L, ext: String = "m3u8") {
        if (!previewing) player.volume = 1f
        if (kind == Section.Live && !previewing && !multiOpen) noteWatch(ch)
        cancelNextUp()
        saveProgress()   // remember where you were in whatever was playing before
        nowPlaying = ch
        playingKind = kind
        playerError = null
        playerDetail = null
        retryNote = null
        triedTs = false
        restarts = 0
        lastPos = -1L
        start(ch, kind, if (kind == Section.Live) (prefs.streamExt(ch.id) ?: ext) else ext, startAt)
    }

    // Movies: remembered as recently watched when you start one
    fun playFullscreen(ch: Channel, startAt: Long = 0L, ext: String = "m3u8") {
        play(ch, section, startAt, ext)
        addRecent(section, ch.id)
        fullscreen = true
    }

    // Series: the series (not the episode) is remembered, so selecting it shows its episodes again
    fun playEpisode(ep: Episode, startAt: Long = 0L) {
        val ch = Channel(stream_id = ep.id, name = ep.label, container_extension = ep.container_extension)
        lastEpisodeId = ep.id
        val sid = openSeries?.id
        val eid = ep.id
        if (!sid.isNullOrEmpty() && !eid.isNullOrEmpty()) prefs.setLastEpisode(sid, eid)
        ep.season?.trim()?.takeIf { it.isNotEmpty() }?.let { selectedSeason = it }
        play(ch, Section.Series, startAt)
        openSeries?.let { addRecent(Section.Series, it.id) }
        fullscreen = true
    }

    // Full screen opened from the Sports tab: Up / Down steps through the games that are live right now
    private var gameZapJob: kotlinx.coroutines.Job? = null
    private fun gameToast(msg: String) {
        android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun zapSportsGame(dir: Int): Boolean {
        if (!sportsReturn) return false
        val games = sports.games.filter { it.state == "in" }
        if (games.size < 2) {
            gameToast("No other live games to switch to")
            return true
        }
        val cur = games.indexOfFirst { it.leagueKey + it.id == sports.lastFocusKey }
        gameZapJob?.cancel()
        gameZapJob = viewModelScope.launch {
            val chans = liveChannelsAll()
            val pick = try {
                withContext(Dispatchers.Default) {
                    var found: Triple<SportGame, Channel, Int>? = null
                    val start = if (cur >= 0) cur else if (dir > 0) -1 else 0
                    for (step in 1..games.size) {
                        val i = ((start + dir * step) % games.size + games.size) % games.size
                        val g = games[i]
                        for (n in g.networks) {
                            if (SportsApi.isStreamOnly(n)) continue
                            val list = sports.matchCache[n] ?: SportsApi.matchChannels(n, chans, this@AppViewModel).sortedBy { isDead(it.id) }.also { sports.matchCache[n] = it }
                            val c = list.firstOrNull()
                            if (c != null) { found = Triple(g, c, i); break }
                        }
                        if (found != null) break
                    }
                    found
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (pick == null) {
                gameToast("No other live game has a channel you have")
            } else if (fullscreen && sportsReturn) {
                sports.lastFocusKey = pick.first.leagueKey + pick.first.id
                play(pick.second, Section.Live, 0L, "ts")
                addRecent(Section.Live, pick.second.id)
                gameToast("${pick.third + 1} of ${games.size}: ${pick.first.away.abbr} at ${pick.first.home.abbr}")
            }
        }
        return true
    }

    fun zap(delta: Int) {
        if (playingKind != Section.Live || section != Section.Live) return
        val list = visibleChannels().filter { it.id == nowPlaying?.id || !isDead(it.id) }
        val cur = list.indexOfFirst { it.id == nowPlaying?.id }
        if (cur < 0 || list.isEmpty()) return
        play(list[(cur + delta + list.size) % list.size])
        zapCount++
    }

    fun pausePlayer() {
        player.pause()
    }

    // Signs out of the login that is selected (its tab disappears); other tabs are untouched
    fun signOut() {
        Section.values().forEach { cache(it).clear() }
        prefs.removeActive()
        resetForAccount()
        if (prefs.active == null) screen = Screen.Login else enterAccount()
    }

    override fun onCleared() {
        saveProgress()
        player.release()
        for (p in extraPlayers) p?.release()
        super.onCleared()
    }
}