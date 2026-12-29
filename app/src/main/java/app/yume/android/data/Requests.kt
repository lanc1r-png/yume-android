package app.yume.android.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal fun retryMillis(header: String?, now: Long, fallback: Long): Long {
    val text = header?.trim() ?: return fallback
    text.toLongOrNull()?.takeIf { it >= 0 }?.let {
        return it.coerceAtMost(Long.MAX_VALUE / 1000) * 1000
    }
    return runCatching {
        (ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now)
            .coerceAtLeast(0)
    }.getOrDefault(fallback)
}

internal class Requests {
    private val all = Semaphore(4)
    private val background = Semaphore(2)
    private class Flight(val task: Deferred<String>, var readers: Int = 0)
    private val flights = mutableMapOf<Any, Flight>()

    suspend fun run(scope: CoroutineScope, key: Any?, work: suspend () -> String): String {
        val id = key ?: Any() // mutations are never coalesced
        val flight = synchronized(flights) {
            flights.getOrPut(id) {
                Flight(scope.async(start = CoroutineStart.LAZY) {
                    // Run the retry loop outside the transport permits.
                    work()
                })
            }.also { it.readers++ }
        }
        try {
            return flight.task.await()
        } finally {
            synchronized(flights) {
                if (--flight.readers == 0) {
                    flights.remove(id)
                    flight.task.cancel()
                }
            }
        }
    }

    suspend fun attempt(low: Boolean, block: suspend () -> String): String =
        if (low) background.withPermit { all.withPermit { block() } }
        else all.withPermit { block() }
}
