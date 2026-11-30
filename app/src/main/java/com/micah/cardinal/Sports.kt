package com.micah.cardinal

import android.content.Context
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// ---------------------------------------------------------------------------------------------
// Sports mode: ESPN-style scoreboard. Scores come from ESPN's public scoreboard feed.
// ---------------------------------------------------------------------------------------------

private val SpMaroon = Color(0xFF22D3EE)
private val SpFill = Color(0xFF0E7490)
private val SpBg = Color(0xFF070B14)
private val SpCard = Color(0xFF0F1626)
private val SpCardFocus = Color(0xFF172033)
private val SpLine = Color(0xFF1F2A3D)
private val SpDim = Color(0xFF7C8AA3)
private val SpLive = Color(0xFFE53935)
private val SpGold = Color(0xFFFFC107)

class ScoreAlert(val id: Long, val title: String, val line: String)

class SportLeague(val key: String, val label: String, val path: String, val query: String)

val SPORT_LEAGUES = listOf(
    SportLeague("cfb", "CFB", "football/college-football", "groups=80&limit=300"),
    SportLeague("nfl", "NFL", "football/nfl", ""),
    SportLeague("nba", "NBA", "basketball/nba", ""),
    SportLeague("ncaab", "NCAAB", "basketball/mens-college-basketball", "groups=50&limit=300"),
    SportLeague("mlb", "MLB", "baseball/mlb", ""),
    SportLeague("nhl", "NHL", "hockey/nhl", "")
)

// ESPN shows: Select opens the channel that carries it (show times change, so no times are listed)
class SportShow(val name: String, val blurb: String, val nets: List<String>, val find: List<String>)

val ESPN_SHOWS = listOf(
    SportShow("SportsCenter", "Highlights and news, all day", listOf("ESPN"), listOf("SPORTSCENTER", "SPORTS CENTER")),
    SportShow("First Take", "Daily sports debate", listOf("ESPN2", "ESPN"), listOf("FIRST TAKE")),
    SportShow("Get Up", "Morning news and debate", listOf("ESPN"), listOf("GET UP")),
    SportShow("The Pat McAfee Show", "Live talk and sports", listOf("ESPN"), listOf("PAT MCAFEE", "MCAFEE")),
    SportShow("Pardon the Interruption", "Two-man sports debate", listOf("ESPN"), listOf("PARDON THE INTERRUPTION", "PTI")),
    SportShow("Around the Horn", "Panel debate", listOf("ESPN"), listOf("AROUND THE HORN")),
    SportShow("College GameDay", "Saturday college football preview", listOf("ESPN"), listOf("GAMEDAY", "GAME DAY")),
    SportShow("SEC Nation", "SEC Network's road show", listOf("SEC NETWORK"), listOf("SEC NATION")),
    SportShow("NFL Live", "Daily NFL talk", listOf("ESPN2", "ESPN"), listOf("NFL LIVE")),
    SportShow("NBA Today", "Daily NBA talk", listOf("ESPN"), listOf("NBA TODAY")),
    SportShow("Sunday NFL Countdown", "NFL pregame", listOf("ESPN"), listOf("NFL COUNTDOWN")),
    SportShow("ESPNEWS", "Sports news around the clock", listOf("ESPNEWS"), listOf("ESPNEWS")),
    SportShow("ESPN Channels", "ESPN, ESPN2, ESPNU, SEC and ACC Networks", listOf("ESPN", "ESPN2", "ESPNU", "SEC NETWORK", "ACC NETWORK"), emptyList())
)

val SHOWS_TAB = SPORT_LEAGUES.size + 1     // the last tab

// A show that is on one of your channels right now (found from the channel guide)
class LiveHit(val ch: Channel, val title: String, val endMs: Long)

private fun showTitleMatches(sh: SportShow, title: String): Boolean {
    if (title.isBlank()) return false
    val t = title.uppercase()
    for (tok in sh.find) {
        if (Regex("(^|[^A-Z0-9])" + Regex.escape(tok) + "([^A-Z0-9]|\$)").containsMatchIn(t)) return true
    }
    return false
}

// Looks at the guide of the channels that could carry each show and keeps the ones airing now
suspend fun findLiveShows(vm: AppViewModel, match: (String) -> List<Channel>): Map<String, List<LiveHit>> {
    val cands = LinkedHashMap<String, Channel>()
    val perShow = HashMap<String, List<Channel>>()
    for (sh in ESPN_SHOWS) {
        if (sh.find.isEmpty()) continue
        val chs = ArrayList<Channel>()
        for (f in sh.find) chs.addAll(match(f).take(3))
        for (n in sh.nets) chs.addAll(match(n).take(3))
        val uniq = chs.distinctBy { it.id }
        perShow[sh.name] = uniq
        for (c in uniq) if (!cands.containsKey(c.id)) cands[c.id] = c
    }
    val progs = HashMap<String, List<Program>>()
    for (batch in cands.values.toList().chunked(6)) {
        val got = coroutineScope {
            batch.map { ch ->
                async {
                    ch.id to (try { vm.fetchPrograms(ch) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() })
                }
            }.awaitAll()
        }
        for ((id, list) in got) progs[id] = list
    }
    val now = System.currentTimeMillis()
    val out = HashMap<String, List<LiveHit>>()
    for (sh in ESPN_SHOWS) {
        val hits = ArrayList<LiveHit>()
        for (ch in perShow[sh.name].orEmpty()) {
            for (pr in progs[ch.id].orEmpty()) {
                if (pr.startMs <= now && now < pr.endMs && showTitleMatches(sh, pr.title)) hits.add(LiveHit(ch, pr.title, pr.endMs))
            }
        }
        if (hits.isNotEmpty()) out[sh.name] = hits
    }
    return out
}

class Conf(val id: String, val name: String)

class SportTeam(
    val name: String,
    val abbr: String,
    val logo: String?,
    val color: Color?,
    val score: String,
    val record: String,
    val rank: Int,
    val winner: Boolean
)

class SportGame(
    val id: String,
    val leagueKey: String,
    val state: String,          // "pre", "in" or "post"
    val statusText: String,
    val startMs: Long,
    val away: SportTeam,
    val home: SportTeam,
    val networks: List<String>,
    val situation: String,
    val odds: String,
    val possession: String = ""   // "away", "home" or "" (football only)
)

// ---------- Talking to ESPN ----------
object SportsApi {
    private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/"

