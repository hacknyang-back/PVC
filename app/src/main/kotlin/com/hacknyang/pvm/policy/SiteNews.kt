package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

/**
 * News about the sites in the vault, without telling anyone which sites those are: the whole public
 * lists are downloaded (every known breach from Have I Been Pwned, every site that supports sign-in
 * codes from 2FA Directory) and compared on the phone. Nothing from the vault is sent.
 */
object SiteNews {
    const val BREACHES_URL = "https://haveibeenpwned.com/api/v3/breaches"
    const val TOTP_SITES_URL = "https://api.2fa.directory/v3/totp.json"

    /** One public breach; [added] is when it became known, which is what a password change must follow. */
    data class Breach(val title: String, val domain: String, val added: Instant)

    private fun accounts(items: List<VaultItem>) = items.filter { it.trashedAt == null && it.kind == ItemKind.LOGIN }

    private fun siteOf(item: VaultItem): String? = SiteMatch.domainOf(item)?.let { SiteMatch.registrable(SiteMatch.host(it)) }?.takeIf { it.contains('.') }

    /** Accounts on a breached site whose password was set before the breach became known. */
    fun breached(items: List<VaultItem>, breaches: List<Breach>): List<Pair<VaultItem, Breach>> {
        val bySite = breaches.filter { it.domain.isNotBlank() }.groupBy { SiteMatch.registrable(SiteMatch.host(it.domain)) }
        return accounts(items).mapNotNull { item ->
            val site = siteOf(item) ?: return@mapNotNull null
            val newest = bySite[site]?.maxByOrNull { it.added } ?: return@mapNotNull null
            if (item.password.isNotEmpty() && PasswordHealth.passwordSetAt(item).isBefore(newest.added)) item to newest else null
        }
    }

    /** Accounts on sites that offer sign-in codes, where none is saved yet. */
    fun canAddCodes(items: List<VaultItem>, totpDomains: Collection<String>): List<VaultItem> {
        val sites = totpDomains.map { SiteMatch.registrable(SiteMatch.host(it)) }.toSet()
        return accounts(items).filter { it.totp.isEmpty() && siteOf(it)?.let { s -> s in sites } == true }
    }

    fun get(url: String, maxBytes: Int = 4 * 1024 * 1024): String {
        val c = URL(url).openConnection() as HttpsURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "Geumgonyang-site-news")
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val chunk = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    out.write(chunk, 0, n)
                    if (out.size() > maxBytes) throw IOException("too large")
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            c.disconnect()
        }
    }
}