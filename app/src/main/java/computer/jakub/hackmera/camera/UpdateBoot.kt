package computer.jakub.hackmera.camera

/** The log can distinguish the last good startup from an explicit refusal.
 * It cannot identify a card, a module or the camera on its own. */
internal enum class UpdateBoot {
    PREVIOUS, FAILED, LOADED;

    companion object {
        private val header=Regex("""Hackmera ([\w.-]+) v008 at [0-9a-f]{8}""")
        private val failures=setOf(
            "HACKMERA.DAT invalid or missing. Stock mode.",
            "Unexpected firmware. Stock mode."
        )

        fun read(card:Card,previous:Software,target:Software):UpdateBoot {
            check(card.config?.target==BuildFamily.EARLY && card.lastReport==null &&
                card.modifications.warning==null && !card.afterRestore && !card.installing &&
                (card.problem==null || card.problem==STARTUP_MISMATCH))
            val log=card.log
            val first=log.substringBefore("\r\n")
            val version=checkNotNull(header.matchEntire(first)).groupValues[1]
            // v008 main.c and sdk/lib.c truncate HACKLOG and emit exactly
            // these two lines on refusal. Reject fragments and mixed logs.
            if(version==target.version && failures.any { log=="$first\r\n$it\r\n" })
                return FAILED
            val startup=checkNotNull(card.startup)
            check(card.applied==true && startup.family==BuildFamily.EARLY.number)
            // Hybrid modules log a USB session identifier. Earlier web builds
            // have no such line. A broken or missing link must not retire the
            // previous module after a hybrid update.
            if(version==HybridKit.VERSION || version in HybridKit.previousLinks)
                check(startup.link!=null)
            return when {
                startup.identifies(previous) -> PREVIOUS
                startup.identifies(target) -> LOADED
                else -> error("The startup version does not match this transfer.")
            }
        }
    }
}