    // The conferences of a college league (id + name), biggest conferences first
    suspend fun fetchConferences(l: SportLeague): List<Conf> = withContext(Dispatchers.IO) {
        val conn = URL(BASE + l.path + "/scoreboard/conferences").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            if (conn.responseCode != 200) throw RuntimeException("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(text).optJSONArray("conferences")
            val out = ArrayList<Conf>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("groupId").ifBlank { o.optString("id") }
                    val name = o.optString("shortName").ifBlank { o.optString("name") }
                    if (id.isNotBlank() && name.isNotBlank() && out.none { it.id == id }) out.add(Conf(id, name))
                }
            }
            val priority = listOf(
                "SEC", "Big Ten", "Big 12", "ACC", "Pac-12", "Big East", "American", "AAC", "Sun Belt",
                "Mountain West", "MAC", "Mid-American", "Conference USA", "C-USA", "Atlantic 10", "A-10",
                "WCC", "West Coast", "Independent"
            )
            fun rank(c: Conf): Int {
                val i = priority.indexOfFirst { it.equals(c.name, ignoreCase = true) }
                return if (i >= 0) i else 100
            }
            val list = out.filter { it.id != "81" }.sortedBy { rank(it) }.take(16)
            // College football also gets an FCS button (ESPN group 81), right after the big conferences
            if (l.key == "cfb") list.take(8) + Conf("81", "FCS") + list.drop(8) else list
        } finally {
            conn.disconnect()
        }
    }

    // "All" in college football = FBS + FCS games together
    suspend fun fetch(l: SportLeague, dayOffset: Int, group: String? = null): List<SportGame> {
        val main = fetchOne(l, dayOffset, group)
        if (l.key != "cfb" || group != null) return main
        val fcs = try {
            fetchOne(l, dayOffset, "81")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return main + fcs.filter { f -> main.none { it.id == f.id } }
    }

    private suspend fun fetchOne(l: SportLeague, dayOffset: Int, group: String?): List<SportGame> = withContext(Dispatchers.IO) {
        val params = mutableListOf<String>()
        val query = if (group != null) l.query.replace(Regex("groups=\\d+"), "groups=$group") else l.query
        if (query.isNotEmpty()) params.add(query)
        if (dayOffset != 0) {
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, dayOffset)
            params.add("dates=" + SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.time))
        }
        val url = BASE + l.path + "/scoreboard" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            if (conn.responseCode != 200) throw RuntimeException("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val events = JSONObject(text).optJSONArray("events")
            val out = ArrayList<SportGame>()
            if (events != null) {
                for (i in 0 until events.length()) {
                    val e = events.optJSONObject(i) ?: continue
                    val g = try { parseGame(e, l.key) } catch (ex: Exception) { null }
                    if (g != null) out.add(g)
                }
            }
            out
        } finally {
            conn.disconnect()
        }
    }

    private fun parseColor(hex: String?): Color? = try {
        if (hex.isNullOrBlank()) null else Color(("FF" + hex.trim().removePrefix("#")).toLong(16))
    } catch (e: Exception) {
        null
    }

    private fun parseTeam(c: JSONObject): SportTeam {
        val t = c.optJSONObject("team")
        val shortName = t?.optString("shortDisplayName").orEmpty()
        val name = shortName.ifBlank { t?.optString("displayName").orEmpty() }.ifBlank { t?.optString("name").orEmpty() }
        val rec = c.optJSONArray("records")?.optJSONObject(0)?.optString("summary").orEmpty()
        val r = c.optJSONObject("curatedRank")?.optInt("current", 99) ?: 99
        return SportTeam(
            name = name.ifBlank { "TBD" },
            abbr = t?.optString("abbreviation").orEmpty().ifBlank { name },
            logo = t?.optString("logo").orEmpty().ifBlank { null },
            color = parseColor(t?.optString("color")),
            score = c.optString("score", ""),
            record = rec,
            rank = if (r in 1..25) r else 0,
            winner = c.optBoolean("winner", false)
        )
    }

    private fun parseIso(s: String): Long {
        for (p in listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
            try {
                val f = SimpleDateFormat(p, Locale.US)
                f.timeZone = TimeZone.getTimeZone("UTC")
                return f.parse(s)?.time ?: continue
            } catch (e: Exception) {
            }
        }
        return 0L
    }

    private fun formatStart(ms: Long): String {
        if (ms <= 0L) return "TBD"
        val d = Date(ms)
        val day = SimpleDateFormat("yyyyMMdd", Locale.US)
        val same = day.format(d) == day.format(Date())
        return SimpleDateFormat(if (same) "h:mm a" else "EEE h:mm a", Locale.US).format(d)
    }

    private fun parseGame(e: JSONObject, leagueKey: String): SportGame? {
        val comp = e.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val comps = comp.optJSONArray("competitors") ?: return null
        var away: SportTeam? = null
        var home: SportTeam? = null
        var homeId = ""
        var awayId = ""
        for (i in 0 until comps.length()) {
            val c = comps.optJSONObject(i) ?: continue
            val t = parseTeam(c)
            val tid = c.optJSONObject("team")?.optString("id").orEmpty()
            if (c.optString("homeAway") == "home") { home = t; homeId = tid } else { away = t; awayId = tid }
        }
        if (away == null || home == null) return null

        val st = e.optJSONObject("status") ?: comp.optJSONObject("status")
        val type = st?.optJSONObject("type")
        val state = type?.optString("state").orEmpty().ifBlank { "pre" }
        val short = type?.optString("shortDetail").orEmpty()
        val typeName = type?.optString("name").orEmpty()
        val startMs = parseIso(e.optString("date", ""))
        val statusText = when {
            state == "pre" && (typeName.contains("POSTPONED") || typeName.contains("CANCELED") || typeName.contains("SUSPENDED")) -> short
            state == "pre" -> formatStart(startMs)
            else -> short.ifBlank { type?.optString("detail").orEmpty() }
        }

        val nets = LinkedHashSet<String>()
        val bc = comp.optJSONArray("broadcasts")
        if (bc != null) {
            for (i in 0 until bc.length()) {
                val names = bc.optJSONObject(i)?.optJSONArray("names") ?: continue
                for (j in 0 until names.length()) {
                    val n = names.optString(j)
                    if (n.isNotBlank()) nets.add(n)
                }
            }
        }
        if (nets.isEmpty()) {
            val geo = comp.optJSONArray("geoBroadcasts")
            if (geo != null) {
                for (i in 0 until geo.length()) {
                    val n = geo.optJSONObject(i)?.optJSONObject("media")?.optString("shortName").orEmpty()
                    if (n.isNotBlank()) nets.add(n)
                }
            }
        }

        val sit = comp.optJSONObject("situation")
        val situation = sit?.let { it.optString("downDistanceText").ifBlank { it.optString("shortDownDistanceText") } }.orEmpty()
        val poss = sit?.optString("possession").orEmpty()
        val possession = when {
            state != "in" || poss.isBlank() -> ""
            poss == homeId -> "home"
            poss == awayId -> "away"
            else -> ""
        }
        val odds = comp.optJSONArray("odds")?.optJSONObject(0)?.let { o ->
            val d = o.optString("details")
            val ou = o.optString("overUnder")
            listOf(d, if (ou.isNotBlank() && ou != "0.0") "O/U $ou" else "")
                .filter { it.isNotBlank() }
                .joinToString("  ·  ")
        }.orEmpty()

        return SportGame(
            id = e.optString("id", ""),
            leagueKey = leagueKey,
            state = state,
            statusText = statusText,
            startMs = startMs,
            away = away,
            home = home,
            networks = nets.toList(),
            situation = situation,
            odds = odds,
            possession = possession
        )
    }

    // ---------- Finding the channel that carries a network ----------
    private val STREAM_ONLY = setOf(
        "PEACOCK", "PRIME VIDEO", "AMAZON PRIME VIDEO", "APPLE TV", "NETFLIX", "YOUTUBE",
        "PARAMOUNT+", "MAX", "FUBO"
    )

    private val ALIASES = mapOf(
        "SEC NETWORK" to "SEC NETWORK|SECN|SEC NET",
        "ACC NETWORK" to "ACC NETWORK|ACCN|ACC NET",
        "BIG TEN NETWORK" to "BIG TEN NETWORK|BTN",
        "BTN" to "BIG TEN NETWORK|BTN",
        "FS1" to "FS1|FOX SPORTS 1",
        "FS2" to "FS2|FOX SPORTS 2",
        "CBSSN" to "CBSSN|CBS SPORTS NETWORK",
        "NFL NETWORK" to "NFL NETWORK|NFLN",
        "NBA TV" to "NBA TV|NBATV",
        "MLB NETWORK" to "MLB NETWORK|MLBN",
        "NHL NETWORK" to "NHL NETWORK|NHLN",
        "TRUTV" to "TRUTV",
        "ESPN2" to "ESPN2|ESPN 2|ESPN-2",
        "ESPNU" to "ESPNU|ESPN U|ESPN-U",
        "ESPNEWS" to "ESPNEWS|ESPN NEWS"
    )

    // Channels that share a word with a network but are something else
    private val EXCLUDE = mapOf(
        // Plain ESPN must not pick up ESPN2, ESPNU, ESPNews, ESPN Deportes, ESPN Classic or ESPN+, however they are spelled
        "ESPN" to Regex("ESPN[ -]?(2|U([^A-Z0-9]|\$)|NEWS|DEPORTES|CLASSIC|\\+)|(^|[^A-Z0-9])(SEC NETWORK|SEC NET|SECN|ACC NETWORK|ACC NET|ACCN|BIG TEN NETWORK|BTN|LONGHORN NETWORK)([^A-Z0-9]|\$)"),
        "ESPN2" to Regex("(^|[^A-Z0-9])(SEC NETWORK|SEC NET|SECN|ACC NETWORK|ACC NET|ACCN|BIG TEN NETWORK|BTN|LONGHORN NETWORK)([^A-Z0-9]|\$)"),
        "ESPNU" to Regex("(^|[^A-Z0-9])(SEC NETWORK|SEC NET|SECN|ACC NETWORK|ACC NET|ACCN|BIG TEN NETWORK|BTN|LONGHORN NETWORK)([^A-Z0-9]|\$)"),
        "ESPNEWS" to Regex("(^|[^A-Z0-9])(SEC NETWORK|SEC NET|SECN|ACC NETWORK|ACC NET|ACCN|BIG TEN NETWORK|BTN|LONGHORN NETWORK)([^A-Z0-9]|\$)"),
        "FOX" to Regex("FOX (NEWS|BUSINESS|SOUL|WEATHER|MOVIES|SPORTS|DEPORTES)|FOXTEL|FOX ?ONE"),
        "CBS" to Regex("CBS (SPORTS|NEWS)"),
        "NBC" to Regex("NBC (SPORTS|NEWS)"),
        "ABC" to Regex("ABC (NEWS|FAMILY)")
    )

    fun isStreamOnly(net: String): Boolean {
        val n = net.trim().uppercase()
        return n in STREAM_ONLY || n.endsWith("+")
    }

    private fun networkRegex(net: String): Regex? {
        val n = net.trim().uppercase()
        if (n.isEmpty() || isStreamOnly(n)) return null
        val alt = ALIASES[n] ?: Regex.escape(n)
        // also accepts a quality tag glued on, such as FOXHD or FOX4K
        return Regex("(^|[^A-Z0-9])($alt)(HD|FHD|UHD|SD|4K)?([^A-Z0-9]|\$)")
    }

    // ESPN-family networks are matched by exact name, so ESPN never picks up "ESPN - SEC", "ESPN PPV", "ESPN 3" and so on
    private val STRICT = mapOf(
        "ESPN" to listOf(listOf("ESPN"), listOf("ESPN", "1")),
        "ESPN2" to listOf(listOf("ESPN2"), listOf("ESPN", "2")),
        "ESPNU" to listOf(listOf("ESPNU"), listOf("ESPN", "U")),
        "ESPNEWS" to listOf(listOf("ESPNEWS"), listOf("ESPN", "NEWS"))
    )
    private val NOISE = setOf("US", "USA", "UK", "CA", "CAN", "NA", "HD", "FHD", "UHD", "SD", "4K", "RAW", "FPS", "60FPS", "50FPS", "HEVC", "H265", "H264", "VIP", "PRIME", "LIVE", "TV", "CHANNEL")
    private val GLUED = listOf("FHD", "UHD", "HD", "SD", "4K")

    private fun nameTokens(title: String, keepUsa: Boolean = false): List<String> {
        var t = title.uppercase().replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)"), " ")
        val out = ArrayList<String>()
        for (raw in t.split(Regex("[^A-Z0-9]+"))) {
            if (raw.isEmpty()) continue
            var w = raw
            var cut = true
            while (cut) {
                cut = false
                for (g in GLUED) if (w.length > g.length && w.endsWith(g)) { w = w.removeSuffix(g); cut = true; break }
            }
            if (w !in NOISE || (keepUsa && w == "USA")) out.add(w)
        }
        return out
    }

    // "USA" is also a country prefix on many channel names, so USA Network is matched by the whole cleaned-up name
    private val USA_NAMES = setOf("USA NETWORK", "USA NET", "USA")
    private val USA_FORMS = listOf(
        listOf("USA"), listOf("USA", "USA"), listOf("USA", "NETWORK"), listOf("USA", "USA", "NETWORK"),
        listOf("USA", "NET"), listOf("USA", "NETWORK", "EAST"), listOf("USA", "NETWORK", "WEST"),
        listOf("USA", "EAST"), listOf("USA", "WEST")
    )

    fun matchChannels(net: String, chans: List<Channel>, vm: AppViewModel): List<Channel> {
        val key = net.trim().uppercase()
        if (key in USA_NAMES) {
            val favs0 = vm.liveFavoriteIds().toSet()
            return chans.filter { ch ->
                listOf(ch.title, vm.chTitle(ch, Section.Live)).distinct().any { nameTokens(it, true) in USA_FORMS }
            }.sortedWith(compareBy({ if (it.id in favs0) 0 else 1 }, { it.title.length })).take(8)
        }
        val strict = STRICT[key]
        if (strict != null) {
            return chans.filter { ch ->
                val names = listOf(ch.title, vm.chTitle(ch, Section.Live)).distinct()
                names.any { nameTokens(it) in strict }
            }.sortedBy { it.title.length }.take(8)
        }
        val rx = networkRegex(net) ?: return emptyList()
        val ex = EXCLUDE[key]
        // Local broadcast networks (FOX, ABC, CBS, NBC) are often kept in a category named for the network,
        // such as "USA local-fox", with the channels named by city or call letters. Anything in such a category counts.
        val local = key in LOCAL_NETS
        val cats = if (local) vm.liveCategoryNames() else emptyMap()
        fun inNetCategory(ch: Channel): Boolean =
            local && rx.containsMatchIn(cats[ch.category_id].orEmpty().uppercase())
        val favs = vm.liveFavoriteIds().toSet()
        val recents = vm.liveRecentIds()
        return chans.filter { ch ->
            val names = listOf(ch.title.uppercase(), vm.chTitle(ch, Section.Live).uppercase()).distinct()
            val foxOne = key == "FOX" && Regex("FOX ?ONE").containsMatchIn(cats[ch.category_id].orEmpty().uppercase())   // never the Fox One streaming feeds
            !foxOne && (names.any { rx.containsMatchIn(it) } || inNetCategory(ch)) && (ex == null || names.none { ex.containsMatchIn(it) })
        }.sortedWith(
            compareBy<Channel>(
                { if (it.id in favs) 0 else 1 },                                        // your favorites first
                { recents.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }, // then what you watched lately
                { if (inNetCategory(it)) 0 else 1 },                                     // then the network's own category
                { it.title.length }
            )
        ).take(8)
    }

    private val LOCAL_NETS = setOf("FOX", "ABC", "CBS", "NBC", "CW")

    // NFL games that are only on a streaming service (such as Netflix) are looked for in the
    // "SPORTS - NFL" category of your Live TV, by the teams' names in the channel title
    private val NFL_CAT = Regex("SPORTS\\s*[-\u2013\u2014:|]\\s*NFL")
    fun nflStreamChannels(g: SportGame, chans: List<Channel>, vm: AppViewModel): List<Channel> {
        val cats = vm.liveCategoryNames()
        val pool = chans.filter { NFL_CAT.containsMatchIn(cats[it.category_id].orEmpty().uppercase()) }
        if (pool.isEmpty()) return emptyList()
        fun teamRx(t: SportTeam): Regex {
            val nick = t.name.trim().split(" ").last().uppercase()
            val parts = ArrayList<String>()
            if (nick.length >= 3) parts.add(Regex.escape(nick))
            if (t.name.trim().length >= 3) parts.add(Regex.escape(t.name.trim().uppercase()))
            if (t.abbr.length >= 2) parts.add(Regex.escape(t.abbr.uppercase()))
            return Regex("(^|[^A-Z0-9])(" + parts.joinToString("|") + ")([^A-Z0-9]|\$)")
        }
        val a = teamRx(g.away)
        val h = teamRx(g.home)
        val scored = pool.map { ch ->
            val names = listOf(ch.title.uppercase(), vm.chTitle(ch, Section.Live).uppercase()).distinct()
            val score = (if (names.any { a.containsMatchIn(it) }) 1 else 0) + (if (names.any { h.containsMatchIn(it) }) 1 else 0)
            ch to score
        }
        val hits = scored.filter { it.second > 0 }.sortedWith(compareBy({ -it.second }, { it.first.title.length })).map { it.first }
        if (hits.isNotEmpty()) return hits.take(6)
        // No team name in the title: fall back to channels named for the streaming service
        val nets = g.networks.filter { isStreamOnly(it) }.map { it.uppercase() }
        return pool.filter { ch -> val t = ch.title.uppercase(); nets.any { t.contains(it) } }.take(4)
    }
}

