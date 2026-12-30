package computer.jakub.hackmera.camera

import java.util.UUID

/** Two independent slots, alternating by revision. The camera confirms the
 * fingerprint it actually applied when next entering USB storage mode. */
internal data class NativeSettings(val report: CameraReport,val selected:CardFormat,val slot:Int) {
    companion object {
        val receipts=listOf("HMUSB0.ID","HMUSB1.ID")
        val configs=listOf("HMSET0.CFG","HMSET1.CFG")
        val names=receipts+configs
        private fun revision(slot:Int,raw:ByteArray,states:List<ByteArray> = emptyList()):CardFormat {
            val value=CardFormat.decode(raw,states)
            require(value.target==BuildFamily.UNSPECIFIED && value.settings.stamps!=null &&
                value.settings.delayedStartup && (value.generation and 1)==slot)
            return value
        }

        fun read(index:Map<String,Entry>,states:List<ByteArray>,load:(String,Int)->ByteArray?):NativeSettings? {
            if(names.none(index::containsKey)) return null
            val history=receipts.mapIndexedNotNull { slot,name ->
                val data=load(name,64) ?: return@mapIndexedNotNull null
                CameraReport.read(data).also {
                    require(it.sequence!=0L && (it.sequence.toInt() and 1)==slot && it.firstYear==null && it.receipt==0)
                }
            }
            val report=history.reduce { a,b -> if((b.sequence-a.sequence).toInt()>0) b else a }
            val choices=configs.mapIndexedNotNull { slot,name ->
                val data=load(name,9504) ?: return@mapIndexedNotNull null
                val value=revision(slot,data,states)
                slot to value
            }
            require(choices.any {it.second.fingerprint==report.applied}) { "The last USB report belongs to different settings." }
            val newest=choices.reduce { a,b ->
                when((b.second.generation-a.second.generation) and 255) {
                    1 -> b
                    255 -> a
                    else -> error("Settings have conflicting revisions.")
                }
            }
            return NativeSettings(report,newest.second,newest.first)
        }

        fun publish(original:Card,proposed:ByteArray,releases:ReleaseIndex):Card {
            val source=original.drive
            val report=requireNotNull(original.lastReport)
            val selected=requireNotNull(original.slot)
            val chosen=if(original.applied==true) selected else 1-selected
            val oldName=configs[chosen]
            val target=configs[1-chosen]
            val expected=revision(1-chosen,proposed)
            require(original.config!=null && report.confirmed && report.responding && !report.protected)
            val old=source.read(original.index.getValue(oldName),9504)
            require(revision(chosen,old).fingerprint==report.applied)
            val inactive=original.index[target]?.let {source.read(it,9504)}
            if(inactive!=null) revision(1-chosen,inactive)
            fun match(name:String,bytes:ByteArray):Entry {
                val entry=checkNotNull(source.lookup(null,name)) { "The camera was disconnected." }
                check(source.read(entry,bytes.size).contentEquals(bytes)) { "The camera changed during sync." }
                return entry
            }
            fun verify() {
                val next=inspect(source,releases)
                check(next.writable && next.settingsFingerprint()==original.settingsFingerprint()) {
                    "The settings changed. Refresh the camera and review them."
                }
                match(oldName,old)
            }
            verify()
            val name="HN"+UUID.randomUUID().toString().take(6).uppercase(java.util.Locale.ROOT)+".TMP"
            val stage=source.create(null,name)
            try {
                source.writeNew(stage) { it.write(proposed) }
                match(name,proposed)
                verify()
                if(inactive!=null) source.delete(match(target,inactive))
                match(oldName,old)
                source.rename(match(name,proposed),target)
                match(target,proposed)
                match(oldName,old)
                val result=inspect(source,releases)
                check(result.installed && result.slot==1-chosen && result.config?.fingerprint==expected.fingerprint &&
                    result.lastReport==report && result.link==original.link)
                return result
            } catch(failure:Exception) {
                // Only remove an exact uncommitted copy from this operation.
                runCatching { match(oldName,old);source.delete(match(name,proposed)) }
                throw failure
            }
        }
    }
}
