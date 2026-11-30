package com.micah.cardinal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// ---------- Local channels: ABC / NBC / FOX / CBS / CW stations, grouped by city ----------

data class LocalStation(val ch: Channel, val net: String, val number: String, val title: String)
data class LocalCity(val city: String, val stations: List<LocalStation>)

object LocalParse {
    val NETS = listOf("ABC", "NBC", "FOX", "CBS", "CW")   // the order they are shown in

    // Words right after the network name that mean it is a national cable channel, not a local station
    private val NATIONAL_AFTER = setOf(
        "NEWS", "SPORT", "SPORTS", "BUSINESS", "SOUL", "WEATHER", "NATION", "DEPORTES", "FAMILY",
        "MOVIES", "GOLF", "KIDS", "UNIVERSO", "PEACOCK", "SERIES", "CRIME", "PLUS", "PREMIUM"
    )
    private val NON_US = Regex("^\\W*(UK|GB|FR|DE|ES|IT|CA|AU|NZ|IN|MX|PT|BR|NL|TR|AR|PL|RU)\\s*[-:|\\]\\)]")
    private val NOISE = setOf(
        "HD", "FHD", "UHD", "SD", "4K", "1080P", "720P", "60FPS", "LOCAL", "LOCALS", "USA", "US", "TV",
        "CHANNEL", "CH", "LIVE", "NETWORK", "THE", "AFFILIATE", "STATION", "RAW", "BACKUP", "HEVC", "H265",
        "FEED", "MAIN", "DT", "OTA", "NEW", "PREMIUM"
    ).minus("NEW")   // NEW stays: New York, New Orleans
    private val STATES = setOf(
        "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "FL", "GA", "HI", "ID", "IL", "IN", "IA", "KS", "KY", "LA",
        "ME", "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH", "OK",
        "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY"
    )
    private val ALIAS = mapOf(
        "NY" to "NEW YORK", "NYC" to "NEW YORK", "NEW YORK CITY" to "NEW YORK", "LA" to "LOS ANGELES",
        "SF" to "SAN FRANCISCO", "DC" to "WASHINGTON DC", "WASHINGTON D C" to "WASHINGTON DC",
        "DFW" to "DALLAS FORT WORTH", "DALLAS FT WORTH" to "DALLAS FORT WORTH", "DALLAS FORT WORTH" to "DALLAS FORT WORTH",
        "KC" to "KANSAS CITY", "STL" to "ST LOUIS", "SAINT LOUIS" to "ST LOUIS", "PHILLY" to "PHILADELPHIA"
    )
    private val CALL_STOP = setOf("WEST", "WACO", "KENT")
    private val CALL_RX = Regex("^[KW][A-Z]{2,3}$")

    private fun tokens(s: String): List<String> =
        s.uppercase().replace(Regex("[^A-Z0-9]+"), " ").trim().split(" ").filter { it.isNotEmpty() }
            .map { if (it == "SAINT") "ST" else if (it == "FT") "FORT" else it }

    private fun nice(city: String): String =
        city.lowercase().split(" ").joinToString(" ") { w ->
            if (w in setOf("dc", "ny", "nj")) w.uppercase() else w.replaceFirstChar { it.uppercase() }
        }

    // Returns (network, channel number, city); city is "" when the name does not say
    fun parse(title: String, category: String): Triple<String, String, String>? {
        val up = title.uppercase()
        if (NON_US.containsMatchIn(up)) return null
        val toks = tokens(up)
        val i = toks.indexOfFirst { it in NETS }
        if (i < 0) return null
        if (toks.getOrNull(i + 1) in NATIONAL_AFTER) return null
        val net = toks[i]
        var number = ""
        val rest = ArrayList<String>()
        for ((j, t) in toks.withIndex()) {
            if (j == i) continue
            if (t.all { it.isDigit() }) {
                if (number.isEmpty() && t.length <= 2) number = t
                continue
            }
            if (t in NOISE) continue
            rest.add(t)
        }
        if (rest.size > 1) rest.removeAll { CALL_RX.matches(it) && it !in CALL_STOP }
        if (rest.size > 1 && (rest.last() == "EAST" || rest.last() == "WEST")) rest.removeAt(rest.lastIndex)
        if (rest.size > 1 && rest.last() in STATES) rest.removeAt(rest.lastIndex)
        var city = rest.joinToString(" ")
        if (city == "EAST" || city == "WEST") city = ""
        if (city.isEmpty() && category.uppercase().contains("LOCAL")) {
            val c = tokens(category).filter { it !in NETS && it !in NOISE && !it.all { ch -> ch.isDigit() } }.toMutableList()
            if (c.size > 1 && c.last() in STATES) c.removeAt(c.lastIndex)
            city = c.joinToString(" ")
        }
        city = ALIAS[city] ?: city
        return Triple(net, number, if (city.isEmpty()) "" else nice(city))
    }