// ---------- State (kept while the app is open) ----------
class SportsModel(ctx: Context, private val scope: CoroutineScope) {
    private val sp = ctx.getSharedPreferences("cardinal_sports", Context.MODE_PRIVATE)

    var tab by mutableStateOf(1)               // 0 = My Teams, 1.. = the leagues
    var dayOffset by mutableStateOf(0)
    var games by mutableStateOf<List<SportGame>>(emptyList())
    val matchCache = HashMap<String, List<Channel>>()
    var matchSig = -1
    var lastFocusKey: String? = null         // the game that had focus when you left for a full-screen stream
    var gridIndex = 0
    var gridOffset = 0
    var loadedKey: String? = null            // which tab/day/conference `games` belongs to
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var updatedAt by mutableStateOf(0L)
    var showHits by mutableStateOf<Map<String, List<LiveHit>>>(emptyMap())
    var showsChecked by mutableStateOf(false)
    var showsLoading by mutableStateOf(false)
    var confs by mutableStateOf<Map<String, List<Conf>>>(emptyMap())   // league key -> its conferences
    var confId by mutableStateOf<String?>(null)                          // selected conference (null = all)
    var sortByRank by mutableStateOf(sp.getBoolean("sortByRank", false))   // false = by time, true = ranked teams first
    var pins by mutableStateOf<Set<String>>(sp.getStringSet("pins", emptySet())?.toSet() ?: emptySet())

