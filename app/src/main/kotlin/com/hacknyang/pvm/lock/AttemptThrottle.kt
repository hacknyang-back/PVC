package com.hacknyang.pvm.lock

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Record of wrong vault-password attempts. It lives in its own small file beside the vault and never
 * inside it (ADR-006), so it can be written while the vault is locked.
 *
 * It holds no secret. It is not authenticated: someone who can rewrite app-private files can reset
 * it, and that person can also call the device key directly. The wait is a brake on guessing through
 * the app's own screen, nothing more (ADR-017).
 */
data class LockState(
    /** Wrong attempts in a row. Any successful unlock resets it. */
    val consecutiveFailures: Int = 0,
    /** Wall-clock time the current wait is measured from. */
    val waitFromMs: Long = 0,
    /** Wrong attempts the owner has not been shown yet. Cleared by [AttemptThrottle.acknowledge]. */
    val unreportedFailures: Int = 0,
    /** Times of the most recent wrong attempts, oldest first, at most [MAX_RECENT]. */
    val recentFailuresMs: List<Long> = emptyList(),
) {
    companion object {
        const val MAX_RECENT = 20
        val EMPTY = LockState()
    }
}

/**
 * Waiting times after wrong vault passwords. Nothing is ever deleted because of failures, and the
 * recovery card and the fingerprint are not slowed down by this counter.
 */
object AttemptThrottle {
    /** This many wrong attempts in a row cost no waiting. */
    const val FREE_ATTEMPTS = 4

    private val WAITS_MS = longArrayOf(30_000, 60_000, 5 * 60_000, 15 * 60_000, 60 * 60_000)

    val MAX_WAIT_MS: Long = WAITS_MS.last()

    /** The wait that follows the given number of wrong attempts in a row. */
    fun waitAfter(consecutiveFailures: Int): Long =
        if (consecutiveFailures <= FREE_ATTEMPTS) 0 else WAITS_MS[minOf(consecutiveFailures - FREE_ATTEMPTS - 1, WAITS_MS.size - 1)]

    sealed interface Gate {
        data object Open : Gate

        /** Persist [state] before showing the countdown: it may carry a restarted wait. */
        data class Wait(val remainingMs: Long, val state: LockState) : Gate
    }

    /** May a password attempt start now? */
    fun gate(state: LockState, nowMs: Long): Gate {
        val wait = waitAfter(state.consecutiveFailures)
        if (wait == 0L) return Gate.Open
        // The clock was set back past the last failure: the wait starts again from now.
        if (nowMs < state.waitFromMs) return Gate.Wait(wait, state.copy(waitFromMs = nowMs))
        val remaining = state.waitFromMs + wait - nowMs
        return if (remaining <= 0) Gate.Open else Gate.Wait(remaining, state)
    }

    /**
     * Call and persist the result BEFORE the key derivation starts. The attempt is booked as wrong
     * in advance, so killing the app in the middle of an attempt does not make it free.
     */
    fun begin(state: LockState, nowMs: Long): LockState = state.copy(
        consecutiveFailures = if (state.consecutiveFailures == Int.MAX_VALUE) Int.MAX_VALUE else state.consecutiveFailures + 1,
        waitFromMs = nowMs,
        unreportedFailures = if (state.unreportedFailures == Int.MAX_VALUE) Int.MAX_VALUE else state.unreportedFailures + 1,
        recentFailuresMs = (state.recentFailuresMs + nowMs).takeLast(LockState.MAX_RECENT),
    )

    /** The attempt booked by [begin] opened the vault. */
    fun succeeded(state: LockState): LockState = refund(state).copy(consecutiveFailures = 0, waitFromMs = 0)

    /**
     * The attempt booked by [begin] ended for a reason other than a wrong password (missing device
     * key, damaged file): it does not count.
     */
    fun refund(state: LockState): LockState {
        if (state.consecutiveFailures == 0) return state
        val recent = state.recentFailuresMs.dropLast(1)
        return state.copy(
            consecutiveFailures = state.consecutiveFailures - 1,
            waitFromMs = recent.lastOrNull() ?: 0,
            unreportedFailures = maxOf(0, state.unreportedFailures - 1),
            recentFailuresMs = recent,
        )
    }

    /** The vault was opened another way (fingerprint, recovery card): the owner is here. */
    fun unlockedOtherwise(state: LockState): LockState = state.copy(consecutiveFailures = 0, waitFromMs = 0)

    /** The owner has seen "wrong password was entered N times". The history list stays. */
    fun acknowledge(state: LockState): LockState = state.copy(unreportedFailures = 0)
}

object LockStateCodec {
    private val MAGIC = "PVMLOCK1".toByteArray(Charsets.US_ASCII)

    fun encode(state: LockState): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(MAGIC)
            writeInt(state.consecutiveFailures)
            writeLong(state.waitFromMs)
            writeInt(state.unreportedFailures)
            val recent = state.recentFailuresMs.takeLast(LockState.MAX_RECENT)
            writeByte(recent.size)
            recent.forEach(::writeLong)
        }
        return out.toByteArray()
    }

    /** Returns null for anything that is not a well-formed record. */
    fun decode(bytes: ByteArray): LockState? {
        try {
            val buf = ByteBuffer.wrap(bytes)
            val magic = ByteArray(MAGIC.size).also(buf::get)
            if (!magic.contentEquals(MAGIC)) return null
            val failures = buf.int
            val waitFrom = buf.long
            val unreported = buf.int
            val count = buf.get().toInt() and 0xFF
            if (failures < 0 || unreported < 0 || waitFrom < 0 || count > LockState.MAX_RECENT) return null
            val recent = List(count) { buf.long }
            if (buf.hasRemaining()) return null
            return LockState(failures, waitFrom, unreported, recent)
        } catch (e: BufferUnderflowException) {
            return null
        }
    }
}

/** Reads and writes the record. An unreadable record never blocks the vault and never deletes it. */
class LockStateStore(private val dir: File) {
    private val file = File(dir, FILE_NAME)
    private val temp = File(dir, "$FILE_NAME.new")

    /** A missing or unreadable record reads as "no failures". */
    fun load(): LockState {
        if (!file.isFile || file.length() > 4096) return LockState.EMPTY
        return LockStateCodec.decode(file.readBytes()) ?: LockState.EMPTY
    }

    fun save(state: LockState) {
        dir.mkdirs()
        java.io.FileOutputStream(temp).use {
            it.write(LockStateCodec.encode(state))
            it.fd.sync()
        }
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val FILE_NAME = "lock.state"
    }
}
