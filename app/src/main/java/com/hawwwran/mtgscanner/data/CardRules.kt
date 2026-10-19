package com.hawwwran.mtgscanner.data

/** A card's standing in a format, as Scryfall gives it; [letter] stands for it in the card database. */
enum class Legality(val letter: Char) {
    LEGAL('l'),
    NOT_LEGAL('n'),
    BANNED('b'),
    RESTRICTED('r'),
    ;

    companion object {
        /** The card database's letter (tools/carddb/build_db.py). */
        fun ofLetter(letter: Char): Legality = entries.firstOrNull { it.letter == letter } ?: NOT_LEGAL

        /** Scryfall's word ("legal", "not_legal", "banned", "restricted"). */
        fun ofScryfall(value: String): Legality = when (value) {
            "legal" -> LEGAL
            "banned" -> BANNED
            "restricted" -> RESTRICTED
            else -> NOT_LEGAL
        }

        /** The database's letters, one per format in [formats]' order, back into a map. */
        fun fromLetters(formats: List<String>, letters: String): Map<String, Legality> =
            formats.zip(letters.asIterable()).associate { (format, letter) -> format to ofLetter(letter) }
    }
}

/** How a format builds a deck: 60 cards and a sideboard, or a command zone with its own rules. */
enum class Style { CONSTRUCTED, COMMANDER, BRAWL, PAUPER_COMMANDER, OATHBREAKER }

/**
 * The formats a deck can be checked against (`docs/plans/legality.md`); [key] is Scryfall's.
 * [deckSize]: a constructed deck's least main deck, a command zone format's exact size with it.
 */
enum class Format(val key: String, val title: String, val style: Style = Style.CONSTRUCTED, val deckSize: Int = 60) {
    STANDARD("standard", "Standard"),
    PIONEER("pioneer", "Pioneer"),
    MODERN("modern", "Modern"),
    LEGACY("legacy", "Legacy"),
    VINTAGE("vintage", "Vintage"),
    PAUPER("pauper", "Pauper"),
    PREMODERN("premodern", "Premodern"),
    COMMANDER("commander", "Commander", Style.COMMANDER, 100),

    /** Its cards banned only as a commander are Scryfall's "restricted" ones. */
    DUEL("duel", "Duel Commander", Style.COMMANDER, 100),

    /** Commander with the Premodern card pool. */
    PREDH("predh", "PreDH", Style.COMMANDER, 100),
    PAUPER_COMMANDER("paupercommander", "Pauper Commander", Style.PAUPER_COMMANDER, 100),
    STANDARD_BRAWL("standardbrawl", "Standard Brawl", Style.BRAWL, 60),
    OATHBREAKER("oathbreaker", "Oathbreaker", Style.OATHBREAKER, 60),
    ;

    /** A command zone instead of a sideboard. */
    val commander: Boolean get() = style != Style.CONSTRUCTED

    companion object {
        fun of(key: String?): Format? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Who a commander may share the command zone with, from its rules text: plain Partner, Partner
 * with one named card, Partner—<group> within the group, Choose a Background, Doctor's companion.
 */
sealed interface Pairing {
    data object Partner : Pairing

    data class PartnerWith(val name: String) : Pairing

    data class PartnerGroup(val group: String) : Pairing

    data object ChoosesBackground : Pairing

    data object DoctorsCompanion : Pairing
}

/**
 * What deck rules need to know about one card, read from Scryfall's fields as they are: the
 * bundled card database's `cards` table and the API's card objects carry the same, so both go
 * through here. [typeLine] and [oracleText] join a double-faced card's faces with " // " and
 * "\n//\n"; the front face decides what the card is. [printedCommon] / [printedUncommon]: a paper
 * printing at that rarity (the card database's, for Pauper Commander; the user counts paper
 * printings only); null when not known (a card the database doesn't have).
 */
class CardRules(
    val name: String,
    private val legalities: Map<String, Legality>,
    typeLine: String,
    oracleText: String,
    val printedCommon: Boolean? = null,
    val printedUncommon: Boolean? = null,
) {
    fun legality(format: Format): Legality = legalities[format.key] ?: Legality.NOT_LEGAL

    private val front = typeLine.substringBefore(" // ")
    private val types = front.substringBefore(" — ").split(' ')
    private val subtypes = front.substringAfter(" — ", "").split(' ').filter { it.isNotEmpty() }

    /** Basic lands (Snow-Covered and Wastes included) go in any number. */
    val isBasic: Boolean = "Basic" in types

    /**
     * How many of it a deck may hold whatever the format says ("A deck can have any number of
     * cards named ...": [Int.MAX_VALUE]); null when the format's own limit applies.
     */
    val deckLimit: Int? = DECK_LIMIT.find(oracleText)?.groupValues?.get(1)?.let { amount ->
        if (amount == "any number of") Int.MAX_VALUE else NUMBERS[amount.removePrefix("up to ")]
    }

    val legendary = "Legendary" in types

    val isCreature: Boolean = "Creature" in types

    val isPlaneswalker: Boolean = "Planeswalker" in types

    /** An instant or a sorcery: what an oathbreaker's signature spell is. */
    val isSpell: Boolean = "Instant" in types || "Sorcery" in types

    val isBackground: Boolean = legendary && "Enchantment" in types && "Background" in subtypes

    /** A Time Lord Doctor and nothing else: the one a Doctor's companion may join. */
    val isTheDoctor: Boolean = legendary && isCreature && subtypes == listOf("Time", "Lord", "Doctor")

    /** A legendary creature, or a card whose text allows it (some planeswalkers, a spell commander). */
    val canBeCommander: Boolean = (legendary && isCreature) || "can be your commander" in oracleText

    val pairing: Pairing? = oracleText.lineSequence().firstNotNullOfOrNull(::pairingOf)

    private fun pairingOf(line: String): Pairing? {
        // The reminder text in brackets isn't part of the ability's name.
        val ability = line.substringBefore(" (").trim()
        return when {
            ability == "Partner" -> Pairing.Partner
            ability.startsWith("Partner with ") -> Pairing.PartnerWith(ability.removePrefix("Partner with "))
            ability.startsWith("Partner—") -> Pairing.PartnerGroup(ability.removePrefix("Partner—"))
            ability.equals("Choose a Background", ignoreCase = true) -> Pairing.ChoosesBackground
            ability == "Doctor's companion" -> Pairing.DoctorsCompanion
            else -> null
        }
    }

    /** Whether this card and [other] may be a deck's two commanders, as far as their texts go. */
    fun pairsWith(other: CardRules): Boolean {
        val mine = pairing
        val theirs = other.pairing
        return when {
            mine == Pairing.Partner && theirs == Pairing.Partner -> true
            mine is Pairing.PartnerWith && theirs is Pairing.PartnerWith -> mine.name == other.name && theirs.name == name
            mine is Pairing.PartnerGroup && theirs is Pairing.PartnerGroup -> mine.group == theirs.group
            mine == Pairing.ChoosesBackground -> other.isBackground
            theirs == Pairing.ChoosesBackground -> isBackground
            mine == Pairing.DoctorsCompanion -> other.isTheDoctor
            theirs == Pairing.DoctorsCompanion -> isTheDoctor
            else -> false
        }
    }

    private companion object {
        val DECK_LIMIT = Regex("""A deck can have (any number of|up to \w+|only one) cards? named""")
        val NUMBERS = mapOf(
            "only one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        )
    }
}