    private fun pinKey(g: SportGame, t: SportTeam) = "${g.leagueKey}:${t.abbr}"
    fun isPinned(g: SportGame, t: SportTeam) = pinKey(g, t) in pins
    fun involvesPinned(g: SportGame) = isPinned(g, g.away) || isPinned(g, g.home)

    fun togglePin(g: SportGame, t: SportTeam) {
        val k = pinKey(g, t)
        pins = if (k in pins) pins - k else pins + k
        sp.edit().putStringSet("pins", HashSet(pins)).apply()
        if (tab == 0) games = sortGames(games.filter { involvesPinned(it) })
        else games = sortGames(games)
    }

    fun toggleSort() {
        sortByRank = !sortByRank
        sp.edit().putBoolean("sortByRank", sortByRank).apply()
        games = sortGames(games)
    }

    private fun bestRank(g: SportGame): Int {
        val r = listOf(g.away.rank, g.home.rank).filter { it > 0 }
        return r.minOrNull() ?: 99
    }

    private fun sortGames(list: List<SportGame>): List<SportGame> = list.sortedWith(
        compareBy<SportGame>(
            { when (it.state) { "in" -> 0; "pre" -> 1; else -> 2 } },   // live, then upcoming, then finals at the bottom
            { if (sortByRank) bestRank(it) else 0 },                       // optional: ranked teams first (best rank first)
            { it.startMs },        // then by time
            { it.id }
        )
    )

