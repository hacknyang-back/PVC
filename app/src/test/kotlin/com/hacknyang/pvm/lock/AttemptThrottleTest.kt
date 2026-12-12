package com.hacknyang.pvm.lock

import com.hacknyang.pvm.lock.AttemptThrottle.Gate
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** LOCK: waiting after wrong vault passwords and the record of failures (ADR-017). */
class AttemptThrottleTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val t0 = 1_800_000_000_000L

    private fun failures(count: Int, at: Long = t0): LockState =
        (1..count).fold(LockState.EMPTY) { state, _ -> AttemptThrottle.begin(state, at) }

    @Test
    fun firstFourWrongAttemptsCostNoWaitThenTheWaitGrowsAndIsCapped() {
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L), (0..4).map(AttemptThrottle::waitAfter))
        assertEquals(30_000L, AttemptThrottle.waitAfter(5))
        assertEquals(60_000L, AttemptThrottle.waitAfter(6))
        assertEquals(300_000L, AttemptThrottle.waitAfter(7))
        assertEquals(900_000L, AttemptThrottle.waitAfter(8))
        assertEquals(3_600_000L, AttemptThrottle.waitAfter(9))
        assertEquals(3_600_000L, AttemptThrottle.waitAfter(10_000))
        assertEquals(3_600_000L, AttemptThrottle.waitAfter(Int.MAX_VALUE))
        assertEquals(AttemptThrottle.MAX_WAIT_MS, AttemptThrottle.waitAfter(Int.MAX_VALUE))
    }

    @Test
    fun gateOpensOnlyAfterTheWait() {
        assertIs<Gate.Open>(AttemptThrottle.gate(failures(4), t0))
        val five = failures(5)
        assertEquals(Gate.Wait(30_000, five), AttemptThrottle.gate(five, t0))
        assertEquals(Gate.Wait(1, five), AttemptThrottle.gate(five, t0 + 29_999))
        assertIs<Gate.Open>(AttemptThrottle.gate(five, t0 + 30_000))
    }

    @Test
    fun settingTheClockBackRestartsTheWait() {
        val nine = failures(9)
        val back = t0 - 86_400_000
        val gate = AttemptThrottle.gate(nine, back)
        assertEquals(Gate.Wait(3_600_000, nine.copy(waitFromMs = back)), gate)
        // After the restarted state is saved, the full wait runs from the new time.
        val restarted = (gate as Gate.Wait).state
        assertEquals(Gate.Wait(1_800_000, restarted), AttemptThrottle.gate(restarted, back + 1_800_000))
        assertIs<Gate.Open>(AttemptThrottle.gate(restarted, back + 3_600_000))
    }

    @Test
    fun settingTheClockForwardSkipsTheWaitButNotTheCount() {
        // Known limit: a person who can change the phone's clock can skip a wait. The count stays,
        // so the next wrong attempt still costs the next, longer wait.
        val five = failures(5)
        assertIs<Gate.Open>(AttemptThrottle.gate(five, t0 + 86_400_000))
        assertEquals(60_000L, AttemptThrottle.waitAfter(AttemptThrottle.begin(five, t0 + 86_400_000).consecutiveFailures))
    }

    @Test
    fun anAttemptIsCountedBeforeItRunsSoKillingTheAppDoesNotMakeItFree() {
        val store = LockStateStore(folder.root)
        store.save(AttemptThrottle.begin(failures(4), t0))
        // The process dies here, before the password check finishes. A new process reads the record.
        val reread = LockStateStore(folder.root).load()
        assertEquals(5, reread.consecutiveFailures)
        assertIs<Gate.Wait>(AttemptThrottle.gate(reread, t0 + 1))
    }

    @Test
    fun successClearsTheWaitButKeepsWhatTheOwnerShouldSee() {
        val started = AttemptThrottle.begin(failures(6), t0 + 100_000)
        val ok = AttemptThrottle.succeeded(started)
        assertEquals(0, ok.consecutiveFailures)
        assertIs<Gate.Open>(AttemptThrottle.gate(ok, t0 + 100_001))
        assertEquals(6, ok.unreportedFailures)
        assertEquals(6, ok.recentFailuresMs.size)
        val seen = AttemptThrottle.acknowledge(ok)
        assertEquals(0, seen.unreportedFailures)
        assertEquals(6, seen.recentFailuresMs.size)
    }

    @Test
    fun anAttemptThatEndedForAnotherReasonIsNotCounted() {
        val before = failures(3, at = t0)
        val refunded = AttemptThrottle.refund(AttemptThrottle.begin(before, t0 + 5_000))
        assertEquals(before, refunded)
        assertEquals(LockState.EMPTY, AttemptThrottle.refund(LockState.EMPTY))
    }

    @Test
    fun openingByFingerprintOrCardClearsTheWaitOnly() {
        val state = AttemptThrottle.unlockedOtherwise(failures(7))
        assertEquals(0, state.consecutiveFailures)
        assertEquals(7, state.unreportedFailures)
    }

    @Test
    fun historyKeepsOnlyTheLatestTwentyAndCountersDoNotOverflow() {
        var state = LockState.EMPTY
        repeat(50) { state = AttemptThrottle.begin(state, t0 + it) }
        assertEquals(50, state.consecutiveFailures)
        assertEquals(LockState.MAX_RECENT, state.recentFailuresMs.size)
        assertEquals(t0 + 49, state.recentFailuresMs.last())
        val full = LockState(consecutiveFailures = Int.MAX_VALUE, unreportedFailures = Int.MAX_VALUE)
        val next = AttemptThrottle.begin(full, t0)
        assertEquals(Int.MAX_VALUE, next.consecutiveFailures)
        assertEquals(Int.MAX_VALUE, next.unreportedFailures)
    }

    @Test
    fun recordRoundTripsAndStrangeBytesReadAsNothing() {
        val state = AttemptThrottle.begin(failures(23), t0 + 9)
        assertEquals(state, LockStateCodec.decode(LockStateCodec.encode(state)))
        assertEquals(LockState.EMPTY, LockStateCodec.decode(LockStateCodec.encode(LockState.EMPTY)))
        val good = LockStateCodec.encode(state)
        assertNull(LockStateCodec.decode(ByteArray(0)))
        assertNull(LockStateCodec.decode(good.copyOf(good.size - 1)))
        assertNull(LockStateCodec.decode(good + 0))
        assertNull(LockStateCodec.decode(good.copyOf().also { it[0] = 'X'.code.toByte() }))
        // Negative counter.
        assertNull(LockStateCodec.decode(good.copyOf().also { it[8] = 0x80.toByte() }))
        // More history entries than allowed.
        assertNull(LockStateCodec.decode(good.copyOf().also { it[8 + 4 + 8 + 4] = 21 }))
    }

    @Test
    fun anUnreadableRecordNeverTouchesOtherFiles() {
        val vault = File(folder.root, "vault.pvmvault").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        File(folder.root, LockStateStore.FILE_NAME).writeBytes(byteArrayOf(9, 9, 9))
        val store = LockStateStore(folder.root)
        assertEquals(LockState.EMPTY, store.load())
        store.save(failures(2))
        assertEquals(2, store.load().consecutiveFailures)
        assertTrue(vault.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertEquals(setOf("vault.pvmvault", LockStateStore.FILE_NAME), folder.root.list()!!.toSet())
    }
}
