package computer.jakub.hackmera

import computer.jakub.hackmera.media.*
import org.junit.Assert.*
import org.junit.Test

class GalleryRecoveryTest {
    private val tree="content://com.android.externalstorage.documents/tree/primary%3APictures"
    private val doc="/document/primary%3APictures%2FHackmera%2F"
    private val name="PICT0105 (1).jpg"
    private val uri=tree+doc+"PICT0105%20(1).jpg"

    @Test fun androidTrashPathMatchesOnlyTheTrashedRowInTheSameAlbum() {
        val folder="Pictures/Hackmera"
        val trash=".trash-storage/$folder/"
        assertTrue(albumLocation(trash,folder,true))
        assertTrue(albumLocation("$folder/",folder,true))
        assertTrue(albumLocation("$folder/",folder,false))
        assertFalse(albumLocation(trash,folder,false))
        assertFalse(albumLocation(trash,"Movies/Hackmera",true))
        assertFalse(albumLocation("other/$folder/",folder,true))
    }

    @Test fun onlyDirectHackmeraFilesOfTheRightTypeAreRecoveryCandidates() {
        assertEquals("PICT0001.JPG",albumOriginal("PICT0001 (11).JPG",false))
        assertEquals("MOVI0123.avi",albumOriginal("MOVI0123 (2).avi",true))
        assertEquals("PICT0123.mp4",albumOriginal("PICT0123.mp4",true))
        for(other in listOf(".trashed-PICT0001.jpg","PICT0001.dng","PICT0001 (0).jpg","MOVI1234.jpg",
            "PICT0001.avi","../PICT0001.jpg","PICT0001.jpg/..","PICT00012.jpg","PICT0001-edit.jpg"))
            assertNull(other,albumOriginal(other,false))
        assertNull(albumOriginal(name,true))
    }

    @Test fun sharedLinksCannotPointToADifferentFolderVolumeOrFilename() {
        val patch=OriginalPatch(0,byteArrayOf(),1111,"f".repeat(64))
        for(path in listOf(uri,tree+"%2FHackmera"+uri.removePrefix(tree))) {
            val file=PhonePayload.PublicFile(path,name,false,patch)
            assertEquals(file,PhonePayload.PublicFile.read(file.json()))
            assertFalse(galleryDocument(path,true))
        }
        for(bad in listOf(uri.replace("Pictures","DCIM"),uri.replace("primary","0000-0000"),
            uri.replace("Hackmera","Other"),uri.replace("0105","0106"),uri.replace("%20","%2F"),
            uri.replace("externalstorage","anywhere"),uri+"?query",uri+"%2F..",uri+"#frag"))
            assertThrows(IllegalArgumentException::class.java) {
                PhonePayload.PublicFile(bad,name,false,patch)
            }
    }
}
