package com.hacknyang.pvm.backup

import com.hacknyang.pvm.domain.ItemKind
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Check (b), second half: a backup that was edited and saved by KeePassXC on Windows is read back,
 * and everything this app cannot keep is reported instead of being dropped silently.
 *
 * The input file is produced by the evidence script with keepassxc-cli (nested group, entry at the
 * root, new top-level group, attachment, edited title). The test is skipped when the file is absent.
 */
class KeePassXcEditedFileTest {
    private val dir = File(System.getProperty("pvm.interopDir") ?: "missing")
    private val edited = File(dir, "edited-by-keepassxc.kdbx")
    private val codeFile = File(dir, "geumgonyang-interop-code.txt")

    @Test
    fun readsFileSavedByKeePassXcAndReportsUnsupportedElements() {
        assumeTrue("KeePassXC-edited file not present", edited.isFile && codeFile.isFile)
        val preview = KdbxBackup.read(edited.readBytes(), codeFile.readText().trim())

        // Vault metadata written by this app survives a KeePassXC save.
        assertEquals(42, preview.dataRevision)
        assertEquals(Synthetic.vaultId.joinToString("") { "%02x".format(it) }, preview.vaultId)

        val byTitle = preview.items.associateBy { it.title }
        // The five original items are all there, one with the title edited in KeePassXC.
        assertEquals(8, preview.items.size)
        assertTrue("현관문 (KeePassXC에서 수정)" in byTitle)
        assertEquals("2580#1379", byTitle.getValue("현관문 (KeePassXC에서 수정)").password)
        assertEquals(ItemKind.LIFE, byTitle.getValue("현관문 (KeePassXC에서 수정)").kind)
        assertEquals(Synthetic.items[0].history, byTitle.getValue("가짜은행 인터넷뱅킹").history)
        assertTrue(byTitle.getValue("가짜은행 인터넷뱅킹").favorite)
        assertTrue(byTitle.getValue("지운 항목").trashedAt != null)
        assertEquals("wifi 암호 ✓ 😀", byTitle.getValue("거실 Wi-Fi <시험> & \"따옴표\"").password)
        assertEquals("첫 줄\n둘째 줄\n\t탭과 <태그> & 기호", byTitle.getValue("비밀 메모 예시").notes)

        // Entries added in KeePassXC are imported, not lost.
        assertEquals("nested-user", byTitle.getValue("중첩 항목").username)
        assertEquals(ItemKind.LOGIN, byTitle.getValue("중첩 항목").kind)
        assertEquals("root-user", byTitle.getValue("루트 항목").username)
        assertEquals("new-group-user", byTitle.getValue("새 그룹 항목").username)

        // And each thing the app cannot represent is named in the preview.
        val report = preview.unsupported.joinToString("\n")
        println("UNSUPPORTED REPORT:\n$report")
        assertTrue(report.contains("첨부 파일 1개: 가짜은행 인터넷뱅킹"), report)
        assertTrue(report.contains("알 수 없는 그룹") && report.contains("로그인 정보/하위그룹"), report)
        assertTrue(report.contains("새 그룹"), report)
        assertTrue(report.contains("그룹 밖에 있는 항목"), report)
        assertTrue(report.contains("분류를 알 수 없어") && report.contains("새 그룹 항목"), report)
    }
}
