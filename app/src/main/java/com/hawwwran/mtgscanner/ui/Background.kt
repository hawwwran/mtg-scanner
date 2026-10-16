package com.hawwwran.mtgscanner.ui

import android.content.Context
import android.widget.Toast
import com.hawwwran.mtgscanner.AppContainer
import com.hawwwran.mtgscanner.data.isIoOrDbFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs [block] on the app's scope, so leaving the screen that asked doesn't cut it off. A
 * network or database failure shows "[failure]: <message>" and gives null; a screen still
 * there can await the result.
 */
fun <T> AppContainer.inBackground(context: Context, failure: String, block: suspend () -> T): Deferred<T?> {
    val appContext = context.applicationContext
    val result = CompletableDeferred<T?>()
    // launch, not async: a bug (any other exception) must crash, not wait in a Deferred nobody reads.
    appScope.launch {
        try {
            result.complete(block())
        } catch (e: Exception) {
            if (!e.isIoOrDbFailure()) {
                result.completeExceptionally(e)
                throw e
            }
            result.complete(null)
            withContext(Dispatchers.Main) { Toast.makeText(appContext, "$failure: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }
    return result
}

/** [block] on the main thread once the result is in, on the app's scope; a failure (null) already said so. */
fun <T : Any> Deferred<T?>.then(container: AppContainer, block: (T) -> Unit) {
    container.appScope.launch(Dispatchers.Main) { await()?.let(block) }
}

fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
