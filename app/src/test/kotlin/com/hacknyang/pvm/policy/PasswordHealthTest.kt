package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.PasswordHistoryEntry
import com.hacknyang.pvm.domain.VaultItem
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasswordHealthTest {
    private val now = Instant.parse("2026-12-13T00:00:00Z")
    private fun item(title: String, password: String, kind: ItemKind = ItemKind.LOGIN, created: Instant = now, history: List<PasswordHistoryEntry> = emptyList(), trashed: Boolean = false) =
        VaultItem(UUID.randomUUID(), kind, title, password = password, createdAt = created, modifiedAt = created, history = history, trashedAt = if (trashed) now else null)

    @Test
    fun weakPasswordsAreFoundAndStrongOnesAreNot() {
        for (weak in listOf("1234", "password1", "Qwerty123", "aaaaaaaaaaaa", "12345678901234", "abcdefgh")) {
            assertTrue(PasswordHealth.isWeak(weak), weak)
        }
        for (strong in listOf("Gofafo-dosemi-gegobe-kogise9", "x7#Qm2!vRp9@Lk4z", "correct horse battery staple")) {
            assertFalse(PasswordHealth.isWeak(strong), strong)
        }
        repeat(50) { assertFalse(PasswordHealth.isWeak(PasswordGenerator.generate(PasswordGenerator.Style.STRONG))) }
    }

    @Test
    fun reportCountsWeakReusedAndOldOnlyForAccounts() {
        val a = item("가", "Same!Pass-2026x")
        val b = item("나", "Same!Pass-2026x")
        val c = item("다", "1234")
        val door = item("현관문", "2580", ItemKind.LIFE)
        val card = item("카드", "0000", ItemKind.CARD)
        val old = item("오래됨", "Old!Enough-9876q", created = now.minusSeconds(400L * 24 * 3600))
        val changed = item("최근 바꿈", "Fresh!Pass-1234z", created = now.minusSeconds(800L * 24 * 3600),
            history = listOf(PasswordHistoryEntry("prev", now.minusSeconds(10L * 24 * 3600))))
        val trashed = item("지움", "1234", trashed = true)
        val r = PasswordHealth.check(listOf(a, b, c, door, card, old, changed, trashed), now)
        assertEquals(5, r.checked)
        assertEquals(listOf(c), r.weak)
        assertEquals(listOf(listOf(a, b)), r.reused)
        assertEquals(listOf(old), r.old)
    }
}
