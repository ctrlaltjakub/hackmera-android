package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*

/** A USB address survives permission prompts, a volume remount and returning
 * from the system picker. A fresh USB attachment arms only the opted-in work.
 * Consume each attempt before starting it, including on failure or cancel. */
internal class ConnectionSync {
    enum class Action { CLOCK, IMPORT, MOVE, IMPORT_AND_MOVE }

    private var device:String?=null
    private var media=false
    private var move=false
    private var clock=false

    fun observe(address:String?,importNew:Boolean,setClock:Boolean,moveRaw:Boolean=false) {
        if(device==address) return
        device=address
        media=address!=null && importNew
        move=address!=null && moveRaw
        clock=address!=null && setClock
    }

    fun skipImport() { media=false }
    fun skipMove() { move=false }
    fun skipClock() { clock=false }

    fun next(address:String?,blocked:Boolean,ready:Boolean,hasMedia:Boolean,canSetTime:Boolean,canMove:Boolean=false):Action? {
        if(address==null || device!=address) return null
        // Do not start a second operation as a side effect of finishing
        // an installer, backup helper, update or restoration.
        if(blocked) {
            skipImport()
            skipMove()
            skipClock()
        }
        if(!ready) return null
        if(clock && canSetTime) {
            skipClock()
            return Action.CLOCK
        }
        // The folder can open before live USB permission arrives. Let a
        // normal import run, leaving only the move pending for this cable.
        if(move && canMove) {
            skipMove()
            val both=media && hasMedia
            skipImport()
            return if(both) Action.IMPORT_AND_MOVE else Action.MOVE
        }
        if(media && hasMedia) {
            skipImport()
            return Action.IMPORT
        }
        return null
    }

    companion object {
        fun blocked(card:Card?)=card!=null && (card.problem!=null || card.installing ||
            card.restoring || card.updating || card.pending.isNotEmpty())

        // A completed Kodak restore leaves a lasting receipt. A new mount
        // can still copy originals, but the old startup log can't authorize writes.
        private fun writesBlocked(card:Card)=card.afterRestore || blocked(card)

        // The saved folder may be the phone’s own removable SD, which
        // Android can expose while it is still mounting the USB camera.
        fun importReady(card:Card,observed:Boolean,link:HybridStatus?):Boolean =
            observed || link!=null && FirstInstall.matchesStartup(card,link)

        // A stock camera can carry a card with old Hackmera files. Require
        // both an observed mount and a current, matching startup to erase.
        fun moveReady(card:Card,observed:Boolean,link:HybridStatus?):Boolean =
            observed && rotationReady(card,link)

        // Angle edits add a tiny companion file and leave both originals alone.
        // A live startup match and the mounted USB root also work when Android
        // reopens the app while the camera is already plugged in.
        fun rotationReady(card:Card,link:HybridStatus?):Boolean =
            !writesBlocked(card) && card.installed && card.writable &&
            card.software?.family==BuildFamily.EARLY && card.modifications.warning==null &&
            link!=null && FirstInstall.matchesStartup(card,link) && link.phase in setOf(1,4) &&
            link.camera.cardWriteWarning==null

        fun clockReady(card:Card?,report:CameraReport?,link:HybridStatus?,port:UpdatePort?):Boolean {
            if(card==null || writesBlocked(card) || report==null || report.firstYear==null ||
                !report.confirmed || !report.responding || report.cardWriteWarning!=null) return false
            return if(link!=null) link.camera==report && link.phase in setOf(1,4) &&
                FirstInstall.matchesStartup(card,link)
            else port!=null && port.stage==0 && port.hardware.supportedComponents && matchingCard(card,report,port)
        }
    }
}
