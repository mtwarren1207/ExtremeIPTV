package com.micah.cardinal

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.Streaming
import java.io.File
import java.util.concurrent.TimeUnit

// ---------- The three sections of the app ----------
enum class Section(
    val label: String,
    val key: String,
    val catsAction: String,
    val itemsAction: String
) {
    Live("Live TV", "live", "get_live_categories", "get_live_streams"),
    Movies("Movies", "movies", "get_vod_categories", "get_vod_streams"),
    Series("Series", "series", "get_series_categories", "get_series");

    // Movies and Series get a "Recently watched" list (Live TV does not)
    val hasRecent: Boolean get() = this != Live
}

// ---------- Models ----------
data class LoginResponse(val user_info: UserInfo?, val server_info: ServerInfo?)
data class UserInfo(val username: String?, val auth: String?, val status: String?, val exp_date: String?)
data class ServerInfo(val url: String?, val port: String?)
data class Category(val category_id: String, val category_name: String)

// One item in a list: a live channel, a movie, or a series
data class Channel(
    val stream_id: String? = null,
    val series_id: String? = null,
    val name: String? = null,
    val category_id: String? = null,
    val container_extension: String? = null,
    val stream_icon: JsonElement? = null,   // channel logo / movie poster
    val cover: JsonElement? = null          // series poster
) {
    val id: String get() = (stream_id ?: series_id).orEmpty()
    val title: String get() = name.orEmpty().trim()

    // First usable picture address, or null
    val art: String?
        get() {
            for (e in listOf(stream_icon, cover)) {
                if (e != null && e.isJsonPrimitive) {
                    val u = e.asString.trim()
                    if (u.startsWith("http")) return u
                }
            }
            return null
        }
}

data class Episode(
    val id: String? = null,
    val title: String? = null,
    val episode_num: String? = null,
    val season: String? = null,
    val container_extension: String? = null,
    val info: JsonElement? = null           // per-episode details (plot, duration), when the server sends them
) {
    val label: String
        get() {
            val t = title.orEmpty().trim()
            return "S${season ?: "?"} E${episode_num ?: "?"}" + if (t.isNotEmpty()) "  $t" else ""
        }
}

data class SeriesInfoResponse(val episodes: JsonElement?)

// One TV program from the guide (times are epoch milliseconds)
data class Program(
    val title: String,
    val description: String,
    val startMs: Long,
    val endMs: Long
)

private fun JsonObject.str(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive }?.asString

// Xtream sends program titles and descriptions as Base64 text
private fun decodeEpgText(s: String?): String {
    if (s.isNullOrBlank()) return ""
    return try {
        val decoded = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8).trim()
        if (decoded.contains('�')) s.trim() else decoded
    } catch (e: Exception) {
        s.trim()
    }
}

fun parsePrograms(el: JsonElement?): List<Program> {
    if (el == null || !el.isJsonObject) return emptyList()
    val listings = el.asJsonObject.get("epg_listings")
    if (listings == null || !listings.isJsonArray) return emptyList()
    val out = mutableListOf<Program>()
    for (item in listings.asJsonArray) {
        if (!item.isJsonObject) continue
        val o = item.asJsonObject
        val start = o.str("start_timestamp")?.toLongOrNull()
        val stop = o.str("stop_timestamp")?.toLongOrNull()
        if (start == null || stop == null || stop <= start) continue
        out.add(
            Program(
                title = decodeEpgText(o.str("title")),
                description = decodeEpgText(o.str("description")),
                startMs = start * 1000,
                endMs = stop * 1000
            )
        )
    }
    return out.sortedBy { it.startMs }
}

// ---------- Xtream Codes API ----------
interface XtreamApi {
    @GET("player_api.php")
    suspend fun login(
        @Query("username") username: String,
        @Query("password") password: String
    ): LoginResponse

    @GET("player_api.php")
    suspend fun categories(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String
    ): List<Category>

    // Every item in the section at once (no category), used by the Kids tab
    @Streaming
    @GET("player_api.php")
    suspend fun allItems(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String
    ): ResponseBody

    @GET("player_api.php")
    suspend fun items(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String,
        @Query("category_id") categoryId: String
    ): List<Channel>

