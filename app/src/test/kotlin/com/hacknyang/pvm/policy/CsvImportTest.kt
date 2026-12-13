package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CsvImportTest {
    @Test
    fun chromeListWithQuotesAndLineBreaks() {
        val csv = "\uFEFFname,url,username,password,note\r\n" +
            "naver.com,https://nid.naver.com/,me.fake,\"pa,ss\"\"word\",\"line1\nline2\"\r\n" +
            "example.com,https://example.com/,,,\r\n"
        val r = CsvImport.read(csv, emptyList())
        assertEquals(1, r.items.size)
        val item = r.items[0]
        assertEquals("naver.com", item.title)
        assertEquals("pa,ss\"word", item.password)
        assertEquals("line1\nline2", item.notes)
        assertEquals(ItemKind.LOGIN, item.kind)
        assertEquals(1, r.skipped)
    }

    @Test
    fun bitwardenWithNotesTotpAndFavorites() {
        val csv = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n" +
            ",1,login,GitHub,,,0,https://github.com,me,pw-1,JBSWY3DPEHPK3PXP\n" +
            ",,note,Wifi at home,the door code is elsewhere,,0,,,,\n" +
            ",,card,Visa,,,0,,,,\n"
        val r = CsvImport.read(csv, emptyList())
        assertEquals(listOf("GitHub", "Wifi at home"), r.items.map { it.title })
        assertTrue(r.items[0].favorite)
        assertTrue(r.items[0].totp.startsWith("otpauth://totp/"))
        assertEquals(ItemKind.NOTE, r.items[1].kind)
        assertEquals(1, r.skipped)
    }

    @Test
    fun firefoxListUsesTheHostAsTitleAndSkipsDuplicates() {
        val now = Instant.now()
        val existing = listOf(VaultItem(UUID.randomUUID(), ItemKind.LOGIN, "example.org", "a", "b", createdAt = now, modifiedAt = now))
        val csv = "\"url\",\"username\",\"password\",\"httpRealm\",\"formActionOrigin\",\"guid\"\n" +
            "\"https://www.example.org\",\"a\",\"b\",,\"\",\"{1}\"\n" +
            "\"https://shop.example.net\",\"c\",\"d\",,\"\",\"{2}\"\n"
        val r = CsvImport.read(csv, existing)
        assertEquals(listOf("shop.example.net"), r.items.map { it.title })
        assertEquals(1, r.duplicates)
    }

    @Test
    fun otherFilesAreRefused() {
        assertFailsWith<CsvImport.NotAList> { CsvImport.read("a,b,c\n1,2,3\n", emptyList()) }
        assertFailsWith<CsvImport.NotAList> { CsvImport.read("", emptyList()) }
    }
}