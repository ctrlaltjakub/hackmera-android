package computer.jakub.hackmera.ui

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import computer.jakub.hackmera.camera.MediaType
import java.lang.ref.WeakReference

/** Thousands of file identifiers need not enter Android’s saved-state bundle.
 * Rotate within one library or card session. Changing it clears the selection. */
internal class GallerySelection:ViewModel() {
    internal class Selection {
        val active=mutableStateOf(false)
        val keys=mutableStateOf(emptySet<String>())
    }
    private var lastSource=WeakReference<Any>(null)
    private var lastPhone=WeakReference<Any>(null)
    private var lastSession=""
    private var selection=Selection()
    fun current(visit:String,source:Any?,type:MediaType?,revision:Long,phone:Any?=null):Selection {
        val session="$visit-$type-$revision"
        if(lastSource.get()!==source || lastSession!=session || lastPhone.get()!==phone) {
            lastSource=WeakReference<Any>(source)
            lastPhone=WeakReference<Any>(phone)
            lastSession=session
            selection=Selection()
        }
        return selection
    }
}