    @GET("player_api.php")
    suspend fun seriesInfo(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String,
        @Query("series_id") seriesId: String
    ): SeriesInfoResponse

    // Full details of one series / one movie (plot, year, genre, cast), read as plain JSON
    @GET("player_api.php")
    suspend fun seriesInfoRaw(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String,
        @Query("series_id") seriesId: String
    ): JsonElement

    @GET("player_api.php")
    suspend fun vodInfo(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String,
        @Query("vod_id") vodId: String
    ): JsonElement

    @GET("player_api.php")
    suspend fun shortEpg(
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String,
        @Query("stream_id") streamId: String,
        @Query("limit") limit: Int
    ): JsonElement
}

object XtreamClient {
    private fun baseUrl(server: String): String {
        var base = server.trim()
        if (!base.startsWith("http")) base = "http://$base"
        if (!base.endsWith("/")) base += "/"
        return base
    }

    fun create(server: String): XtreamApi {
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder()
            .baseUrl(baseUrl(server))
            .client(http)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(XtreamApi::class.java)
    }

    fun liveUrl(server: String, user: String, pass: String, streamId: String, ext: String): String =
        "${baseUrl(server)}live/$user/$pass/$streamId.$ext"

    // kind is "movie" or "series"
    fun vodUrl(server: String, kind: String, user: String, pass: String, id: String, ext: String): String =
        "${baseUrl(server)}$kind/$user/$pass/$id.$ext"
}

