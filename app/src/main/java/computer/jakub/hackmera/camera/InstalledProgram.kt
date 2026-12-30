package computer.jakub.hackmera.camera

import java.security.MessageDigest

/** Recognition of a completed chip snapshot only. The caller must separately verify
 * the snapshot receipt and current camera. No match grants permission to restore. */
internal object InstalledProgram {
    enum class Match(val identity:ProgramIdentity) {
        ORIGINAL(ProgramIdentity.ORIGINAL),
        HACKMERA(ProgramIdentity.HACKMERA),
        WEB_SOUNDS(ProgramIdentity.HACKMERA),
        EARLY_WEB(ProgramIdentity.HACKMERA),
        LAB(ProgramIdentity.UNKNOWN),
        OTHER_MOD(ProgramIdentity.OTHER_MOD),
        UNKNOWN(ProgramIdentity.UNKNOWN)
    }

    // A card can move between cameras. A previous backup can explain
    // why a fresh check is warranted, never authorize a firmware change.
    internal fun historyWarning(previous:Match?,liveMatch:Boolean):String? {
        if(liveMatch) return null
        val finding=when(previous) {
            Match.OTHER_MOD -> "The last verified backup on this phone contained another modification."
            Match.UNKNOWN -> "The last verified backup contained software we didn’t recognize."
            Match.ORIGINAL -> "The last verified backup contained original Kodak v008 despite the Hackmera files on this card."
            else -> return null
        }
        return "$finding This card can move between cameras. Check the connected camera again with software backup enabled."
    }

    private const val SETTINGS=0x170000
    private const val DIAGNOSTIC="2447244ada4a993e2563a58017d21cbb1007b0e0f9e561a711475cdf0c824da0"

    // SHA-256 up to the settings bank, after checking the whole published file
    // against ModificationEvidence. Never include a user's settings or photos.
    private val otherPrograms=setOf(
        // Demon0H/charmera-more-pixel-filters 7c36d2e, bridge and both modified images.
        "6d02b8620eecd3787c63d08ae6d876cc46e052cd0c385870700c47ba2d8ae80e",
        "6cd6d9236dc88ab3185660bd52300297635f94330d82252a13a5ca184b22ef81",
        "f2b55c2e8ade8c56610f37b389c49d4caa63e1f38311aa5f7efaa2b32408f4c0",
        // benbadio/keychain-camera-plus 209c25a, release/super and release/webcam.
        "b3743a26f70618dc19b3f14cb5e84bb6ee93c0509b26e0f64aa4c4b30711ebbc",
        "c3e383eedbd2dbc578f83b776f1f7c9a273947879054660a1a44094bb574614a"
    )

    private class Sound(val start:Int,val size:Int,val rate:Int,val bits:Int,val stock:String)
    // web/model.js soundSlots, sorted by position. Factory padding is part of each
    // slot's reference hash. Web replacements must instead have zero padding.
    private val sounds=listOf(
        Sound(0x121e00,4096,11025,16,"cc8744164fb097823a6f3b53b0ede632ff525a0b63c8941a83af0e8c6c821ddb"),
        Sound(0x123200,2048,8000,8,"65deea8e9b5b43b88db206e1b1706b980398ba8da41aafa26ed863079fd303ee"),
        Sound(0x15fc00,5632,11025,8,"a62c0bc6f3700e617b09f68923d51725654d8b7fa634c5352881ce49c63376ab"),
        Sound(0x162400,8704,8000,8,"440e6990a611d9cb004214b46a1bfd3cd8a9977cfa77aea7ba3828937a12a9b0"),
        Sound(0x164600,6144,8000,8,"28fe20d75c90aeeb9be1ff1d31431ac364bdd60b4d4567abf233b666d2dce41a")
    )

    private fun ByteArray.hash(length:Int,start:Int=0) = MessageDigest.getInstance("SHA-256").apply {
        update(this@hash,start,length)
    }.digest().hex()

    // web/kit.js makeWav and pack. Require a complete mono PCM stream entirely
    // within the designated slot. Check the unsigned length before narrowing.
    internal fun validSounds(image:ByteArray):Boolean {
        if(image.size!=OriginalProgram.CHIP) return false
        val b=image.le()
        return sounds.all { slot ->
            val at=slot.start
            if(image.hash(slot.size,at)==slot.stock) return@all true
            val bytes=b.u32(at+40)
            val step=slot.bits/8
            bytes in 1L..(slot.size-44).toLong() && bytes%step==0L &&
                image.decodeToString(at,at+4)=="RIFF" && b.u32(at+4)==bytes+36 &&
                image.decodeToString(at+8,at+16)=="WAVEfmt " && b.u32(at+16)==16L &&
                b.u16(at+20)==1 && b.u16(at+22)==1 && b.getInt(at+24)==slot.rate &&
                b.getInt(at+28)==slot.rate*step && b.u16(at+32)==step && b.u16(at+34)==slot.bits &&
                image.decodeToString(at+36,at+40)=="data" &&
                (at+44+bytes.toInt() until at+slot.size).all { image[it]==0.toByte() }
        }
    }

    private fun web(image:ByteArray):Match {
        val sha=MessageDigest.getInstance("SHA-256")
        var start=0
        for(slot in sounds) {
            sha.update(image,start,slot.start-start)
            start=slot.start+slot.size
        }
        sha.update(image,start,OriginalProgram.LENGTH-start)
        // v008 output of web/kit.js pack (normal and delayed startup), with
        // only the five slots omitted. Code, loader, stamp and logo all count.
        val match=when(sha.digest().hex()) {
            // 8509b2d and later
            "8d38ba3cdcc480c0b27184742afa9989f4b72f0af03b769ed327761f5b8a5ceb",
            "df3ef739696752c02e8ffda72d566a2417f4ff9061b10040537795fe03e277d5" -> Match.WEB_SOUNDS
            // 4fc487b, before the clock change
            "aaebc89339b9f69060848e6cf548f79c634b4ce1d0a60ccc63e0ae0cba99433f",
            "6d5a4924e8efaa2f0ce133c63757e0f60e306e2a4ab6d058b4dfcdcc0983e2cc" -> Match.EARLY_WEB
            else -> return Match.UNKNOWN
        }
        return if(validSounds(image)) match else Match.UNKNOWN
    }

    internal fun exactV008(digest:String):Match = when(digest) {
        OriginalProgram.DIGEST -> Match.ORIGINAL
        HybridKit.DEFAULT,HybridKit.DELAYED -> Match.HACKMERA
        DIAGNOSTIC -> Match.LAB
        else -> Match.UNKNOWN
    }

    fun classify(image:ByteArray):Match {
        if(image.size!=OriginalProgram.CHIP) return Match.UNKNOWN
        if((OriginalProgram.LENGTH until SETTINGS).all { image[it]==(-1).toByte() }) {
            val exact=exactV008(image.hash(OriginalProgram.LENGTH))
            if(exact!=Match.UNKNOWN) return exact
            val modified=web(image)
            if(modified!=Match.UNKNOWN) return modified
        }
        // Charmera RAW ships an exact 1 MiB program. For longer third-party
        // updates use independently verified program-area fingerprints only.
        if(ModificationEvidence.identity(image.hash(0x100000))==ProgramIdentity.OTHER_MOD ||
            image.hash(SETTINGS) in otherPrograms) return Match.OTHER_MOD
        return Match.UNKNOWN
    }

    fun identify(image:ByteArray):ProgramIdentity = classify(image).identity
}
