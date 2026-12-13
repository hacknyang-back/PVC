package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import java.time.Instant
import java.util.UUID

/**
 * Reads the password lists other apps export as CSV: Chrome, Edge and Samsung Internet
 * (name,url,username,password,note), Firefox, Bitwarden, 1Password, LastPass and similar. Columns
 * are found by their header names. Nothing is sent anywhere; the caller saves the result.
 */
object CsvImport {
    class Result(val items: List<VaultItem>, val skipped: Int, val duplicates: Int)

    class NotAList : Exception()

    /** RFC 4180: commas, quotes with doubled quotes, line breaks inside quotes, an optional BOM. */
    fun rows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = if (text.startsWith("\uFEFF")) 1 else 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { row += cell.toString(); cell.clear() }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row += cell.toString(); cell.clear()
                    if (row.any { it.isNotEmpty() }) rows += row
                    row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        row += cell.toString()
        if (row.any { it.isNotEmpty() }) rows += row
        return rows
    }

    private val TITLE = listOf("name", "title")
    private val URL = listOf("url", "login_uri", "website", "web site", "origin_url")
    private val USER = listOf("username", "login_username", "user name", "login", "user", "email")
    private val PASSWORD = listOf("password", "login_password")
    private val NOTES = listOf("note", "notes", "extra", "comments")
    private val TOTP = listOf("login_totp", "otpauth", "totp", "one-time password", "otp")
    private val FAVORITE = listOf("favorite", "fav")

    fun read(text: String, existing: List<VaultItem>, now: Instant = Instant.now()): Result {
        val all = rows(text)
        if (all.isEmpty()) throw NotAList()
        val header = all.first().map { it.trim().lowercase() }
        fun col(names: List<String>) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val cTitle = col(TITLE); val cUrl = col(URL); val cUser = col(USER); val cPass = col(PASSWORD)
        val cNotes = col(NOTES); val cTotp = col(TOTP); val cFav = col(FAVORITE); val cType = header.indexOf("type").takeIf { it >= 0 }
        if (cPass == null && cNotes == null) throw NotAList()
        val seen = existing.filter { it.trashedAt == null }.map { key(it.title, it.username, it.password) }.toMutableSet()
        val items = mutableListOf<VaultItem>()
        var skipped = 0
        var duplicates = 0
        for (r in all.drop(1)) {
            fun at(c: Int?) = c?.let { r.getOrNull(it) }?.trim().orEmpty()
            val url = at(cUrl)
            val user = at(cUser)
            val password = cPass?.let { r.getOrNull(it) }.orEmpty()
            val notes = cNotes?.let { r.getOrNull(it) }.orEmpty().trim()
            val type = at(cType).lowercase()
            val isNote = type == "note" || type == "securenote" || (password.isEmpty() && user.isEmpty() && url.isEmpty() && notes.isNotEmpty())
            val title = at(cTitle).ifEmpty { if (url.isNotEmpty()) SiteMatch.host(url) else user }
            if (title.isEmpty() || (!isNote && password.isEmpty() && user.isEmpty())) { skipped++; continue }
            if (type.isNotEmpty() && type != "login" && !isNote) { skipped++; continue }
            if (!seen.add(key(title, user, password))) { duplicates++; continue }
            val totp = at(cTotp).takeIf { it.isNotEmpty() }?.let { runCatching { Totp.parse(it, issuer = title, account = user).toUri() }.getOrNull() }.orEmpty()
            val favorite = at(cFav).lowercase() in setOf("1", "true", "yes")
            items += if (isNote) {
                VaultItem(UUID.randomUUID(), ItemKind.NOTE, title, notes = notes, favorite = favorite, createdAt = now, modifiedAt = now)
            } else {
                VaultItem(UUID.randomUUID(), ItemKind.LOGIN, title, user, password, url, notes, favorite, now, now, totp = totp)
            }
        }
        return Result(items, skipped, duplicates)
    }

    private fun key(title: String, user: String, password: String) = listOf(title.trim().lowercase(), user.trim().lowercase(), password).joinToString("\u0000")
}