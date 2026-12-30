package computer.jakub.hackmera

import computer.jakub.hackmera.media.SavedBackup
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SavedBackupTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun listOrdersWholeFilesAndIgnoresUnfinishedArchivesDirectoriesAndLinks() {
        val archives=folder.newFolder("backups")
        val old=File(archives,"first.zip").apply { writeText("a");check(setLastModified(1600000000000L)) }
        val recent=File(archives,"second.zip").apply { writeText("b") }
        File(archives,"saving.part").writeText("in progress")
        File(archives,"other.zip").mkdir()
        Files.createSymbolicLink(File(archives,"link.zip").toPath(),old.toPath())
        val list=SavedBackup.list(archives)
        assertEquals(listOf(recent,old),list.map { it.file })
        assertEquals(list,SavedBackup.list(archives))
        list.first().removeFrom(archives)
        assertEquals(listOf(list.last()),SavedBackup.list(archives))
    }

    @Test fun staleSelectionAndDifferentFolderCannotDeleteAReplacement() {
        val archives=folder.newFolder("backups")
        val zip=File(archives,"visible.zip").apply { writeText("first") }
        val pending=SavedBackup.list(archives).single()
        assertThrows(IllegalStateException::class.java) { pending.removeFrom(folder.root) }
        assertTrue(zip.renameTo(File(archives,"former.zip")))
        zip.writeText("other")
        check(zip.setLastModified(pending.created))
        assertThrows(IllegalStateException::class.java) { pending.removeFrom(archives) }
        assertEquals("other",zip.readText())
    }
}
