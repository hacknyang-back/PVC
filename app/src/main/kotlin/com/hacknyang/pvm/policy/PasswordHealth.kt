package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The password check of the security tab, done on the phone over the open vault. Nothing leaves
 * the phone. Only kinds whose password guards an account are checked: a door code or a card PIN is
 * short by design and is not called weak.
 */
object PasswordHealth {
    /** Older than this counts as "not changed for a long time". */
    val OLD_AFTER: Duration = Duration.ofDays(365)

    private val CHECKED = setOf(ItemKind.LOGIN, ItemKind.DEVICE, ItemKind.WIFI)

    /** A few of the most used passwords and their kin. Matching one is weak whatever its length. */
    private val COMMON = setOf(
        "123456", "1234567", "12345678", "123456789", "1234567890", "password", "password1", "qwerty", "qwerty123",
        "111111", "000000", "123123", "abc123", "iloveyou", "1q2w3e4r", "1q2w3e4r5t", "qwer1234", "asdf1234",
        "a123456", "aa123456", "letmein", "admin", "welcome", "monkey", "dragon", "sunshine", "princess", "zxcvbnm",
        "1qaz2wsx", "q1w2e3r4", "passw0rd", "p@ssw0rd", "11111111", "88888888", "987654321", "654321", "qwertyuiop",
    )

    data class Report(
        val checked: Int,
        val weak: List<VaultItem>,
        /** Groups of two or more items that share one password. */
        val reused: List<List<VaultItem>>,
        val old: List<VaultItem>,
    ) {
        val reusedCount: Int get() = reused.sumOf { it.size }
        val ids: Set<UUID> get() = (weak + reused.flatten() + old).mapTo(HashSet()) { it.id }
    }

    /** Rough bits of a person-made password: length times the size of the character kinds it uses. */
    fun estimateBits(password: String): Double {
        if (password.isEmpty()) return 0.0
        var pool = 0
        if (password.any { it in 'a'..'z' }) pool += 26
        if (password.any { it in 'A'..'Z' }) pool += 26
        if (password.any { it in '0'..'9' }) pool += 10
        if (password.any { !it.isLetterOrDigit() && it.code < 128 }) pool += 33
        if (password.any { it.code >= 128 }) pool += 100
        // Repeats and runs ("aaaa", "1234", "abcd") add almost nothing: count each run once.
        var effective = 1
        for (i in 1 until password.length) {
            val step = password[i].code - password[i - 1].code
            val prevStep = if (i >= 2) password[i - 1].code - password[i - 2].code else Int.MIN_VALUE
            if (!(step in -1..1 && (i < 2 || step == prevStep))) effective++
        }
        return effective * Math.log(pool.toDouble()) / Math.log(2.0)
    }

    fun isWeak(password: String): Boolean =
        password.length < 8 || password.lowercase() in COMMON || estimateBits(password) < 40

    /** When the current password was set: when the last one was replaced, or when the item was made. */
    fun passwordSetAt(item: VaultItem): Instant = item.history.firstOrNull()?.replacedAt ?: item.createdAt

    /** The items whose passwords are checked: accounts, devices and Wi-Fi, not in the trash. */
    fun checkedItems(items: List<VaultItem>): List<VaultItem> = items.filter { it.trashedAt == null && it.kind in CHECKED && it.password.isNotEmpty() }

    fun check(items: List<VaultItem>, now: Instant): Report {
        val live = checkedItems(items)
        return Report(
            checked = live.size,
            weak = live.filter { isWeak(it.password) },
            reused = live.groupBy { it.password }.values.filter { it.size > 1 },
            old = live.filter { Duration.between(passwordSetAt(it), now) > OLD_AFTER },
        )
    }
}
