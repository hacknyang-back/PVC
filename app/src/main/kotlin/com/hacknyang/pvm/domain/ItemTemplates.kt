package com.hacknyang.pvm.domain

/**
 * The fixed extra fields each kind starts with. Names are stored as they are, also as the field
 * names of a KeePass backup, so never rename one: add a new name instead.
 */
data class FieldSpec(val name: String, val secret: Boolean = false, val digits: Boolean = false)

object ItemTemplates {
    const val CARD_NUMBER = "카드 번호"
    const val CARD_HOLDER = "소유자 이름"
    const val CARD_EXPIRY = "유효기간"
    const val CARD_CVC = "보안 코드(CVC)"
    const val ID_TYPE = "종류"
    const val ID_NAME = "이름"
    const val ID_NUMBER = "번호"
    const val ID_ISSUED = "발급일"
    const val ID_EXPIRES = "만료일"
    const val WIFI_SSID = "네트워크 이름"
    const val WIFI_SECURITY = "보안 방식"

    fun fieldsOf(kind: ItemKind): List<FieldSpec> = when (kind) {
        ItemKind.CARD -> listOf(
            FieldSpec(CARD_NUMBER, secret = true, digits = true),
            FieldSpec(CARD_HOLDER),
            FieldSpec(CARD_EXPIRY),
            FieldSpec(CARD_CVC, secret = true, digits = true),
        )
        ItemKind.IDENTITY -> listOf(
            FieldSpec(ID_TYPE),
            FieldSpec(ID_NAME),
            FieldSpec(ID_NUMBER, secret = true),
            FieldSpec(ID_ISSUED),
            FieldSpec(ID_EXPIRES),
        )
        ItemKind.WIFI -> listOf(FieldSpec(WIFI_SSID), FieldSpec(WIFI_SECURITY))
        else -> emptyList()
    }

    /**
     * The template fields first, in template order, then any other field the item carries (from a
     * KeePass app, say). Values come from the item; missing template fields are empty.
     */
    fun merged(kind: ItemKind, fields: List<ItemField>): List<ItemField> {
        val byName = fields.associateBy { it.name }
        val template = fieldsOf(kind).map { spec -> ItemField(spec.name, byName[spec.name]?.value.orEmpty(), spec.secret) }
        val names = template.mapTo(HashSet()) { it.name }
        return template + fields.filter { it.name !in names }
    }

    /** What the home list shows under the name: the last four digits of a card, the network name. */
    fun subtitle(item: VaultItem): String {
        fun field(name: String) = item.fields.firstOrNull { it.name == name }?.value.orEmpty()
        return when (item.kind) {
            ItemKind.CARD -> field(CARD_NUMBER).filter(Char::isDigit).takeLast(4).let { if (it.isEmpty()) "" else "•••• $it" }
            ItemKind.WIFI -> field(WIFI_SSID)
            ItemKind.IDENTITY -> field(ID_TYPE)
            else -> item.username
        }
    }
}
