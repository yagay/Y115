package github.zerorooot.nap511.y115

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MagnetParseSlotsTest {
    @Test fun newItemsFillIdleSlotsBeforeTheFirstItemFinishes() = runBlocking {
        withTimeout(5_000L) {
            val pending = ArrayDeque(listOf(1))
            val changes = MutableStateFlow(0L)
            val started = Channel<Int>(Channel.UNLIMITED)
            val finish = List(4) { CompletableDeferred<Unit>() }
            val worker = launch {
                refillMagnetParseSlots(
                    queueChanges = changes,
                    capacity = { 3 },
                    claim = { free -> List(minOf(free, pending.size)) { pending.removeFirst() } },
                    parse = { item ->
                        started.send(item)
                        finish[item - 1].await()
                    },
                )
            }

            assertEquals(1, started.receive())
            pending.addAll(listOf(2, 3, 4))
            changes.value++
            assertEquals(2, started.receive())
            assertEquals(3, started.receive())
            assertTrue(started.tryReceive().isFailure)

            finish[1].complete(Unit)
            assertEquals(4, started.receive())
            assertFalse(finish[0].isCompleted)
            finish.forEach { it.complete(Unit) }
            worker.join()
        }
    }
}
