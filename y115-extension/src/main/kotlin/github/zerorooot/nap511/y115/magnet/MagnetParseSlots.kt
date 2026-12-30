package github.zerorooot.nap511.y115

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Refill idle slots on queue changes or completion, without ending a round while work is active. */
suspend fun <T> refillMagnetParseSlots(
    queueChanges: StateFlow<Long>,
    capacity: suspend () -> Int,
    claim: (Int) -> List<T>,
    parse: suspend (T) -> Unit,
) = coroutineScope {
    val wakeups = Channel<Unit>(Channel.CONFLATED)
    val observer = launch { queueChanges.collect { wakeups.trySend(Unit) } }
    val running = mutableListOf<Job>()
    try {
        while (true) {
            running.removeAll { it.isCompleted }
            val limit = capacity()
            if (limit == 0) break
            val free = limit - running.size
            if (free > 0) {
                for (item in claim(free)) {
                    val job = launch(start = CoroutineStart.UNDISPATCHED) { parse(item) }
                    running.add(job)
                    job.invokeOnCompletion { wakeups.trySend(Unit) }
                }
            }
            if (running.isEmpty()) break
            wakeups.receive()
        }
    } finally {
        observer.cancel()
        wakeups.close()
    }
}
