package com.weathersync.utils.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Interactive planning can preempt Home. The store still owns the single native engine lock. */
internal class InferencePriority {
    private class PlanningStarted : CancellationException("Interactive planning started")
    private val monitor = Any()
    private var planners = 0
    private var planningFinished = CompletableDeferred(Unit)
    private val homeAttempts = mutableSetOf<Job>()

    suspend fun <T> plan(block: suspend () -> T): T {
        val preempt = synchronized(monitor) {
            if (planners++ == 0) planningFinished = CompletableDeferred()
            homeAttempts.toList()
        }
        try {
            preempt.forEach { it.cancel(PlanningStarted()) }
            return block()
        } finally {
            synchronized(monitor) { if (--planners == 0) planningFinished.complete(Unit) }
        }
    }

    suspend fun <T> home(block: suspend () -> T): T {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return coroutineScope {
                    val attempt = async(start = CoroutineStart.LAZY) { block() }
                    val wait = synchronized(monitor) {
                        if (planners > 0) planningFinished else {
                            homeAttempts.add(attempt)
                            null
                        }
                    }
                    try {
                        if (wait != null) {
                            attempt.cancel()
                            wait.await()
                            throw PlanningStarted()
                        }
                        attempt.await()
                    } finally {
                        synchronized(monitor) { homeAttempts.remove(attempt) }
                    }
                }
            } catch (_: PlanningStarted) {
                currentCoroutineContext().ensureActive()
            }
        }
    }
}
