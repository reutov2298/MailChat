package ru.mailchat.ut.adapters.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/**
 * Serializes decoded acoustic packet handling on a coroutine independent from
 * AudioRecord's receive loop. A handler may pause/restart AudioRecord for TX
 * without cancelling the coroutine that is sending its protocol response.
 */
internal class AcousticPacketDispatchQueue<T>(
    scope: CoroutineScope,
    private val onFailure: (Throwable) -> Unit,
    private val handler: suspend (T) -> Unit
) {
    private val queue = Channel<T>(Channel.UNLIMITED)
    private val worker: Job = scope.launch {
        for (item in queue) {
            try {
                handler(item)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onFailure(error)
            }
        }
    }

    fun offer(item: T): Boolean = queue.trySend(item).isSuccess

    suspend fun shutdown() {
        queue.close()
        worker.cancelAndJoin()
    }
}
