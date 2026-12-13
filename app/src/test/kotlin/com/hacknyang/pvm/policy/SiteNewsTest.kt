package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.PasswordHistoryEntry
import com.hacknyang.pvm.domain.VaultItem
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

class SiteNewsTest {
    private val old = Instant.parse("2015-01-01T00:00:00Z")
    private fun login(title: String, url: String, created: Instant = old, totp: String = "") =
        VaultItem(UUID.randomUUID(), ItemKind.LOGIN, title, "me", "pw-123456", url, createdAt = created, modifiedAt = created, totp = totp)

    @Test
    fun breachAfterThePasswordWasSetIsReported() {
        val adobe = login("Adobe", "https://account.adobe.com/login")
        val changed = login("Dropbox", "https://www.dropbox.com", created = Instant.parse("2020-01-01T00:00:00Z"))
        val other = login("Mine", "https://example.org")
        val card = VaultItem(UUID.randomUUID(), ItemKind.CARD, "adobe card", url = "adobe.com", createdAt = old, modifiedAt = old)
        val breaches = listOf(
            SiteNews.Breach("Adobe", "adobe.com", Instant.parse("2015-12-04T00:00:00Z")),
            SiteNews.Breach("Dropbox", "dropbox.com", Instant.parse("2016-08-31T00:00:00Z")),
            SiteNews.Breach("List", "", Instant.parse("2019-01-01T00:00:00Z")),
        )
        val found = SiteNews.breached(listOf(adobe, changed, other, card), breaches)
        assertEquals(listOf(adobe.id), found.map { it.first.id })
        // A password changed after the breach became known is not reported.
        val renewed = adobe.copy(history = listOf(PasswordHistoryEntry("old", Instant.parse("2016-01-01T00:00:00Z"))))
        assertEquals(0, SiteNews.breached(listOf(renewed), breaches).size)
    }

    @Test
    fun sitesThatOfferCodesAreSuggestedOnlyWithoutACode() {
        val gh = login("GitHub", "https://github.com")
        val withCode = login("GitLab", "https://gitlab.com", totp = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP")
        val naver = login("네이버", "")
        val none = login("Blog", "https://myblog.example")
        val found = SiteNews.canAddCodes(listOf(gh, withCode, naver, none), listOf("github.com", "gitlab.com", "naver.com"))
        assertEquals(setOf(gh.id, naver.id), found.map { it.id }.toSet())
    }
}