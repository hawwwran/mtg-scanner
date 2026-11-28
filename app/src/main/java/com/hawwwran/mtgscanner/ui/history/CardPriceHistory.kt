package com.hawwwran.mtgscanner.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hawwwran.mtgscanner.data.PriceLookup
import com.hawwwran.mtgscanner.data.pricePoint
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.ui.count
import com.hawwwran.mtgscanner.ui.rememberContainer
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.map

/**
 * The card's price over time as the app got it, one copy in its finish and the chosen currency:
 * its printing's history, so every scan of the printing shows the same.
 */
@Composable
fun CardPriceHistory(scan: ScanEntity) {
    val container = rememberContainer()
    val id = scan.scryfallId
    // With the printing it is of: after "Change printing" the last one's stays until the new one is read.
    val flow = remember(id) { container.priceHistory.observe(id).map { id to it } }
    val read by flow.collectAsStateWithLifecycle(initialValue = null)
    val pricing by container.pricing.collectAsStateWithLifecycle()
    val finish = scan.finish
    val history = read?.takeIf { it.first == id } ?: return
    val line = remember(history, finish, pricing) { PriceLookup(history.second.orEmpty(), pricing).line(id, finish) }
    val (times, values) = remember(line, scan, pricing) {
        line.endingOn(scan.pricePoint()?.at, pricing.of(scan)).let { it.times.toList() to it.values.toList() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Price history", style = MaterialTheme.typography.titleSmall)
        if (history.second == null) {
            Text("The price history couldn't be read", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (times.isEmpty()) {
            if (history.second != null) {
                Text("No price known yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        val primary = MaterialTheme.colorScheme.primary
        val lines = remember(values, finish, primary) { listOf(ChartLine(finish.label, primary, values)) }
        LineChart(times, lines, pricing, Modifier.fillMaxWidth(), marked = true)
        val since = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(times.first()))
        Text(
            "${count(times.size, "price")} known since $since" +
                if (times.size > 1) " · low ${pricing.format(values.min())} · high ${pricing.format(values.max())}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