    fun build(chans: List<Channel>, cats: Map<String, String>, titleOf: (Channel) -> String): List<LocalCity> {
        val byCity = HashMap<String, ArrayList<LocalStation>>()
        val seen = HashSet<String>()
        for (ch in chans) {
            val t = titleOf(ch)
            val p = parse(t, cats[ch.category_id].orEmpty()) ?: continue
            val city = p.third.ifEmpty { "Other (no city in the name)" }
            val key = p.first + "|" + city + "|" + t.uppercase().replace(Regex("[^A-Z0-9]"), "")
            if (!seen.add(key)) continue
            byCity.getOrPut(city) { ArrayList() }.add(LocalStation(ch, p.first, p.second, t))
        }
        return byCity.entries
            .map { (city, list) ->
                LocalCity(city, list.sortedWith(compareBy({ NETS.indexOf(it.net) }, { it.title.length }, { it.title })))
            }
            .sortedWith(compareBy({ it.city.startsWith("Other") }, { it.city }))
    }
}

private fun netColor(net: String): Color = when (net) {
    "ABC" -> Color(0xFF2B4C9B)
    "NBC" -> Color(0xFF6B3FA0)
    "FOX" -> Color(0xFF1F5FBF)
    "CBS" -> Color(0xFF0B6A9E)
    else -> Color(0xFF1B8A5A)
}

@Composable
fun LocalScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { vm.loadLocal() }
    BackHandler { vm.localOpen = false }
    var q by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val shown = remember(vm.localCities, q) {
        val t = q.trim().uppercase()
        if (t.isEmpty()) vm.localCities
        else vm.localCities.filter { c ->
            c.city.uppercase().contains(t) || c.stations.any { it.title.uppercase().contains(t) }
        }
    }
    LaunchedEffect(shown.isNotEmpty()) {
        if (shown.isNotEmpty()) {
            delay(300)
            try { first.requestFocus() } catch (e: Exception) { }
        }
    }
    Column(modifier.background(Color(0xFF0B1426)).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row {
            Text("LOCAL CHANNELS", fontSize = 28.sp, fontWeight = FontWeight.Black, color = Color.White, letterSpacing = 3.sp)
            Spacer(Modifier.width(14.dp))
            Text(
                "ABC  NBC  FOX  CBS  CW  •  ${vm.localCities.size} cities",
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 10.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        TvTextField(
            value = q,
            onValueChange = { q = it },
            placeholder = "Search city or channel",
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        when {
            vm.localLoading && vm.localCities.isEmpty() -> Text("Looking for local channels...")
            shown.isEmpty() -> Text(
                "No local ABC, NBC, FOX, CBS or CW channels found.\nThis tab searches the Live TV categories you picked, so make sure your local channels' category is ticked."
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(shown) { idx, c ->
                    Column {
                        Text(
                            "${c.city}  (${c.stations.size})",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(c.stations) { j, st ->
                                val shape = RoundedCornerShape(12.dp)
                                Column(
                                    Modifier
                                        .width(190.dp)
                                        .then(if (idx == 0 && j == 0) Modifier.focusRequester(first) else Modifier)
                                        .clip(shape)
                                        .background(netColor(st.net))
                                        .focusBorder()
                                        .clickable { vm.openLocalChannel(st.ch) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        st.net + if (st.number.isNotEmpty()) " ${st.number}" else "",
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    Text(
                                        st.title,
                                        fontSize = 11.sp,
                                        color = Color(0xFFE6ECF7),
                                        maxLines = 2,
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
}
