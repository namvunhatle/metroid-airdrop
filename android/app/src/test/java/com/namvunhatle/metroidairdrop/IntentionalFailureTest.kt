package com.namvunhatle.metroidairdrop

import org.junit.Assert.assertTrue
import org.junit.Test

/** Temporary: proves the CI test step fails the job. Removed before the final run. */
class IntentionalFailureTest {
    @Test
    fun intentionalFailure() {
        assertTrue("deliberate failure for the CI proof", false)
    }
}
