package com.chmouel.liseur.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A writer that started before an account switch must not commit after it. */
class AccountWriteGateTest {

    @Test
    fun `a switch makes an earlier epoch stale even for the same account`() = runBlocking {
        val gate = AccountWriteGate()
        val before = gate.epoch()
        val first = gate.writing(before) { "first" }
        assertEquals("first", first)

        // Signing out and back into the same account is still a switch: the
        // id is unchanged, the generation is not.
        gate.switching { Unit }

        assertNull(gate.writing(before) { "stale" })
        assertEquals("fresh", gate.writing(gate.epoch()) { "fresh" })
    }

    @Test
    fun `a switch waits for a commit already inside the gate`() = runBlocking {
        val gate = AccountWriteGate()
        val epoch = gate.epoch()
        val order = mutableListOf<String>()
        gate.writing(epoch) {
            order += "commit-start"
            order += "commit-end"
        }
        gate.switching {
            order += "switch"
        }
        assertEquals(listOf("commit-start", "commit-end", "switch"), order)
    }
}
