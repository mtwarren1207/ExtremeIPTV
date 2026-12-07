package com.micah.cardinal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.delay

// What the server tells us about a movie or a series
data class ItemInfo(
    val plot: String = "",
    val meta: String = "",      // year, genre, rating
    val cast: String = "",
    val failed: Boolean = false
)

private fun JsonElement?.asObj(): JsonObject? =
    if (this != null && this.isJsonObject) this.asJsonObject else null

private fun JsonObject.text(vararg names: String): String {
    for (n in names) {
        val e = get(n)
        if (e != null && e.isJsonPrimitive) {
            val t = e.asString.trim()
            if (t.isNotEmpty() && t != "null" && t != "0") return t
        }
    }
    return ""
}

// Reads the "info" part of a get_vod_info / get_series_info answer
fun parseItemInfo(root: JsonElement?): ItemInfo {
    val info = root.asObj()?.get("info").asObj() ?: return ItemInfo()
    val plot = info.text("plot", "description")
    val date = info.text("releasedate", "releaseDate", "release_date", "year")
    val year = if (date.length >= 4 && date.take(4).all { it.isDigit() }) date.take(4) else ""
    val genre = info.text("genre").take(60)
    val rating = info.text("rating", "rating_5based")
    val parts = listOfNotNull(
        year.ifEmpty { null },
        genre.ifEmpty { null },
        rating.ifEmpty { null }?.let { "★ $it" }
    )
    return ItemInfo(plot = plot, meta = parts.joinToString("  ·  "), cast = info.text("cast", "actors").take(140))
}

// One episode's own plot and length, when the server sends them
private fun episodeBlurb(ep: Episode): Pair<String, String> {
    val info = ep.info.asObj() ?: return "" to ""
    return info.text("plot", "description") to info.text("duration")
}

// Under the mini player on Movies and Series: the description of whatever is highlighted
@Composable
fun DescriptionPanel(vm: AppViewModel, modifier: Modifier) {
    val sec = vm.section
    val inEpisodes = sec == Section.Series && vm.openSeries != null
    val item: Channel? = if (inEpisodes) vm.openSeries else if (vm.detailSec == sec) vm.detailItem else null
    val ep = if (inEpisodes) vm.detailEpisode else null

    // Wait a moment so scrolling quickly through a list doesn't ask the server for every title
    LaunchedEffect(item?.id, sec) {
        if (item != null) {
            delay(350)
            vm.loadInfo(sec, item)
        }
    }
    val info = item?.let { vm.infoCache[vm.infoKey(sec, it.id)] }
    val dim = Color(0xFFB8C4D9)

    Column(modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (item == null) {
            Text(
                "Highlight a ${if (sec == Section.Movies) "movie" else "series"} to read its description.",
                color = dim
            )
            return@Column
        }
        Text(
            vm.chTitle(item, sec),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (info != null && info.meta.isNotEmpty()) {
            Text(info.meta, style = MaterialTheme.typography.bodySmall, color = dim, modifier = Modifier.padding(top = 2.dp))
        }
        val (epPlot, epLen) = if (ep != null) episodeBlurb(ep) else "" to ""
        if (ep != null && epPlot.isNotEmpty()) {
            Text(
                ep.label + if (epLen.isNotEmpty()) "  ($epLen)" else "",
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(epPlot, style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
        } else {
            val body = when {
                info == null -> "Loading description..."
                info.failed -> "Could not load the description."
                info.plot.isEmpty() -> "No description available."
                else -> info.plot
            }
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 10,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            if (info != null && info.cast.isNotEmpty()) {
                Text("Cast: ${info.cast}", style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
