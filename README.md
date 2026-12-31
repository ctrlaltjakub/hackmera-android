# Hackmera for Android

A native, offline-first camera library, film simulation editor and card manager for the Charmera. Independent of Kodak, RETO and Generalplus.

**Android preview 0.1.0-alpha12.** You can browse the card, copy photos and videos, make backups and design film simulations without changing the camera’s software. In **Settings → Appearance**, choose **System**, **Light** or **Dark**. Open the info button in Settings for versions, privacy details, credits and licences.

**First installation can permanently disable the camera.** First installation on an untouched factory camera remains untested. A Fairphone 6 restored Kodak v008 on one previously modified camera in a supervised test. The live previews in Photo and Video both worked after restart. We then reinstalled Hackmera on that same camera and confirmed live Photo. We also tested card updates and Remote through 0.3.14-dev on that camera. Read the [installation risks and recovery limits](docs/ORIGINAL.md#experimental-first-installation) before preparing a card.

[Published Android releases](https://github.com/ctrlaltjakub/hackmera-android/releases) · [Verify the APK and signing certificate](docs/RELEASE.md)

<p>
  <img src="docs/screens/guide.png" width="31%" alt="Illustrated guide to the camera buttons">
  <img src="docs/screens/gallery-dark.png" width="31%" alt="Phone gallery timeline with one blurred synthetic image">
  <img src="docs/screens/editor.png" width="31%" alt="Edit a film simulation icon with the Simply 9 palette">
</p>

## Camera and gallery

Connect the camera with its card inside. Choose its drive in Android’s folder picker and grant USB access when prompted. The **Camera** tab shows the running version when available, media counts and free space. Tap the book to browse the illustrated **Camera guide**. Open **Camera details** for hardware checks or to forget a saved drive. For clock sync or instructions for setting the clock manually, go to **Settings → Date and time**.

**Gallery** shows one timeline, newest first. Identical originals on both devices appear once with a check mark. A camera icon means the file is still on the camera only. Files saved only on your phone have no location badge. Tap the sort arrow to reverse the order.

Open the calendar to filter by date. Both dates start on today in your phone’s date format. Tap the day, month or year to edit just that part. You can also select a whole month or year. Start with **From** or **To**. The other end follows until you edit it. A range includes both ends. **Date unknown** finds undated files. Combine the date with a media type and filename search. Photos can move to a different day as the gallery finishes reading capture times.

A verified JPEG and RAW pair shares a thumbnail. Pinch the grid to change its density. Drag the month handle through a long timeline, or filter by favourite, camera, filter or simulation. A star stays with the verified shot as you swipe. Swipe down to close a photo at its normal size.

**Share** opens Android’s share menu for one file or a selection. The receiving app gets read access to temporary copies. In the grouped view Share sends the JPEG. Switch to RAW to share the RAW files. Marked private files are blocked from this action.

Tap **Select** or hold a thumbnail to choose files. **Import** saves private phone copies. **Copy to camera** returns eligible originals to a writable card without replacing a different shot. A verified JPEG and RAW pair travels together even when a filter hides one of the files. Check the transfer count before starting.

If Hackmera automatically moved a RAW to your phone and left its JPEG on the card, you can copy the RAW back. Turn off **Settings → When connected → Move RAWs to this phone** to keep it on the card after reconnecting. In **Gallery**, select the RAW and choose **Copy to camera**. Hackmera checks the original pair and leaves the JPEG and its capture settings unchanged.

Swipe to browse. Double-tap or pinch to zoom, then drag to pan. Tap a photo to toggle full screen. In landscape, details sit beside the image when space allows. **File details** shows exposure information and recorded settings when available. **Recorded adjustments** shows changes from the defaults at capture time. Rotating a photo also rotates its verified partner in Hackmera. **Save original**, card backups and copies back to the camera leave the image bytes unchanged.

### Automatic sync

First give Android access to the camera drive. Open **Settings → When connected** to choose what happens on connection. Films from a supported Hackmera camera are always added to your phone. The following options are off by default.

- **Auto-sync gallery** copies new originals into the private phone library. With RAW moves off, everything stays on the camera.
- **Move RAWs to this phone** applies to all eligible RAWs on each connection, including photos you already imported. It works even when gallery sync is off. Open Hackmera before connecting the camera. Allow USB access. The app must see the camera drive arrive and confirm a supported Hackmera startup over USB. Ambiguous drives or a phone’s other removable SD card can prevent automatic moves. Hackmera reads the RAW, verifies that the private phone copy opens and matches every byte, then removes only that RAW from the camera card. Wait until the operation finishes before unplugging. A previously deleted phone RAW is skipped. JPEGs, videos and photo records stay on the card. Only use this option if you accept that **the phone may have the only remaining RAW**. Back up files you want to keep before uninstalling or clearing app data.
- **Auto-sync date and time** sets the clock on supported cameras with a verified live connection.

Open **Films** and tap the current film name. Each switch chooses whether that film belongs on the connected camera. The count shows how many of the 16 slots you’ve selected. Turn a switch off to keep that film only on the phone. Use **⋮** to change its position, export it or delete it.

Changes to selected films and camera settings appear in one yellow bar. Tap **Sync to camera** once. Leave the camera connected until verification finishes, then restart it to use the changes. Edits to phone-only films stay on the phone.

If Android can read a supported Hackmera card but cannot write to it, look for **Settings → Export settings ZIP**. Save the ZIP to the phone. On a computer, extract it, keep a copy of the old `HACKMERA.DAT` and replace only that file beside DCIM. Wait for copying to finish. Restart and reconnect the camera, then choose **Settings → Check copy**. This compares the exact file and checks whether the camera reported loading it. The ZIP contains settings and your chosen simulations only.

### Try the camera screens

At the bottom of **Settings**, expand **Developer settings** and choose **Simulate a connection**. Search for a scenario such as an unsupported camera, an available update or an interrupted copy. The preview uses sample data. Its buttons only change the simulation. Use **Reset** to start the scenario again or exit to return to the real app.

### Deleting photos and videos

Open a shot or hold a thumbnail to select several. **Delete RAW only** keeps the JPEG and its capture settings. The regular bin includes verified JPEG and RAW partners. When matching originals exist in both places, choose **Phone only**, **Camera only** or **Both**. Check the files listed under each location before confirming.

- **Camera** permanently deletes the selected originals from the card.
- **Phone** moves private copies to **Gallery → Recently deleted**. Restore them within 30 days or permanently remove them sooner to reclaim space. Expired entries are cleared on app startup. Uninstalling or clearing app data also removes the recovery folder.
- With **Show in phone gallery** on, deleting from the phone also removes the matching synced copy. Deleting only from the camera leaves phone copies intact. Backups stay intact. Automatic sync skips private copies you deleted. Restore a deleted phone photo to resume automatic import for it.

On the camera, deletion is available for numbered media on a removable card opened at its top level. Internal photos, unrecognized paths, read-only folders and cards awaiting a software change are protected.

### Phone gallery

On Android 10 or later, open **Settings → Phone gallery** and turn on **Show in phone gallery**. Hackmera copies existing and new files from its phone library. JPEGs go to `Pictures/Hackmera` and videos to `Movies/Hackmera`. This includes JPEGs you develop in Hackmera and media you import from backups. RAW files stay private in Hackmera. Use **Save original** to export a RAW yourself.

Sync runs from Hackmera to Android. Rotating, deleting or restoring a photo in Hackmera also updates its gallery copy. Hackmera checks that it created the copy and that its contents are unchanged before updating it. Turning sync off leaves existing copies in place. Gallery apps may back up shared files online.

Look for photos under the date you took them. Hackmera uses the JPEG’s capture time and any recorded time zone offset. It converts the camera’s unusual date separator to standard EXIF format on new shared copies. For videos and JPEGs without a capture time, it uses the original file’s modification date. JPEGs you develop from RAW keep the shot’s date when available.

Google Photos groups pictures taken before 04:00 with the previous day. An older backup can keep its own date even if the local date is correct. To [edit the time of a backed-up photo](https://support.google.com/photos/answer/6128850?co=GENIE.Platform%3DAndroid&hl=en), swipe up on it in Google Photos and tap the pencil beside the date.

With sync off, open a JPEG or video and tap **Show in phone gallery** to share just that file. On Android 8 and 9, use **Save gallery copy** and choose Pictures or Movies.

#### If a file won’t sync

Open **Settings → Phone gallery → Review sync issues** to see each affected file, what went wrong and what to do next. **Retry** checks only the listed files.

- If a copy is in your phone gallery’s Trash, restore it there and tap **Retry** in Hackmera. Or choose **Keep in Trash** to skip it while it’s there. The original stays in Hackmera.
- To keep an edited or trashed copy untouched, choose **Save separate copy** and confirm. Future changes sync to the new copy.

#### After an update

If sync is on, Hackmera corrects the dates of verified gallery copies in place. It also moves verified JPEGs and videos from `DCIM/Camera` to the Hackmera folders. Other files stay where they are. If you previously enabled sharing for new imports only, tap **Sync existing photos and videos** to include the rest.

The update leaves old RAW copies in your phone gallery. If Hackmera has a record of sharing RAWs, **Settings → Phone gallery** offers a one-time cleanup. Tap **Remove old RAW copies** and confirm. Before removing a gallery copy, Hackmera verifies the private original, confirms it created the copy and checks that the two files match byte for byte. It keeps the private originals and any copies it can’t verify. Check cloud backups separately.

#### Finding photos in Google Photos

In Google Photos, open **Collections → On this device → Hackmera**. If the files appear there but are missing from the main Photos view, check the following settings.

1. Open **Photos settings → Preferences → Photos view** and turn on **Show content from other apps**.
2. To see files that are only on your phone, turn off **Only show backed up content**.
3. Under **Customize by app**, choose **Hackmera → Show all** if Hackmera is listed.

If the menu differs, [Google’s guide to the Photos view](https://support.google.com/photos/answer/14169846?co=GENIE.Platform%3DAndroid&hl=en) also describes opening a photo stack and choosing **⋮ → Manage settings** beside the thumbnails. Google Photos controls which options are available and what appears in its main view. You can reopen these steps in Hackmera under **Settings → Phone gallery → How to show photos in Google Photos**.

### Sensitive photos

Tap the crossed-out eye on a photo, or select several files and choose **NSFW**. The mark covers both files in a verified JPEG and RAW pair, even after an automatic RAW move separates them. When split between devices, unmark the two originals separately. Videos are skipped. Hackmera blurs marked thumbnails and asks you to tap to reveal the photo. **Originals stay unencrypted and visible on the camera.** Backups and exported originals still contain the full image.

Marks follow matching file contents. A connected writable card can store them in `DCIM/HMPRIV`. If you mark a phone copy while disconnected, reconnect, select it and choose **NSFW options → Sync privacy to camera**. To clear a mark on both, unmark the camera copy with the card connected.

Sharing marked JPEGs to the phone gallery is blocked unless you enable **Settings → Phone gallery → Allow NSFW in phone gallery**. With this off, confirming a mark on Android 10 or later also attempts to remove unchanged gallery copies Hackmera can verify it shared. Check other copies and cloud backups separately.

**Export any private originals and backups you need before uninstalling Hackmera or clearing its data.**

## Film simulations and backups

In **Films**, tap the film name at the top to open your library. Choose **New** and type a name to preview a film cartridge with its initial. Cycle the colours or choose **Edit icon** to draw your own. **Save icon** returns to the draft. Tap **Save** to keep the film. Use **⋮ → Edit name and icon** to change an existing film or **Duplicate** to start a separate copy with the same adjustments.

Tap **Choose RAW photos** to see a timeline of RAW photos from both locations. A verified match appears once, labelled **Both**. Photos on the phone are available offline. You can also design and share a film without a photo. When a JPEG has a verified partner, tap **RAW** on the photo first, then **Open in film simulations**. Only RAW photos can be developed with a simulation. Hackmera selects the recorded film when it finds a match in your library. If it can’t identify the film, your current selection stays active.

Tap an adjustment value to enter an exact number or change it by one step. Apply makes a single change that you can undo.

Select up to 12 RAW photos in Gallery or tap **Select** in the RAW picker. Swipe through them while adjusting the same look. Hackmera uses the first photo to match the film. Tap the film icon next to **Change RAW** to compare looks on a contact sheet. Use **Compare** on a preview to drag a divider between it and your current film. **Modified** shows changes from defaults. **Versions** keeps earlier adjustments on this phone.

Tap **Develop** once to keep a JPEG in Hackmera’s gallery. For a batch, the button shows how many photos it will develop. Each JPEG includes the rotation and film simulation. The RAW originals stay unchanged. **Copy to camera** assigns each developed copy a free photo number, leaving the camera originals untouched. Hackmera’s viewing rotations follow matching originals on this phone. They do not change the orientation stored in the camera’s original file.

To share one film, open its **⋮** menu and choose **Export PNG** for an image with its icon and settings or **Back up as JSON** for a text copy. Keep the destination available until Hackmera reads the saved file back.

**Camera → Saved backups** shows the newest three backups first. Tap **Show all** for older copies. Use the trash icon to remove one private ZIP. This leaves the camera, imported photos, exported copies and hardware check records alone.

Choose a private backup or import a ZIP. You can also open a dated web backup folder that contains backup.json. Hackmera verifies the files before importing the media. Empty captures are reported separately. The backup stays unchanged. **Photos and videos only** includes valid per-photo settings so a JPEG and its RAW file can be matched again. Camera preferences and software stay out of that ZIP.

## Camera software

Only the **SP140A sensor and 0x9109 display** are supported. Standard USB cannot confirm both on a camera running Kodak software. First installation requires a verified v008 reference, a fully charged camera, the correct card and explicit risk acceptance. It rewrites the camera’s internal program and resets settings. If the card contains media, Hackmera automatically saves and verifies a card backup first. It cannot save the original internal program before this change or recover a camera that no longer starts.

The APK (Android installation file) contains no Kodak firmware. See [getting the original software](docs/ORIGINAL.md#where-the-original-comes-from) for local import and the optional community download. If the app reports [a possible modification](docs/ORIGINAL.md#when-hackmera-finds-another-modification), keep the camera connected and review the warning before restarting. A clean card cannot prove that the camera runs original software.

**Startup sound** is fixed. Settings can still change the shutdown, shutter, button and system sounds.

The app includes the experimental 0.3.14-dev card module. On supported FAT32 cards, the camera keeps two maps of where files are stored. The module checks changes to the first map before copying them to the second. This cannot repair old differences or protect against power loss. Keep a separate backup.

Updates always need your approval. A verified transfer still needs a successful startup. Reconnect in ordinary storage mode and grant USB access so the app can check the running version and settings before removing the previous copy. See the [installation and restore tests](docs/COVERAGE.md#hybrid-program-preparation) for their limits.

## Remote control

![Landscape Android Remote with the three-line Menu key above the camera and a pixel-art sunset on the display](docs/screens/remote-photo.png)

*The controls are from the Android app. The example picture is pixel art. During use the screen shows your camera’s live display.*

The [landscape remote](docs/COVERAGE.md#landscape-usb-remote) supports live preview, photos and recording. For a camera running Hackmera 0.3.7-dev or later, open **Camera → Camera remote** on your phone. Let any transfers finish first.

1. Unplug the camera and turn it on. In Photo, tap Power once for the menu. It’s the round button with three dots and three lines next to the shutter.
2. At **SELECT MODE**, hold **Up** until **REMOTE - CONNECT USB** appears.
3. Release **Up** and connect the camera to the phone within 20 seconds. Tap **Open remote**.

Press **Down** on the camera to cancel before connecting. For versions 0.3.4 through 0.3.6, hold **Up** as you connect and release it after three seconds.

With **0.3.11-dev or later**, the phone also shows settings and saved pictures.

- **Quick settings** · Open the third menu icon or hold Up in Photo. The arrows move between rows, Play changes an available setting and Back returns to Photo. Each change saves immediately.
- **Gallery** · In Photo, tap Play. With more than one file, use the arrows to browse. On a video, Shutter plays, pauses or resumes. Back stops playback. From a thumbnail, Back returns to the main menu.
- **File transfers** · Stop playback or recording and wait for saving to finish. At **SELECT MODE**, tap **Switch to files** if available and leave the cable connected. If the camera screen is dark at **SELECT MODE**, tap Up once on the camera to wake it. If the button stays hidden, close Remote, unplug and reconnect normally. If the drive stays hidden, unplug again, return to **SELECT MODE** and reconnect without holding a button. If necessary, switch the camera off and back on while unplugged before reconnecting.

**Additional shortcuts in 0.3.13-dev.** On matching builds, hold Play in Photo to cycle flash modes or at **SELECT MODE** for Quick settings. Shutter closes Quick settings. Tap Play in idle Video to open Gallery.

On 0.3.11-dev, gaps in file numbering can disable Gallery controls. On 0.3.12-dev, the phone can still show **Playing** after a pause. Check the camera screen and use the camera’s shutter to resume. On 0.3.13-dev the [Fairphone test](docs/COVERAGE.md#landscape-usb-remote) verified pause, resume, stop and switching to files from the menu. On 0.3.14-dev the same phone also reconnected directly from a video thumbnail in one physical test.

The phone can’t format the card, delete from the camera’s playback screen or switch off the camera in Remote. Use the Gallery tab in storage mode to manage files.

## Build and test

Use JDK 17, Android SDK 36, NDK 27.2.12479018 and an Android 8 or later device. Set ANDROID_HOME to your SDK. HM_NDK_HOME may point to a separate installation of that NDK.

    ./gradlew testDebugUnitTest assembleDebug

Run the connected tests with only a disposable Android emulator connected to ADB. They can change the test app’s data.

    ./gradlew connectedDebugAndroidTest

For the optional read-only card tests point HACKMERA_TEST_CARD to a mounted test card with legacy Hackmera settings, captures, DNGs and a movie. Never add photos or dumps to the repository. The web comparison vectors are synthetic.

The debug build includes extra diagnostic tools. See [coverage and safety](docs/COVERAGE.md) and [checking a local APK](docs/COVERAGE.md#check-a-local-apk) for what the tests and package comparison establish.

## Credits and terms

New code uses [PolyForm Noncommercial 1.0.0](LICENSE.md). The bundled extensions retain the [baseline licence](app/src/main/assets/hybrid/BASELINE-LICENSE) and [MIT and 0BSD notices](app/src/main/assets/hybrid/NOTICE). The [original Hackmera](https://github.com/ctrlaltjakub/hackmera) imaging code retains [its 0BSD licence](app/src/main/jni/imaging/LICENSE). The [palette credits](docs/PALETTES.md) include Simply 9 by Obsidiportal. The Gradle wrapper is from the [Gradle project](https://github.com/gradle/gradle) under Apache 2.0. [Monocypher](app/src/main/jni/monocypher/README.md) is used under its BSD two-clause option. AndroidX, Kotlin and third-party components retain their own licences. No factory firmware is included.
