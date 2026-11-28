package com.hawwwran.mtgscanner.ui.history

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.ValueChart
import com.hawwwran.mtgscanner.data.ValueGroup
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.decks.LeaveWhenDeckGone
import com.hawwwran.mtgscanner.ui.decks.deckName
import com.hawwwran.mtgscanner.ui.decks.rememberDeck
import com.hawwwran.mtgscanner.ui.rememberContainer
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

/** The value of a deck's or a binder's cards over time ([deckId] null = Unsorted). */
@Composable
fun DeckValueScreen(deckId: Long?, onBack: () -> Unit) {
    val container = rememberContainer()
    val flow = remember(deckId) { container.priceHistory.observeDeckValue(deckId, container.decks.observeCards(), container.pricing) }
    val chart by flow.collectAsStateWithLifecycle(initialValue = null)
    val deck = rememberDeck(deckId)
    LeaveWhenDeckGone(deckId, onBack)
    // Unsorted has no row; a deck's name shows once read.
    val name = if (deckId == null) deckName(null) else deck?.name
    ValueScreen(name?.let { "Value of $it" } ?: "Value history", chart, onBack)
}

/** The collection's value over time: the decks, the binders, Unsorted and all of them. */
@Composable
fun CollectionValueScreen(onBack: () -> Unit) {
    val container = rememberContainer()
    val flow = remember { container.priceHistory.observeCollectionValue(container.decks.observeAll(), container.decks.observeCards(), container.pricing) }
    val chart by flow.collectAsStateWithLifecycle(initialValue = null)
    ValueScreen("Collection value", chart, onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ValueScreen(title: String, chart: ValueChart?, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        // Null until the first read, so the empty state doesn't flash.
        val c = chart ?: return@Scaffold
        if (c.days.isEmpty()) {
            val empty = when {
                c.unreadable -> "The price history couldn't be read"
                c.leftOut > 0 -> "${count(c.leftOut, "card")} here, all left out of the total"
                else -> "No cards here yet"
            }
            Text(empty, modifier = Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        val dark = isSystemInDarkTheme()
        val ink = MaterialTheme.colorScheme.onSurface
        val primary = MaterialTheme.colorScheme.primary
        val lines = remember(c, dark, ink, primary) {
            c.series.map { s -> ChartLine(s.group.label, colorOf(s.group, dark, ink, primary), s.values) }
        }
        val changes = remember(c) { changes(c) }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                LineChart(c.days, lines, c.pricing, Modifier.fillMaxWidth().padding(16.dp))
                Text(
                    "Each card counts from the day it was added (a binder pocket's copies from its first), at the price " +
                        "the app knew then; before its first known price, that one stands in. Prices are kept whenever the app gets them: adding cards, refreshing. " +
                        "Converted at today's rates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Text(
                    "Changes",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
                )
                HorizontalDivider()
            }
            items(changes) { day ->
                ChangeRow(c, day)
                HorizontalDivider()
            }
        }
    }
}

/** A day the values changed on: the sum first (the only value of a deck's chart), the lines under it. */
@Composable
private fun ChangeRow(chart: ValueChart, day: Int) {
    val total = chart.series.last()
    val parts = chart.series.dropLast(1)
    val date = remember(chart, day) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(chart.days[day])) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row {
            Text(date, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(chart.pricing.format(total.values[day]), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        val previous = total.values.getOrNull(day - 1)
        val delta = previous?.let { total.values[day] - it }
        val detail = listOfNotNull(
            delta?.let { (if (it >= 0) "+" else "−") + chart.pricing.format(abs(it)) },
            parts.takeIf { it.isNotEmpty() }?.joinToString(" · ") { "${it.group.label} ${chart.pricing.format(it.values[day])}" },
        )
        if (detail.isNotEmpty()) {
            Text(detail.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The days (indices, newest first) a line's value differs from the day before, the first day
 * too: a run of days nothing was learned on would be a list of the same numbers.
 */
private fun changes(chart: ValueChart): List<Int> =
    chart.days.indices.filter { i -> i == 0 || chart.series.any { s -> abs(s.values[i] - s.values[i - 1]) >= 0.005 } }.reversed()

/**
 * The collection's parts in three categorical hues, stepped for the light and the dark surface
 * (checked as a set for color vision deficiencies; the legend names them too), their sum in the
 * text's [ink]; a deck's one line in the theme's [primary].
 */
private fun colorOf(group: ValueGroup, dark: Boolean, ink: Color, primary: Color): Color = when (group) {
    ValueGroup.DECKS -> if (dark) Color(0xFF338CED) else Color(0xFF257DE0)
    ValueGroup.BINDERS -> if (dark) Color(0xFFE76624) else Color(0xFFF47230)
    ValueGroup.UNSORTED -> if (dark) Color(0xFF00A888) else Color(0xFF00B894)
    ValueGroup.ALL -> ink
    ValueGroup.DECK -> primary
}
