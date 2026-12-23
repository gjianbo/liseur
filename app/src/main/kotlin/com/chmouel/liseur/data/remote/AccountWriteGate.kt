package com.chmouel.liseur.data.remote

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one door account switches and account-scoped commits go through.
 *
 * Network reads, downloads and parsing stay outside it. A writer captures
 * [epoch] before its request and only commits through [writing] with that
 * same epoch: an account switch ([switching]) takes the mutex, bumps the
 * epoch on both sides of the change, and therefore either finishes before
 * the commit or makes the old writer's answer stale. The epoch, not the
 * account id, is what also catches signing out and back into the same
 * account — its id is unchanged, but its generation is not.
 */
class AccountWriteGate {
    private val mutex = Mutex()
    private val generation = AtomicLong(0)

    fun epoch(): Long = generation.get()

    suspend fun <T> switching(block: suspend () -> T): T = mutex.withLock {
        generation.incrementAndGet()
        try {
            block()
        } finally {
            generation.incrementAndGet()
        }
    }

    /** Runs [block] only if no switch happened since [epoch] was read; null means stale. */
    suspend fun <T> writing(epoch: Long, block: suspend () -> T): T? = mutex.withLock {
        if (generation.get() == epoch) block() else null
    }
}
