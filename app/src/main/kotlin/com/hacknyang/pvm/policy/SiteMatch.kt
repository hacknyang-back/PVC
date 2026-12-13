package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.VaultItem

/**
 * Which saved items belong to the site or app asking for a fill. A sure match needs the same
 * registrable domain ("login.naver.com" and "naver.com"); a look-alike such as "naver-login.xyz"
 * is never a sure match. Apps are matched by known package prefixes or by the site's name in the
 * package. The person still picks the item: nothing is filled without a tap.
 */
object SiteMatch {
    /** Second-level labels under which a country domain hands out names: "naver.co.kr" keeps three labels. */
    private val SECOND_LEVEL = setOf("co", "or", "go", "ac", "ne", "re", "pe", "com", "net", "org", "gov", "edu")

    /** Well-known services whose saved name is often Korean and has no address. */
    private val KNOWN: Map<String, Pair<String, List<String>>> = mapOf(
        "네이버" to ("naver.com" to listOf("com.nhn.android", "com.naver")),
        "카카오" to ("kakao.com" to listOf("com.kakao")),
        "카카오톡" to ("kakao.com" to listOf("com.kakao.talk")),
        "구글" to ("google.com" to listOf("com.google")),
        "다음" to ("daum.net" to listOf("net.daum")),
        "쿠팡" to ("coupang.com" to listOf("com.coupang")),
        "토스" to ("toss.im" to listOf("viva.republica.toss")),
        "배달의민족" to ("baemin.com" to listOf("com.sampleapp", "com.woowahan")),
        "당근" to ("daangn.com" to listOf("com.towneers")),
        "인스타그램" to ("instagram.com" to listOf("com.instagram")),
        "페이스북" to ("facebook.com" to listOf("com.facebook")),
        "유튜브" to ("youtube.com" to listOf("com.google.android.youtube")),
        "넷플릭스" to ("netflix.com" to listOf("com.netflix")),
    )

    enum class Fit { SURE, LIKELY, NONE }

    fun host(url: String): String {
        var s = url.trim().lowercase()
        s = s.substringAfter("://", s)
        s = s.substringBefore('/').substringBefore('?').substringBefore('#').substringAfter('@').substringBefore(':')
        return s.removePrefix("www.")
    }

    /** A name nobody can own as a whole: a top-level domain, or one like "co.kr". */
    fun isPublicSuffix(name: String): Boolean {
        val labels = name.trim('.').split('.').filter { it.isNotEmpty() }
        return labels.size <= 1 || (labels.size == 2 && labels[1].length == 2 && labels[0] in SECOND_LEVEL)
    }

    fun registrable(host: String): String {
        val labels = host.trim('.').split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")
        val keep = if (labels.last().length == 2 && labels[labels.size - 2] in SECOND_LEVEL) 3 else 2
        return labels.takeLast(keep).joinToString(".")
    }

    /** The domain an item stands for: its address, or a known service by its name. */
    private fun domainOf(item: VaultItem): String? =
        item.url.takeIf { it.isNotBlank() }?.let { registrable(host(it)) }?.takeIf { it.contains('.') }
            ?: KNOWN[item.title.trim()]?.first

    fun fit(item: VaultItem, webDomain: String?, packageName: String?): Fit {
        val domain = domainOf(item) ?: return Fit.NONE
        if (!webDomain.isNullOrBlank()) {
            return if (registrable(host(webDomain)) == domain) Fit.SURE else Fit.NONE
        }
        if (packageName.isNullOrBlank()) return Fit.NONE
        val pkg = packageName.lowercase()
        val prefixes = KNOWN[item.title.trim()]?.second.orEmpty() + KNOWN.values.filter { it.first == domain }.flatMap { it.second }
        if (prefixes.any { pkg == it || pkg.startsWith("$it.") }) return Fit.LIKELY
        val name = domain.substringBefore('.')
        return if (name.length >= 4 && pkg.split('.').any { it.contains(name) }) Fit.LIKELY else Fit.NONE
    }
}
