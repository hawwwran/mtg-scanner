package com.hawwwran.mtgscanner.data

import android.database.CursorWindowAllocationException
import android.database.sqlite.SQLiteException
import android.util.Log
import kotlinx.serialization.SerializationException
import java.io.IOException

/** A failure the app expects and reports (network, a Scryfall payload, the database); others are bugs. */
fun Throwable.isIoOrDbFailure(): Boolean = this is IOException || this is SerializationException || this is SQLiteException

/**
 * [block], or null when it failed as such work can, logged under [tag] as [what]: for work that is
 * best effort (the price history: it mustn't crash the app, fail a committed import or lose a
 * card). The database, a cursor window not allocated, a file that isn't what it should be; a bug
 * (any other exception) still crashes.
 */
inline fun <T> quietly(tag: String, what: String, block: () -> T): T? = try {
    block()
} catch (e: SQLiteException) {
    Log.w(tag, what, e)
    null
} catch (e: CursorWindowAllocationException) {
    Log.w(tag, what, e)
    null
} catch (e: SerializationException) {
    Log.w(tag, what, e)
    null
}

/** Best effort: an expected failure ([isIoOrDbFailure]) is a lookup that found nothing. */
suspend fun <T> bestEffort(block: suspend () -> T?): T? = try {
    block()
} catch (e: Exception) {
    if (!e.isIoOrDbFailure()) throw e
    null
}
