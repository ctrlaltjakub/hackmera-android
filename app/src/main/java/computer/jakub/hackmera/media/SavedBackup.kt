package computer.jakub.hackmera.media

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

/** Snapshot at list time. A confirmation is for that archive, never its position
 * in a changing list or a later file that happens to have the same name. */
@ConsistentCopyVisibility
internal data class SavedBackup private constructor(
    val file:File, val bytes:Long, val created:Long, private val identity:String
) {
    val name get()=file.name
    val software get()=name.startsWith("Installed-software-")
    val token get()="$name/$created/$bytes/$identity"

    companion object {
        private fun read(file:File):SavedBackup? {
            if(file.extension!="zip") return null
            val info=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,NOFOLLOW_LINKS)
            if(!info.isRegularFile) return null
            return SavedBackup(file,PhonePayload.read(file)?.size ?: info.size(),info.lastModifiedTime().toMillis(),
                "${info.fileKey()}/${info.lastModifiedTime()}")
        }

        fun list(folder:File)=folder.listFiles().orEmpty().mapNotNull { file ->
            runCatching { read(file) }.getOrNull()
        }.sortedWith(compareByDescending<SavedBackup> { it.created }.thenByDescending { it.name })
    }

    fun removeFrom(folder:File) {
        check(file.parentFile==folder && runCatching { read(file) }.getOrNull()==this) {
            "This backup changed. Review the list and try again."
        }
        check(file.delete()) { "Couldn’t remove the backup. Try again." }
    }
}
