package computer.jakub.hackmera.camera

/** A single successful boot, independent of which module is on the card now.
 * An update can replace the module before it has ever run. Never assemble
 * a confirmation from parts of two different startups. */
internal data class StartupLog(
    val version:String, val family:Int, val fingerprint:Int?, val films:Int, val link:String?,
    val delayedStartup:Boolean?
) {
    fun identifies(software:Software)=version==software.version && family==software.family.number

    companion object {
        private val header=Regex("""Hackmera ([\w.-]+) v(008|012) at [0-9a-f]{8}""")
        private val applied=Regex("""Applied config ([a-f0-9]{8})\.""")
        private val ready=Regex("""Ready\. Films (\d{1,2})\.(?: RAW support [01]\.(?: Startup [012]\.)?)?""")
        private val linkLine=Regex("""Link ([a-f0-9]{8})\.""")
        private val sound=Regex("""Sensor family SP140A\. Deferred power sound ([01])\.""")

        // The v008 program reports its own timing between Applied and Ready.
        // A missing or ambiguous optional field must not change boot validation.
        private fun timing(lines:List<String>,version:String):Boolean? {
            val i=lines.indices.singleOrNull {
                lines[it].contains("Sensor family",true) || lines[it].contains("Deferred power sound",true)
            } ?: return null
            if(i==0 || i==lines.lastIndex || !applied.matches(lines[i-1]) || !ready.matches(lines[i+1])) return null
            if((version==HybridKit.VERSION || version in HybridKit.previousLinks) &&
                (1 until i-1).none { linkLine.matches(lines[it]) }) return null
            return sound.matchEntire(lines[i])?.let { it.groupValues[1]=="1" }
        }

        fun read(log:String):StartupLog? {
            // A successful fixed-size log can have trailing space padding.
            // Ignore unrelated diagnostics such as the first button press.
            val text=log.trimEnd(' ')
            if(!text.endsWith("\r\n") || "Stock mode." in text || '\u0000' in text) return null
            val lines=text.lines()
            val first=header.matchEntire(lines.first())?.groupValues ?: return null
            // The first web releases identified themselves but never logged
            // a config fingerprint. They can still be displayed on a card.
            val earlyWeb=first[1] in setOf("0.2.0-dev","0.2.1-dev","0.2.2-dev","0.2.3-dev")
            var config:Int?=null
            var films:Int?=null
            var link:String?=null
            for(i in 1 until lines.size) {
                val line=lines[i].trimStart()
                when {
                    line.startsWith("Hackmera ") -> return null
                    line.startsWith("Link") -> {
                        if(link!=null) return null
                        link=linkLine.matchEntire(line)?.groupValues?.get(1) ?: return null
                        if(link=="00000000") return null
                    }
                    line.startsWith("Applied config") -> {
                        if(config!=null || films!=null || earlyWeb) return null
                        config=applied.matchEntire(line)?.groupValues?.get(1)?.toUInt(16)?.toInt() ?: return null
                    }
                    line.startsWith("Ready") -> {
                        if(films!=null || (config==null && !earlyWeb)) return null
                        films=ready.matchEntire(line)?.groupValues?.get(1)?.toInt() ?: return null
                    }
                }
            }
            return StartupLog(first[1],first[2].toInt(),config,films ?: return null,link,timing(lines,first[1]))
        }
    }
}
