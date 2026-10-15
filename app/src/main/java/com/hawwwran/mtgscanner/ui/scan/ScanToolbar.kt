package com.hawwwran.mtgscanner.ui.scan

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.data.Finish
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.ui.formatEur
import com.hawwwran.mtgscanner.ui.formatPriceAge
import com.hawwwran.mtgscanner.ui.formatUsd
import com.hawwwran.mtgscanner.ui.printing.SetIcon
import com.hawwwran.mtgscanner.ui.rememberNow

/**
 * What the last scan added, each part a quick edit (the user's design): the image opens the scan
 * vs original view, the edition chip picks another printing, the finish chip steps to the
 * printing's next finish, the trash deletes a false match. The name does nothing.
 */
@Composable
fun ScanToolbar(
    scan: ScanEntity,
    onImage: () -> Unit,
    onEdition: () -> Unit,
    onFinish: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val finish = scan.finish
    val options = scan.finishOptions
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AsyncImage(
            model = scan.imageUrl,
            contentDescription = "Compare with your scan",
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(56.dp, 78.dp).clip(RoundedCornerShape(4.dp)).clickable(onClick = onImage),
        )
        Column(Modifier.weight(1f)) {
            Text(scan.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(
                    onClick = onEdition,
                    label = { Text("${scan.setCode.uppercase()} #${scan.collectorNumber}", maxLines = 1) },
                    leadingIcon = { SetIcon(scan.setCode, scan.rarity) },
                )
                FilterChip(
                    selected = finish != Finish.NONFOIL,
                    onClick = onFinish,
                    enabled = options.size > 1,
                    label = { Text(finish.label.replaceFirstChar { it.uppercase() }) },
                )
            }
            val now by rememberNow()
            val price = scan.priceEurOwned?.let(::formatEur) ?: scan.priceUsdOwned?.let(::formatUsd)
            val method = scan.methodEnum
            // The old banner's warning stays: a printing the text didn't pin down is worth a look.
            val note = when {
                method?.exactPrinting == true -> null
                method?.byPicture == true -> "printing by picture"
                else -> "printing unverified"
            }
            Text(
                listOfNotNull(price?.let { "$it · ${formatPriceAge(scan.pricesAt, now)}" } ?: "no price", note).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Delete this scan") }
    }
}
