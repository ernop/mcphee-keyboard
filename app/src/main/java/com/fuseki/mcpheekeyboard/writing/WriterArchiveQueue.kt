package com.fuseki.mcpheekeyboard.writing

import com.fuseki.mcpheekeyboard.toldWhenNotStored
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs Writer's archive saves one at a time, in the order they are asked for, on [io] and in a
 * scope that outlives the activity, so a save asked for as Writer closes still finishes. Each save
 * reads its draft's entry id at its turn and records the id it saved, so two saves of a draft that
 * has no entry yet make one entry, not two.
 */
internal class WriterArchiveQueue(io: CoroutineDispatcher) {
    // One lane: saves run in the order they were queued, each to completion before the next.
    private val scope = CoroutineScope(SupervisorJob() + io.limitedParallelism(1))

    /**
     * Queues [write], which gets [entry]'s id as of its turn (null before the draft's first save)
     * and returns the id it saved, or null when it saved nothing. When the storage refuses the save, [tell]
     * gets the reason, on the queue's thread, and the answer is null too.
     */
    fun save(
        entry: WriterDraftSession.Entry,
        tell: (String) -> Unit,
        write: (existingId: Long?) -> Long?,
    ): Deferred<Long?> {
        val result = CompletableDeferred<Long?>()
        scope.launch(toldWhenNotStored(tell)) {
            try {
                val saved = write(entry.id)
                if (saved != null) entry.id = saved
                result.complete(saved)
            } finally {
                result.complete(null)
            }
        }
        return result
    }

    companion object {
        /** The process's queue; the keyboard service keeps the process running after Writer closes. */
        val process = WriterArchiveQueue(Dispatchers.IO)
    }
}
