package com.hawwwran.mtgscanner.data

import android.database.sqlite.SQLiteException
import kotlinx.serialization.SerializationException
import java.io.IOException

/** A failure the app expects and reports (network, a Scryfall payload, the database); others are bugs. */
fun Throwable.isIoOrDbFailure(): Boolean = this is IOException || this is SerializationException || this is SQLiteException
