package com.hawwwran.mtgscanner.recognition

import com.hawwwran.mtgscanner.vision.VisualHit
import com.hawwwran.mtgscanner.vision.VisualMatcher

/** A printing by its card name and Scryfall id. */
data class CardRef(val name: String, val id: String)

/**
 * Why a card is offered: [chosen] it is the scan's card, [setLine] the bottom line names it,
 * [title] its name was read as a title (1.0 exact, else the fuzzy score), [picture] the bits
 * between the photo's card and this card's nearest printing, [pictureLeads] the picture alone
 * would identify it (what image-only recognition accepts).
 */
data class Support(
    val chosen: Boolean = false,
    val setLine: Boolean = false,
    val title: Double? = null,
    val picture: Int? = null,
    val pictureLeads: Boolean = false,
)

/** A card to offer and its printings to offer (Scryfall ids, first = the one shown); none = not in the image database, Scryfall's default then. */
data class Alternative(val name: String, val printingIds: List<String>, val support: Support)

/**
 * The cards a photo may show, likeliest first, for the user to pick from when recognition may
 * be wrong (docs/plans/likely-cards.md): the same evidence recognition decides from, ranked by
 * how much of it agrees.
 */
object Alternatives {

    /**
     * [chosen]: the scan's printing; [setLine]: the printing the bottom line names; [titles]:
     * card names read as titles; [nearest]: the picture's nearest card names; [printings]: per
     * card name, its printings nearest the picture first.
     */
    fun of(
        chosen: CardRef?,
        setLine: CardRef?,
        titles: List<NameMatch>,
        nearest: List<VisualHit>,
        printings: Map<String, List<VisualHit>>,
    ): List<Alternative> {
        val names = LinkedHashSet<String>()
        chosen?.let { names += it.name }
        setLine?.let { names += it.name }
        titles.forEach { names += it.name }
        nearest.filter { it.distance <= PICTURE_CAP }.forEach { names += it.name }
        val top = nearest.firstOrNull()
        val margin = if (nearest.size >= 2) nearest[1].distance - nearest[0].distance else 0
        val leader = top?.takeIf { it.distance <= VisualMatcher.MAX_DISTANCE && margin >= VisualMatcher.MIN_NAME_MARGIN }?.name
        return names.map { name ->
            val pictured = printings[name].orEmpty()
            val best = pictured.firstOrNull()?.distance
            val support = Support(
                chosen = chosen?.name == name,
                setLine = setLine?.name == name,
                title = titles.filter { it.name == name }.maxOfOrNull { it.score },
                picture = best,
                pictureLeads = name == leader,
            )
            val read = listOfNotNull(chosen?.takeIf { it.name == name }?.id, setLine?.takeIf { it.name == name }?.id)
            val close = if (best == null) emptyList() else pictured.filter { it.distance <= best + PRINTING_SLACK }.map { it.scryfallId }
            Alternative(name, (read + close).distinct().take(MAX_PRINTINGS), support)
        }.sortedWith(likeliestFirst).take(MAX_CARDS)
    }

    private val likeliestFirst: Comparator<Alternative> = compareBy<Alternative>(
        { step(it.support) },
        // Titles alone: an exact read before a fuzzy one, whatever the picture says.
        { if (step(it.support) == TITLE_STEP) -(it.support.title ?: 0.0) else 0.0 },
        { it.support.picture ?: Int.MAX_VALUE },
        { -(it.support.title ?: 0.0) },
    )

    private fun step(s: Support): Int = when {
        s.chosen -> 0
        (s.setLine || s.title != null) && s.picture != null && s.picture <= VisualMatcher.MAX_DISTANCE -> 1
        s.pictureLeads -> 2
        s.setLine -> 3
        s.title != null -> TITLE_STEP
        else -> 5
    }

    private const val TITLE_STEP = 4

    /**
     * Picture-only names further than this are noise: images without a card came within
     * 141-200 bits of some card (VisualMatcher's calibration).
     */
    const val PICTURE_CAP = 200

    /**
     * Printings of a card offered beside its nearest one: same-art reprints are 0-9 bits apart,
     * the same art in another frame 30+, new art 100+ (VisualIndex.TIE_SLACK's measurements).
     * Also for a card the picture barely places or not at all: the order then means little,
     * but a card has few printings, and offering them beats guessing one (device run
     * 2026-10-16: tighter slacks there lost the right printing of 3 of 37 photos).
     */
    const val PRINTING_SLACK = 50

    const val MAX_PRINTINGS = 6
    const val MAX_CARDS = 8
}
