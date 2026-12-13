package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.policy.SiteMatch.Fit
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

class SiteMatchTest {
    private fun item(title: String, url: String = "") =
        VaultItem(UUID.randomUUID(), ItemKind.LOGIN, title, url = url, createdAt = Instant.EPOCH, modifiedAt = Instant.EPOCH)

    @Test
    fun registrableDomains() {
        assertEquals("naver.com", SiteMatch.registrable(SiteMatch.host("https://nid.naver.com/nidlogin.login?mode=form")))
        assertEquals("example.co.kr", SiteMatch.registrable(SiteMatch.host("http://www.shop.example.co.kr:8080/a")))
        assertEquals("gov.kr", SiteMatch.registrable(SiteMatch.host("https://www.gov.kr/portal")))
        assertEquals("bank.example", SiteMatch.registrable(SiteMatch.host("bank.example")))
    }

    @Test
    fun websitesNeedTheSameDomain() {
        val naver = item("Naver", "https://www.naver.com")
        assertEquals(Fit.SURE, SiteMatch.fit(naver, "nid.naver.com", "com.android.chrome"))
        assertEquals(Fit.NONE, SiteMatch.fit(naver, "naver-login.xyz", "com.android.chrome"))
        assertEquals(Fit.NONE, SiteMatch.fit(naver, "naver.com.evil.example", "com.android.chrome"))
        // A Korean name with no address still knows its site.
        assertEquals(Fit.SURE, SiteMatch.fit(item("네이버"), "nid.naver.com", null))
        assertEquals(Fit.NONE, SiteMatch.fit(item("현관문"), "nid.naver.com", null))
    }

    @Test
    fun appsMatchByKnownPackagesOrName() {
        assertEquals(Fit.LIKELY, SiteMatch.fit(item("네이버"), null, "com.nhn.android.search"))
        assertEquals(Fit.LIKELY, SiteMatch.fit(item("Coupang", "coupang.com"), null, "com.coupang.mobile"))
        assertEquals(Fit.NONE, SiteMatch.fit(item("Coupang", "coupang.com"), null, "com.example.other"))
    }
}
