package com.hacknyang.pvm.policy

/**
 * Names of services people in Korea often keep a password for, offered while typing the name of a
 * new login. A fixed list inside the app: nothing is looked up online. Only the name is filled in;
 * no web address is suggested, so the app never points anyone to a wrong site.
 */
object SiteNames {
    val ALL: List<String> = listOf(
        "네이버", "카카오", "구글", "다음", "쿠팡", "유튜브", "인스타그램", "페이스북",
        "배달의민족", "요기요", "쿠팡이츠", "토스", "당근", "11번가", "G마켓", "옥션", "무신사",
        "넷플릭스", "티빙", "웨이브", "쿠팡플레이", "디즈니플러스", "멜론", "지니뮤직",
        "삼성 계정", "애플 계정", "마이크로소프트", "아이클라우드",
        "KB국민은행", "신한은행", "우리은행", "하나은행", "NH농협은행", "IBK기업은행", "카카오뱅크", "케이뱅크", "토스뱅크",
        "정부24", "홈택스", "국민건강보험", "국민연금", "나이스(NEIS)", "코레일", "SRT",
        "야놀자", "여기어때", "에어비앤비", "알라딘", "교보문고", "예스24", "올리브영", "다이소몰",
    )

    /** Up to [limit] names that match what was typed so far (initial consonants work too). */
    fun suggest(typed: String, limit: Int = 6): List<String> {
        val q = typed.trim()
        if (q.isEmpty()) return ALL.take(limit)
        if (ALL.any { it.equals(q, ignoreCase = true) }) return emptyList()
        return ALL.filter { KoreanSearch.matches(it, q) }.take(limit)
    }
}
