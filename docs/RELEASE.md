# Android preview 0.1.0-alpha21

**You can try the gallery and film simulation editor without installing anything on the camera.** Android 8 or later is required. USB camera access needs a phone with USB host support, a data cable and permission to use the drive.

This Android preview includes the experimental 0.3.15-dev card extension. Updating the phone app leaves camera software unchanged. The APK contains the loader, extension and hardware reader. It contains no Kodak firmware image. Read [what the hardware check can establish](ORIGINAL.md) before considering any camera software changes.

**First installation or restoration can leave the camera unable to start.** The only intended hardware is SP140A with display ID 0x9109. A first installation can only verify these components after the internal rewrite. Even a camera with the intended components can fail. The [physical tests](COVERAGE.md#hybrid-program-preparation) include a supervised return to Kodak v008 and a successful Hackmera reinstall on the same previously modified camera. We have no first installation result for an untouched factory camera. A successful copy cannot prove startup or guarantee that a computer or card will be able to recover the camera.

## New in alpha21

Android version code 22. Install over the previous signed APK to keep your library and settings. This phone update also includes the rotation changes described below.

- Hackmera rechecks earlier sync warnings when the app starts. A confirmed match clears the warning without saving another copy. You don’t need to tap Retry for these files.
- If the photo or video needs attention, open **Settings → Phone gallery** to review it. Hackmera checks the saved file, its angle and the date in the phone gallery. A failed sync no longer suggests low storage without evidence.

## Earlier additions in alpha20

Android version code 21. The gallery crash fix only needs the phone update. To see rotations on the Charmera, use **Camera → Update** to install card module 0.3.15-dev. This update leaves internal camera software untouched.

- The viewer keeps the selected photo when matching files merge or the timeline changes order.
- Rotations sync to verified JPEGs on a connected Hackmera camera. Offline edits wait until the camera reconnects. Four quarter turns restore the original angle.
- Camera playback reads a small rotation record beside the capture details in HMETA. The JPEG and RAW remain byte-for-byte unchanged. Hackmera also includes rotation records in its card and media backups.

## Earlier additions in alpha19

Android version code 20. No camera update is needed.

- [Set up the phone library](../README.md#keep-your-library-after-reinstalling) before importing. If a camera connects first, manual and automatic imports wait for the library check.
- Recover older JPEGs and videos in Hackmera's albums, including exports from installations that never saved an index in Documents. A verified match reuses the same file when you sync again.
- Deleting a linked phone photo or video in Hackmera also removes it from the local phone gallery. If a file changed or Android denied access, Hackmera reports the problem and stops a paired camera deletion. Google Photos can keep separate cloud copies.
- The gallery keeps verified JPEG + RAW shots together during refresh. Removing the JPEG immediately shows its remaining RAW.
- Moving RAWs now waits for a verified library save before removing camera originals.

## Earlier additions in alpha18

Android version code 19. No camera update is needed.

- **One working file per original.** On Android 10 or later, Hackmera and your phone gallery use the same JPEGs and videos. Hackmera verifies each original before removing a duplicate it created. Edited or unverified copies stay in place.
- **Restore after reinstalling.** If you already allowed access to `Documents/Hackmera`, the upgrade is automatic. Otherwise [set up your library](../README.md#keep-your-library-after-reinstalling) to keep private files after uninstalling. After reinstalling, allow access to the same folder and, if asked, to `Pictures/Hackmera` and `Movies/Hackmera`.
- **Permanent deletion in your phone gallery removes the shared file.** Restore it from that gallery’s Trash while it’s there. Phone files deleted inside Hackmera still go to **Recently deleted** for 30 days.
- **[Mark or unmark videos as NSFW](../README.md#sensitive-photos-and-videos)** individually or alongside photos. Marked videos wait for a tap before playback and stay out of your phone gallery by default.
- **Simpler deletion.** Check the files under each location. A paired RAW or JPEG now needs a separate tick. Hackmera rechecks a matching phone copy before removing the camera file.

## Earlier additions in alpha17

Android version code 18. No camera update is needed.

- On Android 10 or later, JPEGs and videos, including earlier imports, now appear in your phone gallery automatically. **Other apps may back them up online.** RAW files stay private. You decide whether to include photos marked as NSFW.
- Alpha17 kept a private copy of each shared file and moved that copy to Recently deleted after a phone gallery deletion. **Set up or restore** saved an additional copy in Documents/Hackmera. Alpha18 changes how these files are stored and recovered.
- Android can open the detected camera card for approval. Hackmera remembers each authorized card. Use **Forget my Charmera** in Developer settings to repeat setup for one card.
- Remaining shots now show JPEG or JPEG + RAW. Automatic RAW transfer uses the JPEG estimate.

## Earlier additions in alpha16

Android version code 17. No camera update is needed.

- **SWEET NOSTALGY** is the new starter film. It includes the original pixel icon and all 56 controls. Existing saved films and camera selections stay in place.
- Exporting a film as a PNG or backing it up as JSON now takes priority over reconnecting to a remembered camera. This fixes empty files after choosing a save location.
- The project link in About opens [hackmera.jakub.computer](https://hackmera.jakub.computer/).

Use **Settings → App updates → Check now** to check for the release. You choose when to install it.

## Earlier additions in alpha14

Android version code 15. No camera update is needed.

- The public app checks GitHub for [app updates](../README.md#app-updates) and marks Settings with a yellow dot. You choose when to download and install.
- The unsupported hardware screen links to GitHub and email.
- The public download link follows new APKs, including previews.

If you have alpha13 or earlier, download this APK once. In-app checks start with alpha14. For a specific version, use the [release list](https://github.com/ctrlaltjakub/hackmera-android/releases).

## Earlier additions in alpha13

Android version code 14. The app icon shows a close-up of the pixel lens from the Hackmera logo. It also supports themed icons on compatible launchers. The full camera logo stays inside the app. No camera update is needed.

## Earlier additions in alpha12

Android version code 13. **No camera update is needed.**

- Hackmera checks the dates Android indexes for synced photos and videos. On upgrade it repairs dates for verified older gallery copies when sync is on. The original file date is used when there’s no recorded capture time.
- New JPEGs developed from RAW keep the shot’s time when available.
- **Settings → Phone gallery → Review sync issues** identifies each affected file, shows a preview when privacy settings allow it and offers a specific fix. Retry checks only the affected files.
- If you moved a copy to Trash in your gallery, you can leave it there, restore it there and retry, or save a separate copy. Hackmera keeps your private original.

## Earlier additions in alpha11

- On Android 10 or later, Hackmera syncs JPEGs to `Pictures/Hackmera` and videos to `Movies/Hackmera`. Developed JPEGs, rotations, deletions and restores still sync. RAW files stay private in Hackmera.
- When you upgrade, Hackmera moves synced copies from `DCIM/Camera` to the Hackmera folders. It moves only files it can verify against your current phone library.
- The update leaves old RAW copies in your phone gallery. If Hackmera has a record of sharing RAWs, you can tap **Remove old RAW copies** in **Phone gallery** and confirm the one-time cleanup. Before removing a gallery copy, Hackmera verifies the private original, confirms it created the copy and checks that the two files match byte for byte. Private originals stay in Hackmera.
- In **Phone gallery**, tap **How to show photos in Google Photos** for help finding the Hackmera folder and checking which files appear in the main Photos view. Google Photos controls these settings. See the [phone gallery guide](../README.md#phone-gallery) for the steps.

## Earlier additions in alpha10

- **[Gallery](../README.md#camera-and-gallery)** combines the phone and camera timelines. A check means both have a verified copy. A camera icon marks files available only on the camera. Tap a date field to change the day, month or year. When deleting a shared shot, choose which copies to remove.
- **Films** automatically imports camera simulations. Tap the film name to choose up to 16 simulations to keep on the camera. Use **⋮** to edit the name and icon, duplicate a film, export it or delete it. Tap **Sync to camera** in the yellow bar to send your selection and camera settings.
- Open a RAW from either device to select the matching recorded film when available. Tap the film icon beside **Change RAW** to compare looks and **Develop** to save a JPEG to Gallery.
- The remaining shot estimate shows **JPEG + RAW** when both formats are enabled. Settings explains why the startup sound is fixed.
- **Sync to camera roll** added existing and new JPEGs and videos to `DCIM/Camera` on Android 10 or later. This included developed JPEGs and imports from backups. If you enabled sharing for new imports in alpha08, use **Sync existing photos and videos** to include earlier imports.

## Fixed in alpha08

**Copy to camera** can now return an automatically moved RAW when its original JPEG is still on the same card. Alpha07 could mistake that JPEG for a different shot using the same number. Hackmera verifies the pair and copies only the missing RAW. The JPEG and its capture settings stay unchanged.

The gallery also remembers the pair if the first settings sync happened while the RAW was on the phone. This prevents a second private copy on the next move.

To keep the RAW on the card after reconnecting, turn off [Move RAWs to this phone](../README.md#automatic-sync). These fixes need only the Android app update.

## Earlier additions in alpha07

- **[Remote](../README.md#remote-control)** opens Quick settings and Gallery on 0.3.11-dev or later. Version 0.3.12-dev handles gaps in file numbering. With 0.3.13-dev you can hold Play for flash in Photo, tap Play for Gallery in Video and press Shutter to close Quick settings. A Fairphone 6 showed the correct paused state, resumed playback and stopped at the thumbnail.
- **Switch to files** at SELECT MODE asks the camera to leave Remote and connect its drive without unplugging. This worked on one Fairphone 6 with 0.3.13-dev. On 0.3.14-dev we left the camera idle at the menu for about three minutes before opening Remote. The same phone then switched to storage without a camera button press. If the camera display is dark at SELECT MODE, tap Up on the camera to wake it. If Android doesn’t see the drive, unplug and reconnect once from the menu.
- **Camera → Saved backups** lists the three newest backups. Tap **Show all** for older archives. Review the date, size and filename before permanently removing a ZIP from this phone. Removing it leaves your camera and imported photos alone.
- Clearing an NSFW mark after an automatic RAW move now checks the saved pair so an old mark won’t return on reconnect.
- The gallery keeps the import status steady while you mark a photo as sensitive. The full photo opens without first flashing a thumbnail. On wider screens, Share sits beside the details. Once all the originals in view are verified on the phone, the batch import button disappears.
- Alpha07 introduced automatic film imports. From alpha10, [importing simulations](../README.md#automatic-sync) is always on. You still choose when to send changes to the camera.
- The [card module](../README.md#camera-software) can copy verified changes between the two file allocation tables on supported FAT32 cards. It cannot repair existing differences. Keep an independent backup.

Early alpha versions below refer to development builds. They may not have corresponding GitHub releases.

## Earlier additions in alpha06

- One gallery thumbnail per verified JPEG and RAW pair. Filter by favourite, camera or look, pinch the grid, scrub through months and share using Android.
- **Delete RAW only** keeps the JPEG. **Recently deleted** keeps phone files for 30 days. Deleting on the camera is permanent.
- **Move RAWs to this phone** is a separate opt-in. The phone copy is checked before removal from the camera. Test with backed-up photos first. Uninstalling removes private phone originals.
- Compare looks on one RAW or test one simulation on up to 12 photos. Save versions, focus on modified controls and save developed copies together. Return JPEGs to the camera manually without overwriting existing shots.
- Open recent photos and simulations from Camera. Review unsynced changes from the other tabs. Settings separates phone options from connected camera controls.

## Earlier additions in alpha05

- **Gallery** can filter by year, month, day or inclusive date range. In landscape, details and controls move beside the photo when space allows. Tap to expand the photo.
- Alpha05 introduced [NSFW marks](../README.md#sensitive-photos-and-videos) for JPEG and RAW photos, individually or in groups. Hackmera hides marked photos until you tap to reveal them. Phone gallery sharing is blocked by default. Camera originals remain visible and unencrypted.
- In **Simulations**, a coloured film icon shows the first letter as you type a name. You can draw an icon before saving and delete individual phone copies from the library. On camera rows, the bin opens a review before removing a copy. Landscape gives the photo or drawing more space.
- **Settings → Appearance** offers System, Light and Dark. The book in **Camera** opens an illustrated guide to camera controls.

## Features retained from earlier previews

Older releases offered a delayed [startup chime](ORIGINAL.md#startup-sound). Existing installations keep their timing. New installations retain the original timing.

The [Remote connection guide](../README.md#remote-control) waits for file transfers to finish before suggesting you unplug. Automatic gallery import and clock sync are separate and start off. Open [File details](../README.md#camera-and-gallery) to compare saved and source dimensions and see capture timing when recorded. Film simulations develop RAW photos. A JPEG can open its verified RAW partner.

## Trying the app

1. If you have the signed `Hackmera-0.1.0-alpha21.apk` and its matching `SHA256SUMS`, verify them as described below before installing the APK on the **phone**. Keep the APK and source archives off the camera card.
2. Open the app and explore the editor. Plug in a camera to try the gallery. Grant USB access and choose the camera drive if prompted.
3. Keep a separate backup of important files. Finish transfers and check that your saved library is **Up to date** before changing app builds. The release signature differs from a local debug build. Android will reject an in-place replacement signed with a different key. Uninstalling or clearing app storage removes internal files, settings and Recently deleted.

## Verify the APK

From the same directory as the APK and its checksum file, run the following commands. Use Android SDK Build Tools 36.1.0 or a compatible version.

```sh
sha256sum -c --ignore-missing SHA256SUMS
"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --print-certs Hackmera-0.1.0-alpha21.apk
```

A valid signature alone does not identify the publisher. Compare the printed SHA-256 certificate fingerprint with the expected release fingerprint below.

```
999bb4ebe6e54a33d8418de59617bad0cfe576630f9ea2cce4d69408cb999e3e
```

## Build and inspect

Use the versions in [Build and test](../README.md#build-and-test). Set `ANDROID_HOME` and install the listed SDK and NDK. Optional local camera fixtures are described in [Coverage](COVERAGE.md). Tests that need them skip when they are absent.

```sh
./gradlew testDebugUnitTest lintRelease assembleRelease
```

The resulting `app/build/outputs/apk/release/app-release-unsigned.apk` needs a local signing key for installation. Keep your key private. Your own build will have a different signature.

For an independent check, use a sibling [hackmera-firmware](https://github.com/ctrlaltjakub/hackmera-firmware) checkout matching 0.3.15-dev. Follow **Verify the three Android package assets** in its `hybrid/README.md`. Run this from the matching Android source tree on Linux, using the signed APK.

```sh
python3 tools/check-package.py Hackmera-0.1.0-alpha21.apk ../hackmera-firmware \
  --build-tools "$ANDROID_HOME/build-tools/36.1.0" --signed
```

This compares the camera modules, app assets and licence notices with the source trees. It also checks the app ID, SDK range, four native architectures, the absence of the debuggable flag and the Android signature. Compare the printed certificate fingerprint above. These checks cover packaging. Camera behavior and release test limits are documented separately in [Coverage](COVERAGE.md).
