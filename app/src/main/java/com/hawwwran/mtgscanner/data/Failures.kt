package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteException
import kotlinx.serialization.SerializationException
import java.io.IOException

/** A failure the app expects and reports (network, a Scryfall payload, the database); others are bugs. */
fun Throwable.isIoOrDbFailure(): Boolean = this is IOException || this is SerializationException || this is SQLiteException

/** Best effort: an expected failure ([isIoOrDbFailure]) is a lookup that found nothing. */
suspend fun <T> bestEffort(block: suspend () -> T?): T? = try {
    block()
} catch (e: Exception) {
    if (!e.isIoOrDbFailure()) throw e
    null
}