    // ---------- Scoring alerts: only for teams you have pinned ----------
    var alert by mutableStateOf<ScoreAlert?>(null)
    private val lastScore = HashMap<String, Int>()
    private var watching = false
    // Channels playing right now (set by the app); a game on one of them never gets a score banner
    var watchingIds: () -> Set<String> = { emptySet() }

    private fun isWatched(g: SportGame, ids: Set<String>): Boolean {
        if (ids.isEmpty()) return false
        for (n in g.networks) if (matchCache[n]?.any { it.id in ids } == true) return true
        return matchCache["NFLX:" + g.id]?.any { it.id in ids } == true
    }

    fun startScoreWatch() {
        if (watching) return
        watching = true
        scope.launch {
            delay(15_000L)
            while (true) {
                try {
                    checkScores()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                }
                delay(30_000L)
            }
        }
    }

    private suspend fun checkScores() {
        val keys = pins.map { it.substringBefore(':') }.toSet()
        if (keys.isEmpty()) return
        for (l in SPORT_LEAGUES) {
            if (l.key !in keys) continue
            val list = try {
                SportsApi.fetch(l, 0, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val playing = try { watchingIds() } catch (e: Exception) { emptySet() }
            for (g in list) {
                val watched = isWatched(g, playing)
                for (t in listOf(g.away, g.home)) {
                    if (!isPinned(g, t)) continue
                    val k = "${g.leagueKey}:${g.id}:${t.abbr}"
                    if (g.state == "pre") { lastScore[k] = 0; continue }
                    if (g.state != "in") continue
                    val now = t.score.trim().toIntOrNull() ?: continue
                    val before = lastScore[k]
                    lastScore[k] = now
                    // only pinned teams, and never for the game you are watching right now
                    if (before != null && now > before && !watched) showAlert(g, t, now - before)
                }
            }
        }
    }

    private fun showAlert(g: SportGame, t: SportTeam, pts: Int) {
        val id = System.currentTimeMillis()
        alert = ScoreAlert(
            id,
            "${t.name} scored (+$pts)",
            "${g.away.abbr} ${g.away.score}  -  ${g.home.abbr} ${g.home.score}    ${g.statusText}"
        )
        scope.launch {
            delay(9_000L)
            if (alert?.id == id) alert = null
        }
    }

    suspend fun refresh(silent: Boolean) {
        if (tab > SPORT_LEAGUES.size) return
        if (!silent) loading = true
        try {
            val leagues = if (tab == 0) SPORT_LEAGUES else listOf(SPORT_LEAGUES[tab - 1])
            val offset = dayOffset
            val grp = if (tab in 1..SPORT_LEAGUES.size) confId else null
            val all = coroutineScope {
                leagues.map { l ->
                    async {
                        try {
                            SportsApi.fetch(l, offset, grp)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (leagues.size == 1) throw e else emptyList()
                        }
                    }
                }.awaitAll()
            }.flatten()
            games = sortGames(if (tab == 0) all.filter { involvesPinned(it) } else all)
            error = null
            updatedAt = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn't load scores (${e.message ?: "network problem"}). Trying again soon."
        } finally {
            loading = false
        }
    }
}

// ---------- Screen ----------
@Composable
fun SportsScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val m = vm.sports
    val live = vm.liveChannelsAll()
    // Channel matches are kept in the model so coming back from a game doesn't redo them
    val matchSig = live.size * 31 + vm.hidden.size
    if (m.matchSig != matchSig) { m.matchCache.clear(); m.matchSig = matchSig }
    val matchCache = m.matchCache
    fun match(net: String): List<Channel> = matchCache.getOrPut(net) { SportsApi.matchChannels(net, live, vm).sortedBy { vm.isDead(it.id) } }

    fun streamGameChans(g: SportGame): List<Channel> {
        if (g.leagueKey != "nfl" || g.networks.none { SportsApi.isStreamOnly(it) }) return emptyList()
        return matchCache.getOrPut("NFLX:" + g.id) { SportsApi.nflStreamChannels(g, live, vm) }
    }
    fun streamLabel(g: SportGame): String = g.networks.firstOrNull { SportsApi.isStreamOnly(it) } ?: "Stream"

    var watchGame by remember { mutableStateOf<SportGame?>(null) }
    var focusGame by remember { mutableStateOf<SportGame?>(null) }
    val gridState = rememberLazyGridState(m.gridIndex, m.gridOffset)
    var previewMsg by remember { mutableStateOf("Highlight a game to preview it") }
    val pe = if (m.tab != SHOWS_TAB) 270.dp else 0.dp
    var pinGame by remember { mutableStateOf<SportGame?>(null) }
    var multiGame by remember { mutableStateOf<SportGame?>(null) }
    var countGame by remember { mutableStateOf<SportGame?>(null) }
    var showDialogFor by remember { mutableStateOf<SportShow?>(null) }
    val labels = remember { listOf("★ My Teams") + SPORT_LEAGUES.map { it.label } + "ESPN Shows" }
    val chipFr = remember { List(labels.size) { FocusRequester() } }

    // Loads when you change league or day, then keeps the scores fresh (30 s while a game is live)
    // Conference list for college leagues (loaded once per league)
    LaunchedEffect(m.tab) {
        val l = if (m.tab in 1..SPORT_LEAGUES.size) SPORT_LEAGUES[m.tab - 1] else null
        if (l != null && l.query.contains("groups=") && !m.confs.containsKey(l.key)) {
            val list = try {
                SportsApi.fetchConferences(l)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            m.confs = m.confs + (l.key to list)
        }
    }

    LaunchedEffect(m.tab, m.dayOffset, m.confId) {
        // Only clear when the view really changed; coming back from a game keeps the cards on screen
        val key = "${m.tab}|${m.dayOffset}|${m.confId}"
        if (m.loadedKey != key) { m.games = emptyList(); m.loadedKey = key; m.lastFocusKey = null; m.gridIndex = 0; m.gridOffset = 0 }
        if (m.tab == SHOWS_TAB) {
            // Which shows are on right now, checked against your channel guide; re-checked every 2 minutes
            while (true) {
                m.showsLoading = true
                try {
                    m.showHits = findLiveShows(vm, ::match)
                    m.showsChecked = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                }
                m.showsLoading = false
                delay(120_000L)
            }
        }
        var first = m.games.isEmpty()
        while (true) {
            m.refresh(silent = !first)
            first = false
            delay(if (m.games.any { it.state == "in" }) 30_000L else 120_000L)
        }
    }
    LaunchedEffect(Unit) {
        delay(250)
        if (m.lastFocusKey == null) try { chipFr[m.tab].requestFocus() } catch (e: Exception) { }
    }
    DisposableEffect(Unit) {
        onDispose {
            m.gridIndex = gridState.firstVisibleItemIndex
            m.gridOffset = gridState.firstVisibleItemScrollOffset
            if (!vm.sportsReturn) { vm.stopPreview(); m.lastFocusKey = null }
        }
    }
    LaunchedEffect(m.tab) { if (m.tab == SHOWS_TAB) vm.stopPreview() }
    // Preview: once the cursor has rested on a game for a second, play its first matching channel, muted
    LaunchedEffect(focusGame?.let { it.leagueKey + it.id }) {
        val g = focusGame ?: return@LaunchedEffect
        delay(350)
        var found: Channel? = null
        for (n in g.networks) {
            if (SportsApi.isStreamOnly(n)) continue
            val c = match(n).firstOrNull()
            if (c != null) { found = c; break }
        }
        if (found == null) found = streamGameChans(g).firstOrNull()
        if (found == null) {
            vm.stopPreview()
            previewMsg = if (g.networks.isEmpty()) "No TV channel listed for this game" else "No matching channel for this game"
        } else if (!(vm.previewing && vm.nowPlaying?.id == found.id)) {
            vm.startPreview(found)
        }
    }

    Box(modifier.background(SpBg)) {
    Column(Modifier.fillMaxSize()) {
        // Header
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp + pe, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(width = 5.dp, height = 26.dp).background(SpMaroon, RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(10.dp))
            Text("SPORTS", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, letterSpacing = 3.sp)
            Spacer(Modifier.weight(1f))
            if (m.tab != SHOWS_TAB) {
                SportChip(if (m.sortByRank) "Sort: Rank" else "Sort: Time", false, null) { m.toggleSort() }
                Spacer(Modifier.width(14.dp))
                SportChip("◀", false, null) { m.dayOffset -= 1 }
                Text(
                    dayLabel(m.dayOffset),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(130.dp)
                )
                SportChip("▶", false, null) { m.dayOffset += 1 }
                if (m.dayOffset != 0) {
                    Spacer(Modifier.width(8.dp))
                    SportChip("Today", false, null) { m.dayOffset = 0 }
                }
            }
        }

        // League tabs
        LazyRow(
            modifier = Modifier.padding(end = pe),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(labels) { i, l ->
                SportChip(l, m.tab == i, chipFr[i]) { m.tab = i; m.confId = null }
            }
        }

        // One button per conference (college leagues)
        val confLeague = if (m.tab in 1..SPORT_LEAGUES.size) SPORT_LEAGUES[m.tab - 1] else null
        val confList = if (confLeague != null) m.confs[confLeague.key].orEmpty() else emptyList()
        if (confList.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.padding(end = pe),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item { SportChip("All", m.confId == null, null, small = true) { m.confId = null } }
                itemsIndexed(confList) { _, c ->
                    SportChip(c.name, m.confId == c.id, null, small = true) { m.confId = c.id }
                }
            }
        }

        // Status line
        val liveCount = m.games.count { it.state == "in" }
        val updated = if (m.updatedAt > 0L) SimpleDateFormat("h:mm:ss a", Locale.US).format(Date(m.updatedAt)) else ""
        Text(
            when {
                m.tab == SHOWS_TAB -> when {
                    m.showsLoading && !m.showsChecked -> "Checking your channel guide for what's on…"
                    m.showHits.isNotEmpty() -> "${m.showHits.size} on now  ·  from your channel guide"
                    else -> "Nothing detected on right now. Select any show to open its channel anyway."
                }
                m.loading && m.games.isEmpty() -> "Loading scores…"
                m.error != null && m.games.isEmpty() -> m.error.orEmpty()
                else -> "${m.games.size} games" + (if (liveCount > 0) "  ·  $liveCount live" else "") +
                    (if (updated.isNotEmpty()) "  ·  updated $updated" else "")
            },
            color = SpDim,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 22.dp, end = 22.dp + pe, top = 2.dp, bottom = 2.dp)
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (m.tab == SHOWS_TAB) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    val liveShows = ESPN_SHOWS.filter { m.showHits[it.name].orEmpty().isNotEmpty() }
                    val otherShows = ESPN_SHOWS.filter { m.showHits[it.name].orEmpty().isEmpty() }
                    if (liveShows.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { GroupHeader("ON NOW", true) }
                        items(liveShows, key = { it.name }) { sh ->
                            ShowCard(sh, m.showHits[sh.name].orEmpty(), { n -> match(n).isNotEmpty() }) { showDialogFor = sh }
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        GroupHeader(if (liveShows.isEmpty()) "ALL SHOWS" else "NOT ON RIGHT NOW", false)
                    }
                    items(otherShows, key = { it.name }) { sh ->
                        ShowCard(sh, emptyList(), { n -> match(n).isNotEmpty() }) { showDialogFor = sh }
                    }
                }
            } else if (m.games.isEmpty()) {
                if (!m.loading) {
                    Text(
                        if (m.tab == 0) "No games for your pinned teams here.\nHold Select on any game to pin a team, then check this tab."
                        else "No games on this day.",
                        color = SpDim,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp)
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    state = gridState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    val groups = listOf("in" to "LIVE NOW", "pre" to "UPCOMING", "post" to "FINAL")
                    for ((st, title) in groups) {
                        val gs = m.games.filter {
                            when (st) {
                                "in" -> it.state == "in"
                                "pre" -> it.state == "pre"
                                else -> it.state != "in" && it.state != "pre"
                            }
                        }
                        if (gs.isEmpty()) continue
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.padding(top = 2.dp, bottom = 0.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (st == "in") {
                                    Box(Modifier.size(8.dp).background(SpLive, CircleShape))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    title,
                                    color = if (st == "in") SpLive else SpDim,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 2.sp
                                )
                            }
                        }
                        items(gs, key = { it.leagueKey + it.id }) { g ->
                            val gKey = g.leagueKey + g.id
                            val restore = gKey == m.lastFocusKey
                            val fr = remember { FocusRequester() }
                            if (restore) LaunchedEffect(Unit) {
                                delay(250)
                                try { fr.requestFocus() } catch (e: Exception) { }
                            }
                            GameCard(
                                focusReq = if (restore) fr else null,
                                g = g,
                                pinned = m.involvesPinned(g),
                                awayPinned = m.isPinned(g, g.away),
                                homePinned = m.isPinned(g, g.home),
                                haveNet = { n -> match(n).isNotEmpty() || (SportsApi.isStreamOnly(n) && streamGameChans(g).isNotEmpty()) },
                                onSelect = { watchGame = g },
                                onFocused = { focusGame = g; m.lastFocusKey = gKey },
                                onMenu = { pinGame = g }
                            )
                        }
                    }
                }
            }
        }

    }
        if (m.tab != SHOWS_TAB) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 20.dp)
                    .size(width = 240.dp, height = 135.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black)
                    .border(1.dp, SpLine, RoundedCornerShape(10.dp))
            ) {
                if (vm.previewing) {
                    AndroidView(
                        factory = { ctx ->
                            (android.view.LayoutInflater.from(ctx).inflate(R.layout.player_texture, null) as PlayerView).apply {
                                useController = false
                                isFocusable = false
                                isFocusableInTouchMode = false
                                player = vm.player
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        "PREVIEW · " + vm.previewName,
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                } else {
                    Text(
                        previewMsg,
                        color = SpDim,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(12.dp)
                    )
                }
            }
        }
    }

    watchGame?.let { g ->
        val opts = ArrayList<Pair<String, Channel>>()
        for (n in g.networks) {
            for (ch in match(n).take(4)) if (opts.none { it.second.id == ch.id }) opts.add(n to ch)
        }
        for (ch in streamGameChans(g)) if (opts.none { it.second.id == ch.id }) opts.add(streamLabel(g) to ch)
        val streamOnly = g.networks.filter { SportsApi.isStreamOnly(it) }
        val empty = if (g.networks.isEmpty()) "No TV channel is listed for this game yet."
        else if (streamOnly.size == g.networks.size) "This game is streaming only (${streamOnly.joinToString(", ")})."
        else "None of your live channels match ${g.networks.joinToString(", ")}. Try searching Live TV for the network name."
        WatchDialog(
            vm,
            "${g.away.name} at ${g.home.name}",
            g.statusText + if (g.networks.isNotEmpty()) "  ·  " + g.networks.joinToString(", ") else "",
            opts.take(10),
            empty
        ) { watchGame = null }
    }
    showDialogFor?.let { sh ->
        val opts = ArrayList<Pair<String, Channel>>()
        for (h in m.showHits[sh.name].orEmpty()) {
            if (opts.none { it.second.id == h.ch.id }) opts.add("On now: ${h.title}" to h.ch)
        }
        for (f in sh.find) {
            for (ch in match(f).take(3)) if (opts.none { it.second.id == ch.id }) opts.add(sh.name to ch)
        }
        for (n in sh.nets) {
            for (ch in match(n).take(3)) if (opts.none { it.second.id == ch.id }) opts.add(n to ch)
        }
        WatchDialog(
            vm,
            sh.name,
            sh.blurb,
            opts.take(10),
            "None of your live channels match ${sh.nets.joinToString(", ")}. Try searching Live TV."
        ) { showDialogFor = null }
    }
    pinGame?.let { g ->
        PinDialog(
            m, g,
            if (vm.multiChans.isEmpty()) "Watch several games at once (1 to 4)"
            else "Add this game to the split screen (${vm.multiChans.size} of ${vm.multiTarget} chosen)",
            { pinGame = null; if (vm.multiChans.isEmpty()) countGame = g else multiGame = g },
            onCancelSplit = if (vm.multiChans.isEmpty()) null else ({ vm.cancelMultiPick(); pinGame = null })
        ) { pinGame = null }
    }
    countGame?.let { g ->
        CountDialog(
            onPick = { n ->
                countGame = null
                if (n == 1) watchGame = g else { vm.multiTarget = n; multiGame = g }
            }
        ) { countGame = null }
    }
    multiGame?.let { g ->
        val opts = ArrayList<Pair<String, Channel>>()
        for (n in g.networks) {
            for (ch in match(n).take(4)) if (opts.none { it.second.id == ch.id }) opts.add(n to ch)
        }
        for (ch in streamGameChans(g)) if (opts.none { it.second.id == ch.id }) opts.add(streamLabel(g) to ch)
        WatchDialog(
            vm,
            "${g.away.name} at ${g.home.name}",
            "Split screen: pick a channel for game ${vm.multiChans.size + 1} of ${vm.multiTarget}",
            opts.take(10),
            "None of your live channels match ${g.networks.joinToString(", ")}.",
            { ch -> vm.addToMulti(ch, "${g.away.abbr} at ${g.home.abbr}") }
        ) { multiGame = null }
    }
}

