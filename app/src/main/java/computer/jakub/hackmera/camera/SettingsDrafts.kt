package computer.jakub.hackmera.camera

/** Keep only changes made on the phone since the last read (or since the
 * reviewed copy was submitted). The result is a draft, never a write. */
internal data class MergedSettings(
    val value:Preferences, val conflict:Boolean=false, val resumed:Boolean=false
)

internal fun mergeSettings(
    base:Preferences,local:Preferences,incoming:Preferences,target:BuildFamily
):MergedSettings {
    var conflict=false
    fun <T> choose(old:T,phone:T,camera:T):T {
        if(phone==old) return camera
        if(camera!=old && camera!=phone) conflict=true
        return phone
    }
    fun bits(old:Int,phone:Int,camera:Int,allowed:Int):Int {
        val changed=(old xor phone) and allowed
        return (camera and changed.inv()) or (phone and changed)
    }
    val stamps=if(base.stamps!=null && local.stamps!=null && incoming.stamps!=null) {
        StampSettings(
            choose(base.stamps.photo,local.stamps.photo,incoming.stamps.photo),
            choose(base.stamps.video,local.stamps.video,incoming.stamps.video),
            choose(base.stamps.order,local.stamps.order,incoming.stamps.order)
        )
    } else incoming.stamps
    val value=incoming.copy(
        start=choose(base.start,local.start,incoming.start),
        flash=choose(base.flash,local.flash,incoming.flash),
        remember=choose(base.remember,local.remember,incoming.remember),
        raw=if(target==BuildFamily.LATE) incoming.raw else choose(base.raw,local.raw,incoming.raw),
        detail=if(target==BuildFamily.LATE) incoming.detail else choose(base.detail,local.detail,incoming.detail),
        // The installed program controls the timing and may lock startup on.
        sounds=bits(base.sounds,local.sounds,incoming.sounds,if(incoming.delayedStartup) 31 else 30),
        filters=bits(base.filters,local.filters,incoming.filters,4094),
        stamps=stamps,
        photoStamp=if(target==BuildFamily.EARLY) choose(base.photoStamp,local.photoStamp,incoming.photoStamp)
            else incoming.photoStamp
    )
    return MergedSettings(value,conflict)
}

/** Session-only edits. A folder URI alone can be reused by a different card.
 * Across attachments also require the validated HMLINK.ID and the same build.
 * Neither identifier is a hardware check or authorization to write. */
internal class SettingsDrafts {
    private data class Key(val drive:String,val marker:String,val software:Software)
    private data class Draft(val base:Preferences,val local:Preferences)
    private val parked=mutableMapOf<Key,Draft>()

    private fun key(card:Card?):Key? {
        if(card==null || !card.installed || !card.writable || card.drive.id.isBlank()) return null
        // inspect() rejects a malformed or duplicate card link before marking the card installed.
        val marker=card.link?.takeIf { it.isNotBlank() } ?: return null
        val software=card.software ?: return null
        if(card.config?.target!=software.family) return null
        return Key(card.drive.id,marker,software)
    }

    fun disconnect(card:Card?,local:Preferences,forget:Boolean) {
        if(forget) {
            parked.clear()
            return
        }
        val id=key(card) ?: return
        val base=checkNotNull(card?.config).settings
        if(local==base) parked.remove(id) else parked[id]=Draft(base,local)
    }

    fun load(previous:Card?,local:Preferences,next:Card,submitted:Preferences?=null):MergedSettings {
        val incoming=next.config?.settings ?: Preferences()
        val incomingKey=key(next)
        if(submitted!=null) {
            // SettingsSync has verified this write and its readback on the
            // original drive. The first successful sync may create HMLINK.ID.
            check(previous!=null && previous.drive===next.drive && previous.installed && next.installed &&
                previous.software==next.software && (previous.link==null || previous.link==next.link)) {
                "The drive changed during sync. Reconnect and verify the settings."
            }
            if(incomingKey!=null) parked.remove(incomingKey)
            return mergeSettings(submitted,local,incoming,checkNotNull(next.config).target)
        }
        if(previous!=null && previous.installed && previous.writable && next.installed && next.writable &&
            previous.drive===next.drive && previous.settingsFingerprint()==next.settingsFingerprint()) {
            // An unchanged scan in the same open session requires no transfer
            // of edits between cards, even before the first sync creates a link.
            return MergedSettings(local)
        }
        disconnect(previous,local,forget=false)
        val pending=incomingKey?.let(parked::remove) ?: return MergedSettings(incoming)
        val merged=mergeSettings(pending.base,pending.local,incoming,checkNotNull(next.config).target)
        return merged.copy(resumed=incomingKey!=key(previous) && merged.value!=incoming)
    }
}
