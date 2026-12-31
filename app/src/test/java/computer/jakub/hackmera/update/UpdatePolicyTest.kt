package computer.jakub.hackmera.update

import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    private val current="0.1.0-alpha13"
    private val newer="0.1.0-alpha14"
    private val apk=ApkIdentity("computer.jakub.hackmera",current,14,setOf("installed-certificate"),26)
    private val next=apk.copy(version=newer,code=15)

    @Test fun checkOncePerDayUnlessTheVersionOrClockChanges() {
        val now=1_700_000_000_000L
        assertTrue(dueForCheck(current,null,0,now))
        assertFalse(dueForCheck(current,current,now,now))
        assertFalse(dueForCheck(current,current,now,now+86_399_999))
        assertTrue(dueForCheck(current,current,now,now+86_400_000))
        assertTrue(dueForCheck(newer,current,now,now+1))
        assertTrue(dueForCheck(current,current,now,now-1))
    }

    @Test fun aSavedOfferSurvivesRestartButCannotAdvertiseAnInstalledOrOlderVersion() {
        val release=AppRelease(newer,"https://example.invalid","0".repeat(64),100,"Details")
        val saved=release.saved()
        assertEquals(release,cachedOffer(saved,current))
        assertNull(cachedOffer(saved,newer))
        assertNull(cachedOffer(saved,"0.1.0"))
        assertNull(cachedOffer(null,current))
        assertNull(cachedOffer("{",current))
        assertNull(cachedOffer("{}",current))
    }

    @Test fun checkPackageAndCurrentSigningKeysBeforeOpeningAndroidInstaller() {
        assertTrue(acceptsUpdate(apk,next,newer,26))
        for(bad in listOf(
            next.copy(packageName="other"),
            next.copy(version=null),
            next.copy(version="0.1.0-alpha15"),
            next.copy(code=13),
            next.copy(code=14),
            next.copy(minimumSdk=27),
            next.copy(signers=setOf("other-certificate")),
            next.copy(signers=apk.signers+"other-certificate"),
            next.copy(signers=emptySet())
        )) assertFalse(acceptsUpdate(apk,bad,newer,26))
        assertFalse(acceptsUpdate(apk.copy(signers=emptySet()),next.copy(signers=emptySet()),newer,36))
        assertFalse(acceptsUpdate(next,apk.copy(code=16),current,36))
    }
}
