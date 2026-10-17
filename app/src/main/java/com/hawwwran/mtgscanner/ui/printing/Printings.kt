package com.hawwwran.mtgscanner.ui.printing

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hawwwran.mtgscanner.AppContainer
import com.hawwwran.mtgscanner.data.Localized
import com.hawwwran.mtgscanner.data.bestEffort
import com.hawwwran.mtgscanner.data.db.ScanEntity
import com.hawwwran.mtgscanner.data.methodEnum
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import com.hawwwran.mtgscanner.data.scryfall.ScryfallCard
import com.hawwwran.mtgscanner.data.scryfall.ScryfallClient
import com.hawwwran.mtgscanner.ui.inBackground
import com.hawwwran.mtgscanner.ui.rememberContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred

/** The card's paper printings, or why there are none to show. */
sealed interface PrintingList {
    data object Loading : PrintingList
    data class Loaded(val cards: List<ScryfallCard>, val complete: Boolean) : PrintingList
    data class Failed(val message: String) : PrintingList
}

/**
 * A printing the edition sheet starts from: a scan's, or one picked in the name search. [settled]:
 * read off the card or picked by hand, so tapping it again confirms nothing.
 */
data class CurrentPrinting(val scryfallId: String, val name: String, val setCode: String, val collectorNumber: String, val settled: Boolean)

val ScanEntity.currentPrinting: CurrentPrinting
    get() = CurrentPrinting(scryfallId, name, setCode, collectorNumber, methodEnum?.exactPrinting == true)

/**
 * The paper printings of [current]'s card, oldest first, from Scryfall. The list is English
 * printings; a scan's pick keeps its language (see [changePrinting]).
 */
suspend fun loadPrintings(scryfall: ScryfallClient, current: CurrentPrinting): PrintingList = try {
    // Reversible cards have no oracle id of their own; their face's name finds the card's.
    val oracleId = scryfall.cardById(current.scryfallId)?.oracleId
        ?: scryfall.cardByName(current.name.substringBefore(" // "), null)?.oracleId
    if (oracleId == null) {
        PrintingList.Failed("Card not found on Scryfall")
    } else {
        val printings = scryfall.printings(oracleId)
        // Too many to list them all (basic lands): the newest too, the likeliest in hand.
        val cards = if (printings.complete) printings.cards else printings.cards + newestOrNone(scryfall, oracleId)
        // Pages fetched one by one can repeat a printing if Scryfall's index shifts.
        PrintingList.Loaded(cards.distinctBy { it.id }.sortedBy { it.releasedAt.orEmpty() }, printings.complete)
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    // Deliberately wide: network, payload and lookup failures all just mean no list.
    PrintingList.Failed(e.message ?: e.javaClass.simpleName)
}

/** Best effort: without the newest printings the oldest ones still list. */
private suspend fun newestOrNone(scryfall: ScryfallClient, oracleId: String): List<ScryfallCard> = try {
    scryfall.newestPrintings(oracleId)
} catch (e: Exception) {
    if (!e.isIoOrDbFailure()) throw e
    emptyList()
}

/**
 * Saves [card] as [scan]'s printing in the background (leaving the screen mustn't drop a pick
 * halfway), shown in the scan's language when Scryfall has the printing in it: the language is
 * the physical card's, read off it. Another card's crop goes first: it was cut by looking for the
 * old card in the photo, which may be another card in view, and a screen showing the scan under
 * its new name mustn't find it meanwhile.
 */
fun AppContainer.changePrinting(context: Context, scan: ScanEntity, card: ScryfallCard): Deferred<Unit?> =
    inBackground(context, "Couldn't change the printing") {
        if (card.name != scan.name) crops.forget(scan.photoPath)
        scans.changePrinting(scan.id) { current -> scryfall.localized(card, current.lang) }
    }

/**
 * Sets the physical card's language in the background: shown in it, priced as the English
 * printing. A failed lookup changes nothing (and says so); a printing Scryfall doesn't know
 * changes only the language.
 */
fun AppContainer.changeLanguage(context: Context, scan: ScanEntity, lang: String): Deferred<Unit?> =
    inBackground(context, "Couldn't change the language") {
        scans.changeLanguage(scan.id, lang) { current ->
            scryfall.cardByCollector(current.setCode, current.collectorNumber, null)
                ?.takeIf { it.name == current.name }
                ?.let { scryfall.localized(it, lang) }
        }
    }

/**
 * [card] as a scan keeps it for a card in [lang] ([Localized]): the English printing's data, the
 * picture in [lang] when Scryfall has the printing in it. A failed lookup leaves [card] as it is.
 */
suspend fun ScryfallClient.localized(card: ScryfallCard, lang: String): Localized {
    // The same card: a set can number other cards alike in other languages.
    val english = if (card.lang == "en") {
        card
    } else {
        bestEffort { cardByCollector(card.set, card.collectorNumber, null) }?.takeIf { it.lang == "en" && it.name == card.name } ?: card
    }
    val shown = when (lang) {
        english.lang -> english
        card.lang -> card
        else -> bestEffort { cardByCollector(card.set, card.collectorNumber, lang) }?.takeIf { it.lang == lang && it.name == card.name }
    }
    return Localized(english, lang, (shown ?: english).normalImageUrl)
}

@Composable
fun PrintingRow(card: ScryfallCard, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (current) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AsyncImage(model = card.smallImageUrl, contentDescription = null, modifier = Modifier.width(48.dp).height(67.dp))
        Column(Modifier.weight(1f)) {
            Text("#${card.collectorNumber}", style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(card.releasedAt?.take(4), card.rarity, "promo".takeIf { card.promo }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * The set's symbol, tinted ([rarity] gives the card's rarity color, as printed); nothing while
 * it loads or when Scryfall doesn't know the set.
 */
@Composable
fun SetIcon(code: String, rarity: String?, size: Dp = 18.dp) {
    val container = rememberContainer()
    val url by produceState<String?>(null, code) {
        value = try {
            container.scryfall.setIcon(code)
        } catch (e: Exception) {
            if (!e.isIoOrDbFailure()) throw e
            null
        }
    }
    AsyncImage(
        model = url,
        contentDescription = null,
        colorFilter = ColorFilter.tint(rarity?.let(::rarityColor) ?: MaterialTheme.colorScheme.onSurface),
        modifier = Modifier.size(size),
    )
}

private fun rarityColor(rarity: String): Color = when (rarity) {
    "uncommon" -> Color(0xFF9FB4C2)
    "rare" -> Color(0xFFD4AF37)
    "mythic" -> Color(0xFFE8622A)
    else -> Color(0xFF8A8A8A)
}