private fun dayLabel(offset: Int): String = when (offset) {
    0 -> "Today"
    1 -> "Tomorrow"
    -1 -> "Yesterday"
    else -> {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, offset)
        SimpleDateFormat("EEE, MMM d", Locale.US).format(cal.time)
    }
}

@Composable
private fun SportChip(text: String, selected: Boolean, fr: FocusRequester?, small: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    Text(
        text,
        color = Color.White,
        fontSize = if (small) 12.sp else 14.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) SpFill else SpCard)
            .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else SpLine, shape)
            .then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (small) 12.dp else 16.dp, vertical = if (small) 5.dp else 8.dp)
    )
}

@Composable
private fun GameCard(
    g: SportGame,
    pinned: Boolean,
    awayPinned: Boolean,
    homePinned: Boolean,
    haveNet: (String) -> Boolean,
    onSelect: () -> Unit,
    onMenu: () -> Unit,
    onFocused: () -> Unit = {},
    focusReq: FocusRequester? = null
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .height(142.dp)   // every card is the same size, whatever lines it has
            .clip(shape)
            .background(if (focused) SpCardFocus else SpCard)
            .border(if (focused) 3.dp else 1.dp, if (focused) SpMaroon else SpLine, shape)
            // Quick press: watch. Hold Select: pin teams / watch several games at once
            .selectOrHold(onHold = onMenu, onClick = onSelect)
            .then(if (focusReq != null) Modifier.focusRequester(focusReq) else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .clickable(onClick = onSelect)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        // Status line + networks
        Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            if (g.state == "in") {
                Box(Modifier.size(7.dp).background(SpLive, CircleShape))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                g.statusText,
                color = if (g.state == "in") SpLive else SpDim,
                fontSize = 12.sp,
                fontWeight = if (g.state == "in") FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (pinned) {
                Spacer(Modifier.width(6.dp))
                Text("★", color = SpGold, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            for (n in g.networks.take(2)) {
                val have = haveNet(n)
                Text(
                    n,
                    color = if (have) Color.White else SpDim,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .background(if (have) SpFill else SpLine, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        TeamRow(g.away, g.state, awayPinned, g.possession == "away")
        Spacer(Modifier.height(3.dp))
        TeamRow(g.home, g.state, homePinned, g.possession == "home")

        val extra = if (g.state == "in") g.situation else if (g.state == "pre") g.odds else ""
        Spacer(Modifier.height(3.dp))
        // Bottom line always takes the same space, even when there is nothing to show
        Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.CenterStart) {
            if (extra.isNotBlank()) {
                Text(
                    extra,
                    color = if (g.state == "in") Color(0xFFE8EEF8) else SpDim,
                    fontSize = if (g.state == "in") 12.sp else 11.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (g.state == "in") FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun TeamRow(t: SportTeam, state: String, pinned: Boolean, hasBall: Boolean = false) {
    val loser = state == "post" && !t.winner
    val textColor = if (loser) SpDim else Color.White
    Row(Modifier.fillMaxWidth().height(33.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = 4.dp, height = 26.dp)
                .background(t.color ?: SpLine, RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            if (t.logo != null) {
                AsyncImage(
                    model = t.logo,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(t.abbr.take(3), color = SpDim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.rank > 0) {
                    Text("${t.rank}", color = SpDim, fontSize = 11.sp, modifier = Modifier.padding(end = 5.dp))
                }
                Text(
                    t.name,
                    color = textColor,
                    fontSize = 14.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (t.winner || state == "in") FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (pinned) Text(" ★", color = SpGold, fontSize = 11.sp)
                if (hasBall) {
                    Spacer(Modifier.width(8.dp))
                    // small yellow arrow pointing at the team with the ball
                    Canvas(Modifier.size(width = 9.dp, height = 11.dp)) {
                        val p = androidx.compose.ui.graphics.Path().apply {
                            moveTo(0f, size.height / 2f)
                            lineTo(size.width, 0f)
                            lineTo(size.width, size.height)
                            close()
                        }
                        drawPath(p, SpGold)
                    }
                }
            }
            if (t.record.isNotBlank()) {
                Text(t.record, color = SpDim, fontSize = 10.sp, lineHeight = 11.sp, maxLines = 1, softWrap = false)
            }
        }
        if (state != "pre") {
            Text(
                t.score,
                color = textColor,
                fontSize = 24.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

// Pick which of your channels to open
@Composable
private fun WatchDialog(
    vm: AppViewModel,
    title: String,
    subtitle: String,
    shown: List<Pair<String, Channel>>,
    emptyMsg: String,
    onPick: (Channel) -> Unit = { vm.watchLiveChannel(it) },
    onClose: () -> Unit
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium)
                if (shown.isEmpty()) {
                    Text(emptyMsg, style = MaterialTheme.typography.bodyMedium)
                } else {
                    shown.forEachIndexed { i, (net, ch) ->
                        Button(
                            onClick = {
                                onClose()
                                onPick(ch)
                            },
                            modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth()
                        ) {
                            Text("$net  —  ${vm.chTitle(ch, Section.Live)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                OutlinedButton(
                    onClick = onClose,
                    modifier = (if (shown.isEmpty()) Modifier.focusRequester(first) else Modifier).fillMaxWidth()
                ) { Text("Close") }
            }
        }
    }
}

@Composable
private fun GroupHeader(title: String, live: Boolean) {
    Row(Modifier.padding(top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (live) {
            Box(Modifier.size(8.dp).background(SpLive, CircleShape))
            Spacer(Modifier.width(8.dp))
        }
        Text(title, color = if (live) SpLive else SpDim, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
    }
}

@Composable
private fun ShowCard(sh: SportShow, hits: List<LiveHit>, haveNet: (String) -> Boolean, onSelect: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) SpCardFocus else SpCard)
            .border(if (focused) 3.dp else 1.dp, if (focused) SpMaroon else SpLine, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onSelect)
            .padding(14.dp)
    ) {
        Text(sh.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        val hit = hits.firstOrNull()
        if (hit != null) {
            val until = SimpleDateFormat("h:mm a", Locale.US).format(Date(hit.endMs))
            Text("LIVE until $until", color = SpLive, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(hit.title, color = SpDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Text(sh.blurb, color = SpDim, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (n in sh.nets.take(3)) {
                val have = haveNet(n)
                Text(
                    n,
                    color = if (have) Color.White else SpDim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .background(if (have) SpFill else SpLine, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }
    }
}

// Menu on a game: pin or unpin either team
@Composable
private fun PinDialog(m: SportsModel, g: SportGame, splitLabel: String, onSplit: () -> Unit, onCancelSplit: (() -> Unit)? = null, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Pin teams", style = MaterialTheme.typography.titleLarge)
                Text("Pinned teams get a ★, move to the top, and show up under My Teams.", style = MaterialTheme.typography.bodyMedium)
                for ((i, t) in listOf(g.away, g.home).withIndex()) {
                    Button(
                        onClick = { m.togglePin(g, t) },
                        modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth()
                    ) {
                        Text(if (m.isPinned(g, t)) "★ ${t.name} (tap to unpin)" else "☆ Pin ${t.name}")
                    }
                }
                Button(onClick = onSplit, modifier = Modifier.fillMaxWidth()) { Text(splitLabel) }
                if (onCancelSplit != null) OutlinedButton(onClick = onCancelSplit, modifier = Modifier.fillMaxWidth()) { Text("Cancel the split screen") }
                OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
        }
    }
}


// How many games to watch together
@Composable
private fun CountDialog(onPick: (Int) -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("How many games?", style = MaterialTheme.typography.titleLarge)
                Text("You pick a channel for this game now, then choose the others from the list.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { onPick(1) }, modifier = Modifier.focusRequester(first).fillMaxWidth()) { Text("1 game (full screen)") }
                Button(onClick = { onPick(2) }, modifier = Modifier.fillMaxWidth()) { Text("2 games side by side") }
                Button(onClick = { onPick(3) }, modifier = Modifier.fillMaxWidth()) { Text("3 games") }
                Button(onClick = { onPick(4) }, modifier = Modifier.fillMaxWidth()) { Text("4 games (2 x 2)") }
                OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            }
        }
    }
}
