package computer.jakub.hackmera

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.*
import computer.jakub.hackmera.camera.OriginalStore
import kotlinx.coroutines.*

/** The verified reference belongs to this phone. It is independent of drive
 * permissions, active camera and hardware approval. No background downloads. */
internal class OriginalFiles(
    private val store: OriginalStore, private val resolver: ContentResolver,
    private val scope: CoroutineScope
) {
    var ready by mutableStateOf(false)
        private set
    var operation by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    init {
        perform("Checking saved file", "The saved file couldn’t be verified. Choose the original again.") {
            store.current()!=null
        }
    }

    fun download() = perform("Downloading and verifying…", "Couldn’t download the original. Check your connection or choose a file.") {
        store.download()
        true
    }

    fun choose(uri: Uri) = perform("Checking your file…", "Android couldn’t read this file. Choose a local copy of the original program.") {
        require(uri.scheme==ContentResolver.SCHEME_CONTENT) { "Choose your original file in Android’s file picker." }
        checkNotNull(resolver.openInputStream(uri)) { "Android couldn’t open the file. Try another copy." }.use(store::importFile)
        true
    }

    fun remove() = perform("Removing saved copy…", "Couldn’t remove the copy on this phone.") {
        store.clear()
        false
    }

    private fun perform(label:String, fallback:String, work:()->Boolean) {
        if(operation!=null) return
        operation=label
        error=null
        scope.launch {
            try {
                ready=withContext(Dispatchers.IO) { work() }
            } catch(e: CancellationException) {
                throw e
            } catch(e: Exception) {
                error=when(e) {
                    is IllegalArgumentException,is IllegalStateException -> e.message ?: fallback
                    else -> fallback
                }
                ready=withContext(Dispatchers.IO) { runCatching { store.current()!=null }.getOrDefault(false) }
            } finally { operation=null }
        }
    }
}
