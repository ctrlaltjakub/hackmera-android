package computer.jakub.hackmera.camera

import java.util.Base64

internal data class SyncReview(val issue:Issue,val draft:Preferences?=null) {
    enum class Issue(val message:String) {
        PREVIOUS("The card has the settings file from before your last sync."),
        DIFFERENT("The card has a different settings file from the one you synced."),
        UNCONFIRMED("The startup record doesn’t confirm which settings the camera loaded."),
        UNREADABLE("This phone couldn’t check the record of your last sync.")
    }
}

/** A readback verifies storage, not startup. Keep the two file fingerprints
 * across sessions until the linked installation acknowledges the sent one.
 * The receipt is never authorization to write, or proof of camera hardware. */
internal class SettingsReceipts(
    private val read:(String)->String?,
    private val write:(String,String?)->Unit
) {
    companion object {
        fun prefix(drive:String)="sync1."+drive.toByteArray().sha256()+"."
    }

    private fun key(c:Card):String? {
        val link=c.link?.takeIf { it.isNotBlank() } ?: return null
        val software=c.software ?: return null
        val cfg=c.config ?: return null
        // inspect() validates HMLINK.ID and rejects ambiguous or damaged cards.
        if(!c.installed || c.drive.id.isBlank() || cfg.target!=software.family ||
            cfg.fingerprint==null || c.installing || c.restoring || c.updating || c.pending.isNotEmpty()) return null
        val installation=listOf(link,software.family.number,software.version).joinToString("\n")
        return prefix(c.drive.id)+installation.toByteArray().sha256()
    }

    // Reuse the checked HMF1 preferences format. With no films, only its
    // 32-byte header is needed. The remainder is always zero.
    private fun pack(p:Preferences,target:BuildFamily):String {
        val header=CardFormat(emptyList(),p,target).encode().copyOf(32)
        return Base64.getEncoder().encodeToString(header)
    }
    private fun unpack(value:String,target:BuildFamily):Preferences {
        val header=Base64.getDecoder().decode(value)
        require(header.size==32)
        val checked=CardFormat.decode(header.copyOf(8864))
        require(checked.target==target && checked.films.isEmpty())
        return checked.settings
    }

    private data class Receipt(val previous:Int,val expected:Int,val base:Preferences,val sent:Preferences)
    private fun receipt(key:String,target:BuildFamily):Receipt? {
        val text=read(key) ?: return null
        val fields=text.split(' ')
        require(fields.size==4)
        return Receipt(fields[0].toInt(),fields[1].toInt(),unpack(fields[2],target),unpack(fields[3],target))
    }

    /** Called on the transfer worker immediately after verified readback.
     * A detach can cancel delivery of the UI callback without undoing a sync. */
    fun verified(before:Card,after:Card) {
        val key=key(after) ?: return // No cross-session association without a validated card marker.
        require(before.installed && before.drive===after.drive && before.software==after.software &&
            (before.link==null || before.link==after.link))
        val old=requireNotNull(before.config)
        val next=requireNotNull(after.config)
        val previous=runCatching { receipt(key,next.target) }.getOrNull()
            ?.takeIf { before.applied!=true && it.expected==old.fingerprint }
        // Several writes before restarting still share the same last loaded file.
        val prior=previous?.previous ?: requireNotNull(old.fingerprint)
        val base=previous?.base ?: old.settings
        write(key,"$prior "+requireNotNull(next.fingerprint)+" "+pack(base,next.target)+" "+pack(next.settings,next.target))
    }

    fun review(card:Card):SyncReview? {
        val key=key(card) ?: return null
        val cfg=checkNotNull(card.config)
        val pending=try { receipt(key,cfg.target) } catch (_:Exception) {
            return SyncReview(SyncReview.Issue.UNREADABLE)
        } ?: return null
        if(cfg.fingerprint==pending.expected) {
            if(card.lastReport==null && card.startup==null)
                return SyncReview(SyncReview.Issue.UNCONFIRMED)
            if(card.applied==true) {
                // HMST files may contain newer menu edits against this same file.
                write(key,null)
            }
            return null
        }
        if(cfg.fingerprint!=pending.previous) return SyncReview(SyncReview.Issue.DIFFERENT)
        val merged=mergeSettings(pending.base,pending.sent,cfg.settings,cfg.target)
        return SyncReview(SyncReview.Issue.PREVIOUS,
            merged.value.takeIf { card.writable && !merged.conflict && it!=cfg.settings })
    }

    fun dismiss(card:Card) { key(card)?.let { write(it,null) } }
}
