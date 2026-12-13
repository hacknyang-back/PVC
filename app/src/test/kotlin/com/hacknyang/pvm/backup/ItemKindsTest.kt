package com.hacknyang.pvm.backup

import com.hacknyang.pvm.domain.ItemField
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.ItemTemplates
import com.hacknyang.pvm.domain.VaultData
import com.hacknyang.pvm.domain.VaultDataCodec
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.policy.RecoveryCode
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Card, ID and Wi-Fi items, extra fields and the two-step key. Synthetic values only. */
class ItemKindsTest {
    private val t0 = Instant.parse("2026-12-13T09:00:00Z")
    private val items = listOf(
        VaultItem(
            UUID.fromString("00000000-0000-4000-8000-0000000000c1"), ItemKind.CARD, "시험 카드", password = "0000",
            createdAt = t0, modifiedAt = t0,
            fields = listOf(
                ItemField(ItemTemplates.CARD_NUMBER, "4111 1111 1111 1111", secret = true),
                ItemField(ItemTemplates.CARD_EXPIRY, "12/30"),
                ItemField(ItemTemplates.CARD_CVC, "999", secret = true),
            ),
        ),
        VaultItem(
            UUID.fromString("00000000-0000-4000-8000-0000000000c2"), ItemKind.IDENTITY, "시험 신분증",
            createdAt = t0, modifiedAt = t0,
            fields = listOf(ItemField(ItemTemplates.ID_TYPE, "운전면허"), ItemField(ItemTemplates.ID_NUMBER, "00-00-000000-00", secret = true)),
        ),
        VaultItem(
            UUID.fromString("00000000-0000-4000-8000-0000000000c3"), ItemKind.WIFI, "시험 와이파이", password = "SyntheticWifi!1",
            createdAt = t0, modifiedAt = t0, fields = listOf(ItemField(ItemTemplates.WIFI_SSID, "TestNet_5G")),
        ),
        VaultItem(
            UUID.fromString("00000000-0000-4000-8000-0000000000c4"), ItemKind.LOGIN, "시험 로그인", username = "u", password = "Synthetic!2fa",
            createdAt = t0, modifiedAt = t0,
            totp = "otpauth://totp/Example:u?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=Example",
            fields = listOf(ItemField("회원 번호", "A-1234")),
        ),
    )

    @Test
    fun vaultBodyKeepsNewKindsFieldsAndKey() {
        val data = VaultData(3, RecoveryCode.generate(), true, items)
        assertEquals(data, VaultDataCodec.decode(VaultDataCodec.encode(data)))
    }

    @Test
    fun backupKeepsThemAndKeePassSeesTheStandardOtpField() {
        val code = RecoveryCode.generate()
        val file = KdbxBackup.create(code, ByteArray(16), 1, items, t0)
        val preview = KdbxBackup.read(file, code)
        assertEquals(items.sortedBy { it.id }, preview.items.sortedBy { it.id })
        assertEquals(emptyList(), preview.unsupported)
        val haystack = String(file, Charsets.ISO_8859_1)
        for (needle in listOf("4111", "TestNet_5G", "JBSWY3DP")) assertTrue(!haystack.contains(needle), needle)
    }

    @Test
    fun cardSubtitleShowsOnlyLastFourDigits() {
        assertEquals("•••• 1111", ItemTemplates.subtitle(items[0]))
        assertEquals("TestNet_5G", ItemTemplates.subtitle(items[2]))
        // Template order first, other fields after, empty template fields present.
        assertEquals(
            listOf(ItemTemplates.CARD_NUMBER, ItemTemplates.CARD_HOLDER, ItemTemplates.CARD_EXPIRY, ItemTemplates.CARD_CVC),
            ItemTemplates.merged(ItemKind.CARD, items[0].fields).map { it.name },
        )
    }
}