// ---------- Saved logins and settings ----------
data class Account(
    val id: String,
    val name: String,
    val server: String,
    val username: String,
    val password: String
)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("cardinal", Context.MODE_PRIVATE)
    private val gson = Gson()

    init {
        migrateOldLogin()
    }

    // Older versions kept a single login; move it into the first tab
    private fun migrateOldLogin() {
        if (sp.contains("accounts")) return
        val oldServer = sp.getString("server", "") ?: ""
        val oldUser = sp.getString("username", "") ?: ""
        if (oldServer.isBlank() || oldUser.isBlank()) return
        val acc = Account("a1", oldUser, oldServer, oldUser, sp.getString("password", "") ?: "")
        val e = sp.edit()
        e.putString("accounts", gson.toJson(listOf(acc)))
        e.putString("active", "a1")
        for (sec in Section.values()) {
            val oldKey = if (sec == Section.Live) "live_cats" else "${sec.key}_cats"
            val old = sp.getStringSet(oldKey, null)
            if (old != null) e.putStringSet("a1_${sec.key}_cats", old.toSet())
            e.remove(oldKey)
        }
        e.putString("a1_favorites", sp.getString("favorites", "") ?: "")
        e.remove("favorites").remove("server").remove("username").remove("password")
        e.apply()
    }

    var accounts: List<Account>
        get() = try {
            gson.fromJson(sp.getString("accounts", "[]"), Array<Account>::class.java)?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        private set(v) {
            sp.edit().putString("accounts", gson.toJson(v)).apply()
        }

    private var activeId: String
        get() = sp.getString("active", "") ?: ""
        set(v) {
            sp.edit().putString("active", v).apply()
        }

    // The login (tab) that is currently selected
    val active: Account?
        get() {
            val list = accounts
            return list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
        }

    private val aid: String get() = active?.id ?: "none"

    val server: String get() = active?.server ?: ""
    val username: String get() = active?.username ?: ""
    val password: String get() = active?.password ?: ""
    val isLoggedIn: Boolean get() = active != null

    // ---- Which stream type works for each live channel, and which channels keep failing ----
    fun streamExt(chId: String): String? = sp.getString("ext_${aid}_$chId", null)

    fun setStreamExt(chId: String, ext: String) {
        if (streamExt(chId) != ext) sp.edit().putString("ext_${aid}_$chId", ext).apply()
    }

    fun failCount(chId: String): Int = sp.getInt("fail_${aid}_$chId", 0)

    fun setFailCount(chId: String, n: Int) {
        if (failCount(chId) != n) sp.edit().putInt("fail_${aid}_$chId", n).apply()
    }

    fun hiddenChannels(): Set<String> = sp.getStringSet("hidden_$aid", emptySet())?.toSet() ?: emptySet()

    fun setHiddenChannels(v: Set<String>) {
        sp.edit().putStringSet("hidden_$aid", HashSet(v)).apply()
    }

    // ---- Kids tab, and "add to Favorites?" counters ----
    fun kidsAdded(): Set<String> = sp.getStringSet("kids_$aid", emptySet())?.toSet() ?: emptySet()
    fun setKidsAdded(v: Set<String>) { sp.edit().putStringSet("kids_$aid", HashSet(v)).apply() }
    fun kidsFavs(): Set<String> = sp.getStringSet("kidsfav_$aid", emptySet())?.toSet() ?: emptySet()
    fun setKidsFavs(v: Set<String>) { sp.edit().putStringSet("kidsfav_$aid", HashSet(v)).apply() }
    fun kidsRemoved(): Set<String> = sp.getStringSet("kidsrm_$aid", emptySet())?.toSet() ?: emptySet()
    fun setKidsRemoved(v: Set<String>) { sp.edit().putStringSet("kidsrm_$aid", HashSet(v)).apply() }
    fun watchCount(chId: String): Int = sp.getInt("watch_${aid}_$chId", 0)
    fun setWatchCount(chId: String, n: Int) { sp.edit().putInt("watch_${aid}_$chId", n).apply() }
    fun favDeclined(): Set<String> = sp.getStringSet("favno_$aid", emptySet())?.toSet() ?: emptySet()
    fun setFavDeclined(v: Set<String>) { sp.edit().putStringSet("favno_$aid", HashSet(v)).apply() }

    fun addAccount(name: String, server: String, user: String, pass: String): Account {
        val list = accounts.toMutableList()
        val existing = list.firstOrNull { it.server.equals(server, ignoreCase = true) && it.username == user }
        val label = name.ifBlank { existing?.name ?: user }
        val acc = Account(existing?.id ?: "a${System.currentTimeMillis()}", label, server, user, pass)
        if (existing != null) list[list.indexOf(existing)] = acc else list.add(acc)
        accounts = list
        activeId = acc.id
        return acc
    }

    fun setActive(id: String) {
        if (accounts.any { it.id == id }) activeId = id
    }

    // Removes the selected login and everything saved for it, then selects the next one
    fun removeActive() {
        val id = aid
        val e = sp.edit()
        for (sec in Section.values()) {
            e.remove("${id}_${sec.key}_cats")
            e.remove("${id}_${sec.key}_favorites")
            e.remove("${id}_${sec.key}_recent")
            e.remove("${id}_${sec.key}_refreshed")
            e.remove("${id}_${sec.key}_order")
            e.remove("${id}_${sec.key}_names")
            e.remove("${id}_${sec.key}_chnames")
        }
        e.remove("${id}_favorites")
        e.remove("${id}_progress")
        e.remove("${id}_watched")
        e.apply()
        val rest = accounts.filter { it.id != id }
        accounts = rest
        activeId = rest.firstOrNull()?.id ?: ""
    }

    fun selected(sec: Section): Set<String> =
        (sp.getStringSet("${aid}_${sec.key}_cats", emptySet()) ?: emptySet()).toSet()

    fun setSelected(sec: Section, v: Set<String>) {
        sp.edit().putStringSet("${aid}_${sec.key}_cats", v).apply()
    }

    // Ordered favorites for each section (separate for each login).
    // Live TV keeps its original key so the favorites you already saved carry over.
    private fun favKey(sec: Section) =
        if (sec == Section.Live) "${aid}_favorites" else "${aid}_${sec.key}_favorites"

    private fun readIds(key: String): List<String> =
        (sp.getString(key, "") ?: "").split(",").filter { it.isNotBlank() }

    fun favorites(sec: Section): List<String> = readIds(favKey(sec))

    fun setFavorites(sec: Section, v: List<String>) {
        sp.edit().putString(favKey(sec), v.joinToString(",")).apply()
    }

    // Recently watched ids, newest first
    fun recents(sec: Section): List<String> = readIds("${aid}_${sec.key}_recent")

    fun setRecents(sec: Section, v: List<String>) {
        sp.edit().putString("${aid}_${sec.key}_recent", v.joinToString(",")).apply()
    }

    // When the list for a section was last downloaded (used for the once-a-day refresh)
    fun lastRefresh(sec: Section): Long = sp.getLong("${aid}_${sec.key}_refreshed", 0L)

    fun setLastRefresh(sec: Section, t: Long) {
        sp.edit().putLong("${aid}_${sec.key}_refreshed", t).apply()
    }

    // Your own order for the category list (category ids, first = top)
    fun catOrder(sec: Section): List<String> = readIds("${aid}_${sec.key}_order")

    fun setCatOrder(sec: Section, v: List<String>) {
        sp.edit().putString("${aid}_${sec.key}_order", v.joinToString(",")).apply()
    }

    // Your own names for categories (category id -> name)
    fun catNames(sec: Section): Map<String, String> = try {
        val o = gson.fromJson(sp.getString("${aid}_${sec.key}_names", "{}"), JsonObject::class.java)
        val out = mutableMapOf<String, String>()
        o?.entrySet()?.forEach { (k, v) -> if (v.isJsonPrimitive) out[k] = v.asString }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    fun setCatNames(sec: Section, m: Map<String, String>) {
        val o = JsonObject()
        m.forEach { (k, v) -> o.addProperty(k, v) }
        sp.edit().putString("${aid}_${sec.key}_names", o.toString()).apply()
    }

    // Your own names for individual channels / movies / series (id -> name)
    fun chNames(sec: Section): Map<String, String> = try {
        val o = gson.fromJson(sp.getString("${aid}_${sec.key}_chnames", "{}"), JsonObject::class.java)
        val out = mutableMapOf<String, String>()
        o?.entrySet()?.forEach { (k, v) -> if (v.isJsonPrimitive) out[k] = v.asString }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    fun setChNames(sec: Section, m: Map<String, String>) {
        val o = JsonObject()
        m.forEach { (k, v) -> o.addProperty(k, v) }
        sp.edit().putString("${aid}_${sec.key}_chnames", o.toString()).apply()
    }

    // How far you got in each movie / episode (key "section:id" -> milliseconds)
    private fun progressMap(): Map<String, Long> = try {
        val o = gson.fromJson(sp.getString("${aid}_progress", "{}"), JsonObject::class.java)
        val out = mutableMapOf<String, Long>()
        o?.entrySet()?.forEach { (k, v) -> if (v.isJsonPrimitive) out[k] = v.asLong }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    fun resumePos(sec: Section, id: String): Long = progressMap()["${sec.key}:$id"] ?: 0L

    // The last episode you played in each series, so opening the series lands on it again
    fun lastEpisode(seriesId: String): String? = sp.getString("${aid}_lastep_$seriesId", null)
    fun setLastEpisode(seriesId: String, episodeId: String) { sp.edit().putString("${aid}_lastep_$seriesId", episodeId).apply() }

    // Movies and episodes that have been watched (all the way, or into the end credits)
    fun watched(): Set<String> = sp.getStringSet("${aid}_watched", emptySet())?.toSet() ?: emptySet()
    fun setWatched(all: Set<String>) { sp.edit().putStringSet("${aid}_watched", HashSet(all)).apply() }

    // 0 or less forgets the spot (finished or started over)
    fun setResumePos(sec: Section, id: String, ms: Long) {
        val m = progressMap().toMutableMap()
        val k = "${sec.key}:$id"
        if (ms <= 0L) {
            if (m.remove(k) == null) return
        } else {
            m[k] = ms
        }
        val o = JsonObject()
        m.forEach { (key, v) -> o.addProperty(key, v) }
        sp.edit().putString("${aid}_progress", o.toString()).apply()
    }

    var subtitlesOn: Boolean
        get() = sp.getBoolean("subs", false)
        set(v) {
            sp.edit().putBoolean("subs", v).apply()
        }
}

// ---------- Local cache so the app opens instantly ----------
data class LiveCache(val categories: List<Category>, val channels: List<Channel>)

class ChannelCache(context: Context, key: String) {
    private val file = File(context.filesDir, "${key}_cache.json")
    private val gson = Gson()

    fun load(): LiveCache? = try {
        if (file.exists()) gson.fromJson(file.readText(), LiveCache::class.java) else null
    } catch (e: Exception) {
        null
    }

    fun save(data: LiveCache) {
        try {
            file.writeText(gson.toJson(data))
        } catch (e: Exception) {
        }
    }

    fun clear() {
        file.delete()
    }
}