package computer.jakub.hackmera.camera

/** Describes the supplied program only. ORIGINAL is the specific v008 reference. */
internal enum class ProgramIdentity { ORIGINAL, HACKMERA, OTHER_MOD, UNKNOWN }

/** Files can outlive a restore or travel between cameras. Even a known module
 * identifies only that file. No result here establishes hardware or permits a write. */
internal class ModificationEvidence private constructor(
    val otherTraces: List<String>,
    val unknownModule: Boolean,
    val hackmera: Software?
) {
    val warning: String? get() = buildList {
        if (unknownModule) add("Hackmera couldn’t verify HACK.BIN. It may be incomplete or from another project.")
        if (otherTraces.isNotEmpty()) {
            add("Possible traces of another camera modification (${otherTraces.joinToString(limit=3, truncated="…")}).")
            when {
                "SUPPORT/MONOTAB.BIN" in otherTraces || RAW in otherTraces ->
                    add("Charmera RAW uses this name for a different camera build.")
                FILM in otherTraces -> add("The installer name matches Charmera Film Mods.")
                otherTraces.any { it in toolkit } -> add("An installer name matches Charmera Toolkit.")
            }
            add("These files may be left over from earlier use or another camera.")
        }
    }.joinToString(" ").ifEmpty { null }

    companion object {
        // Published names are weak card clues. Only a matching SHA-256 identifies a program.
        // Hyperlite-Media/charmera-film-mods a18139c, docs/INSTALL.txt (name only).
        private const val FILM = "JH_5408202511041200_0852BD83.BIN"
        private const val RAW = "JH_5408200001010001_06740348.BIN"

        // daemond-dev/charmera-toolkit de8b1f3, charmera_toolkit/recipes.json.
        // Exact names and hashes from builds with nonempty mods. Omit stock packages.
        private val toolkit = mapOf(
            "JH_5408202611082300_0F065C4D.BIN" to "6a7aa6d66914805e741d7da3ae743a5250f0f1ef90622b3acc9da4bb75d2547b",
            "JH_5408202611082300_0FB74B1C.BIN" to "02e2729cffa4dd835f2b138b4ff4df9be89baecfb96f473665dc4b3411e7d2d5",
            "JH_5408202611110023_0F061F28.BIN" to "f0cced2e9cb2c1925d6d20bc54c8002c1543f9710bf5ab90032db316572507b2",
            "JH_5408202611110023_0FB70DF7.BIN" to "554d3c2fb69185df5020c5521eaaf02f59d9282d51a1384c56a91aec586f1466",
            "JH_5408202611170027_0F0651D9.BIN" to "65f6eee95fb7c237aafa7920215e09780f21274fd47c343d4dfb5d69e046289e",
            "JH_5408202611170027_0FB740A8.BIN" to "3454f333f499c57ac09aa25f258c8e464027c1ebea5e0c4c6fae8c1fffed3ed5",
            "JH_5408202611120024_0F0613AC.BIN" to "0919c5d857f855b11424407211a132ac61f4c91852e01af583bd6b76c85b1c69",
            "JH_5408202611120024_0FB7027B.BIN" to "8a46998f48410b1f03f4e6f9231b6896757f106b4d4d6854b8cce4fbd6e2dc5b",
            "JH_5408202611130025_0FA3BF37.BIN" to "a5495ef4a7ab73e95e7f32351c7dca5dcfaa6d3c51f29860c017f547bbe1d3d0",
            "JH_5408202611130025_0FB76FE9.BIN" to "bb0c826e4c5e27d5183b6a4e67d45434cc0d6196f8d0f914b396fb42ae0bd36a",
            "JH_5408202611170027_0FA396E1.BIN" to "035ff691a9ef3a80b637c426aef99ba349b06f579d8aa7359dd31bb3cead5934",
            "JH_5408202611170027_0FB74793.BIN" to "50b612be90881d21188b168c15a65e24ddcb147492dac2d24793a0e3e41c1408",
            "JH_5408202611170027_0FA3C17E.BIN" to "a2457d82a039693e37c7f00f520f66d1cf97ed7d27d3a1c976f88fe7d3ec6e0f",
            "JH_5408202611170027_0FB77230.BIN" to "764bddccf8e6fae111d1445b7a5a5639211605efecfc4ec30f59ffaea1f1b5a8",
            "JH_5408202611170027_0FA3CED4.BIN" to "750359d28233f1fa0b421367c927bf4762bef73b06ff35b5e2c9cc7c8bc9eecb",
            "JH_5408202611170027_0FB77F86.BIN" to "029b3df3756d549c1de605da83ee1590f4270b83051215e7d8dfebc5ae098740",
            "JH_5408202611130026_0FA38C7C.BIN" to "617770c3f3c9d880f93f06043090d3d07909c845633ca08e9c183deb44fa06d2",
            "JH_5408202611130026_0FB73D2E.BIN" to "be3cb3ec0ed062c0772aaf2ecb9c1c80000b64e6ac8da11cd649ebde80719738",
            "JH_5408202611170027_0FA3B719.BIN" to "8468ae9eba3209e7fe5ca4c69f65395d11943cbd823f0da3675ce80dbb25b18a",
            "JH_5408202611170027_0FB767CB.BIN" to "e34ab4469d4b894737070cd41c53b07192e14f7c1f1eb4bc93260ac850f4f686",
            "JH_5408202611170027_0FA3C46F.BIN" to "3ab7fa3c8c1736ec04fe0bfd9d1c0e0281ef2174c0357cf2470ff3e661b3310c",
            "JH_5408202611170027_0FB77521.BIN" to "af44488707df90c05391e4d9905b73b46c076daa10e6562e94fea6f7652d8204",
            "JH_5408202611170027_0FA38EC3.BIN" to "8b81d43ec73fb61d63177eeedca8ee408b1ce24686cd95ae643c6266655a8d72",
            "JH_5408202611170027_0FB73F75.BIN" to "520d634889970a1a45050c0ae01408730ce4c66e4dd118535aa46b0520ff7671",
            "JH_5408202611170027_0FA39C19.BIN" to "5641464695fe79c81ef0524de719b656efffe0f45654bd9cfdfde0227cbd08d0",
            "JH_5408202611170027_0FB74CCB.BIN" to "bc2f136f2e2dab90c9eb2ab4b330e3a4e2795ec9a317f55291afc07316814e3b",
            "JH_5408202611170027_0FA3C6B6.BIN" to "9ded69d645288af9f034f91fadee57e937ba6f083e3e9872a40ea17bd0b44abb",
            "JH_5408202611170027_0FB77768.BIN" to "162e6d1fd4cc01a1206bf0e8bf2b2c45a44a36fe24003d521105e9a49226dda3",
            "JH_5408202611170027_0FA3845E.BIN" to "9e4c02f1963f520cf2e64d2a63fc61bb15ce722531d5b9f40abec6b99e54a2c4",
            "JH_5408202611170027_0FB73510.BIN" to "5f62a784419bc612bfeeee95674f6dd9e39aa098e5b1f99c467891805ad0dade",
            "JH_5408202611170027_0FA391B4.BIN" to "53f007b2b14c8227d932758abb5e017a5e0aa6214fd35c44f3ce63cc8678faa2",
            "JH_5408202611170027_0FB74266.BIN" to "f3900b9f45128923550e83fb9d2d7494bd7d452b8247060621350628b66463c9",
            "JH_5408202611170027_0FA3BC51.BIN" to "c2c9eedfd3968b8cc7c6652ccdb30e1f2974535a51861f49493e8bd67d3ac93b",
            "JH_5408202611170027_0FB76D03.BIN" to "5eab4925057a1151f11cb38b1b963c38a71618164b8cb7626a15aeb7ba1554e5",
            "JH_5408202611170027_0FA393FB.BIN" to "50fa88bd18c8a4b0419b618b60f5d26a71d2aa7cd346ff3984bc6b6ac5cd074b",
            "JH_5408202611170027_0FB744AD.BIN" to "db890f7d273ea27ea47a96ca063478b6892194a868fe68faf2079e28279f5c25",
            "JH_5408202611170027_0FA38996.BIN" to "108af2997b108a05f8edc72a339705e77170061c042eb3b30857ff641b266968",
            "JH_5408202611170027_0FB73A48.BIN" to "89d8b61e8e01e7e89807c766e01e6106eb589b4f927f69b9e50b3286430c0639"
        )

        private val packages = toolkit + mapOf(
            // filmicgaze/charmera-raw d4cfe7a, firmware/README.md
            RAW to "cd8d50d034086c71feeec34eb1dc854fc0f7f729ca4255f4450d084baebda8f0",
            // Demon0H/charmera-more-pixel-filters 7c36d2e, firmware/{modified/SHA256SUMS,bridge/manifest.json}
            "JH_5408202611130001_0F14583C.BIN" to "23704722a192371387c69ce5317ab6c28177316e129b317d88db7b3438a95053",
            "JH_5408202611280001_0FC56E6B.BIN" to "9c3b2d389ec1968cae8a53c19f34be2d033b73114476443af90d1aabdeb8469f",
            "JH_5408202611020010_0F065D54.BIN" to "af8d0870607bc681ac1f5e858bb827a96255db41bbe9afb3578af33cf6e5cc0d",
            // daemond-dev/charmera-toolkit de8b1f3, docs/13-PHASE1-REPORT.md (webcam, super, ChromaCrank)
            "JH_5408202610261351_0F065EB9.BIN" to "3a89359096eb59f53e57fc1eb0c89c4f6193f71621e6b7ae1a063e245985ae6f",
            "JH_5408202610211859_0F069EA4.BIN" to "5b7d1c467ac51ba1b7f1fbcb9dff8c0a5a176f6646f5a68402eacab9f22117a1",
            "JH_5408202611021513_0EFA893C.BIN" to "ca8ac1a01b513998cfdd7f2f8aa9f79d6f3bc38ef9efdaf63c48395feedf5b06"
        )

        // A full card backup can preserve these as data without copying an installer.
        val supportFiles = setOf(
            // Charmera EX and EX RAW+ HACK.INI, mods/film.c. RAWPAIR.TXT is shared with Hackmera.
            "HACK.INI", "HACKEDGE.TXT", "HACKKEYS.TXT", "HACKTIME.TXT", "LASTFILM.DAT",
            // Charmera Toolkit docs/07-USAGE.md and Charmera RAW firmware/README.md.
            "SENSOR.TXT", "SUPPORT/MONOTAB.BIN"
        )

        private val traces = packages.keys + FILM + supportFiles

        /** Pass the release found by hashing HACK.BIN, never a version parsed from a log. */
        fun card(entries: Collection<Entry>, software: Software? = null, log: String = ""): ModificationEvidence {
            // Charmera EX and charmera-film-mods, mods/main.c. The log name alone is shared.
            val foreignLog = log.startsWith("Charmera EX ") || log.startsWith("Charmera mods, loaded at 0x")
            val found = sortedSetOf<String>()
            var module = false
            for (file in entries) {
                if (file.directory) continue
                when (file.key) {
                    "HACK.BIN" -> module = true
                    "HACKLOG.TXT" -> if (foreignLog) found.add(file.key)
                    in traces -> found.add(file.key)
                }
            }
            val known = software?.takeIf { module && it.family != BuildFamily.UNSPECIFIED }
            return ModificationEvidence(found.toList(), module && known == null, known)
        }

        internal fun identity(sha256: String): ProgramIdentity = when (sha256) {
            OriginalProgram.DIGEST -> ProgramIdentity.ORIGINAL
            HybridKit.DEFAULT, HybridKit.DELAYED -> ProgramIdentity.HACKMERA
            in packages.values -> ProgramIdentity.OTHER_MOD
            else -> ProgramIdentity.UNKNOWN
        }

        /** Use the installed-program check for full backups. A package can
         * extend into space that holds private settings on a running camera. */
        fun image(bytes: ByteArray): ProgramIdentity = when (bytes.size) {
            0x100000, OriginalProgram.LENGTH, 0x1e0000 -> identity(bytes.sha256())
            OriginalProgram.CHIP -> InstalledProgram.identify(bytes)
            else -> ProgramIdentity.UNKNOWN
        }
    }
}
