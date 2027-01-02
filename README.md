<img src="art/hackmera.svg" width="264" alt="Hackmera pixel camera">

# Hackmera for Android

**[Download the Android app (.apk)](https://hackmera.jakub.computer/download)** · Android 8 or later · [hackmera.jakub.computer](https://hackmera.jakub.computer/) · [Verify the download](docs/RELEASE.md#verify-the-apk) · [All releases](https://github.com/ctrlaltjakub/hackmera-android/releases)

Hackmera is an Android app for the Kodak Charmera. Browse photos and videos over USB-C, back up your card and design film simulations without changing the camera. Develop existing Charmera RAW files on your phone. The [optional camera update](#camera-software) adds full-sensor RAW capture, more natural JPEG processing and on-camera film simulations.

> [!WARNING]
> **Installing the APK on your phone leaves the camera unchanged.** Installing the optional software on the camera can permanently disable it, even on supported hardware. First installation on an untouched factory camera is untested. [Read the risks and recovery limits](#camera-software) before you decide.

<p>
  <img src="docs/screens/gallery-dark.png" width="31%" alt="Gallery timeline in dark mode with a blurred private photo">
  <img src="docs/screens/editor.png" width="31%" alt="Drawing a film simulation icon with the Simply 9 palette">
  <img src="docs/screens/guide.png" width="31%" alt="Illustrated camera button guide">
</p>

## Get started

1. Download the APK (Android installation file) above. Open it **on your phone** and tap **Install**.
2. Open Hackmera. Before importing or backing up, [set up your phone library](#keep-your-library-after-reinstalling). To try it without a camera, go to **Films** and choose a film simulation or create your own.
3. To browse your card, leave the microSD in the Charmera and connect it with a USB-C data cable. Your phone needs USB host support. When Android opens the card, tap **Use this folder → Allow**. Hackmera remembers each card. If Android cannot identify one drive, choose the card containing `DCIM` and `SPIDCIM`. Android may also ask for USB access.

Choose **System**, **Light** or **Dark** in **Settings → Appearance**. Explore the camera screens with sample data under **Settings → Developer settings → Simulate a connection**.

| What you want to do | Where to go |
| --- | --- |
| Browse, import, share or back up your shots | [Camera and Gallery](#camera-and-gallery) |
| View your imports in Google Photos or another gallery | [Phone gallery](#phone-gallery) |
| Keep your library when you reinstall Hackmera | [Library setup and recovery](#keep-your-library-after-reinstalling) |
| Create a look, develop a batch or share a film simulation | [Films](#film-simulations-and-backups) |
| Shoot RAW + JPEG, use film simulations on the camera or change camera settings | [Optional camera software](#camera-software) |
| Mirror the camera screen, take photos or record video from your phone | [USB remote](#remote-control) |

## App updates

The download above includes preview releases. Hackmera checks GitHub when you open the app, at most once every 24 hours. You can also tap **Settings → App updates → Check now**. These checks send no photos or camera data.

A yellow dot on **Settings** means an update is available. Open **What’s new** to read the changes. Tap **Update Hackmera** to download the APK. Hackmera checks the file, the app ID, the version and the signature. If Android asks, allow installs from Hackmera, return to the app and confirm **Update**. Your private library and settings stay in place. Camera software updates are separate.

Development builds use a different signing key and need a matching development update. Uninstalling the app deletes its private data.

## Camera and gallery

**Camera** shows media counts, free space and an estimate of remaining shots when available. Tap the book for the illustrated button guide. Check hardware in **Camera details**. To repeat setup for one card, open **Settings → Developer settings → Forget my Charmera**. Other cards keep their permissions. The shot estimate shows JPEG or JPEG + RAW. With automatic RAW transfer on, it estimates JPEG capacity after moving RAW files. Until you reconnect, RAW files still use card space.

**Gallery** combines camera and phone files in one timeline. A check mark means both have identical copies. A camera icon means the shot is only on the card. Phone-only shots have no badge.

- **Find a shot.** Filter by date, type, favourite, camera, filter or film simulation. Search by filename, pinch to resize the grid or drag the month handle to jump through the timeline.
- **View it.** Play videos, swipe between photos, zoom, rotate or open **File details** to see exposure and recorded adjustments. A matched JPEG and RAW share a thumbnail.
- **Rotate on both screens.** Turn a photo in Gallery. Hackmera remembers the angle offline and syncs it when the matching Charmera connects. To see the turn in camera playback and Remote, update the card module to 0.3.15-dev. JPEG and RAW originals stay untouched. Other apps reading the card directly will see the original orientation.
- **Transfer it.** Hold a thumbnail to select files. **Import** saves originals on your phone. **Copy to camera** returns eligible originals to a writable card. Matched pairs travel together. **Share** sends the JPEG from a pair unless you select the RAW view.

### Automatic sync

In **Settings → When connected**, choose what happens when you plug in the camera. All three options are off by default.

| Option | What happens |
| --- | --- |
| **Auto-sync gallery** | New originals are copied into Hackmera on your phone. |
| **Move RAWs to this phone** | On a verified Hackmera camera, the app saves the library and checks each phone copy byte for byte before permanently removing that RAW from the card. JPEGs stay on the card. This applies to earlier imports too, even with gallery sync off. |
| **Auto-sync date and time** | The app sets a supported camera’s clock from your phone over a verified USB connection. |

**Moving RAWs can leave your phone with the only copy.** Keep a separate backup. To put a RAW back, turn off automatic moves and choose **Copy to camera** in Gallery. Wait for transfers to finish before unplugging.

### Phone gallery

On Android 10 or later, imported JPEGs and videos appear in your phone gallery automatically, including earlier imports. Hackmera and your gallery use **the same file**. JPEGs, including developed photos, live in `Pictures/Hackmera`. Videos live in `Movies/Hackmera`. Other gallery apps can read these files and may back them up online.

**RAW files stay out of the phone gallery** unless you export them. [NSFW photos and videos](#sensitive-photos-and-videos) stay private by default. On Android 8 and 9, use **Save gallery copy** for individual files.

- **A file won’t sync?** Open **Settings → Phone gallery → Review sync issues** to see the affected file and recovery options. If the file is in Trash, restore it in your phone gallery first.
- **Looking for an import?** In Google Photos, open **Collections → On this device → Hackmera**. Hackmera uses capture times where available and the original file date otherwise. [Google Photos groups shots before 04:00 with the previous day](https://support.google.com/photos/answer/6128850?co=GENIE.Platform%3DAndroid&hl=en). Older backups may keep a different date. See **How to show photos in Google Photos** in Hackmera’s settings.

### Deleting photos and videos

Check the files listed under **Phone only**, **Camera only** or **Both**. If you select one half of a JPEG and RAW pair, its partner stays unless you tick **Also delete RAW** or **Also delete JPEG**. **Delete RAW only** always keeps the JPEG and its capture settings.

Hackmera checks the full original and its capture record before offering the other location. A filename alone cannot identify a copy. The current camera software gives a JPEG and RAW different contents and no shared shot ID. Hackmera uses the source, file number, recorded settings, file times and any previous RAW move record to group them. Conflicting or ambiguous files stay separate.

- **In Hackmera**, deleting the phone copy also removes the linked local file from your phone gallery. Google Photos may keep a cloud backup. You can restore phone files from **Gallery → Recently deleted** for 30 days. Deleting from the camera card is permanent.
- **In your phone gallery**, restore a deleted file from that gallery’s Trash while it’s still there. **Permanently deleting the shared file removes the only working copy on this phone.** Hackmera can’t recover it from Recently deleted. A paired RAW, the camera original and separate backups stay intact.

### Sensitive photos and videos

Tap the crossed-out eye in the viewer or select any mix of photos and videos and choose **NSFW**. Choose **Mark NSFW** or **Unmark NSFW**. A matched JPEG and RAW share a mark. For changes made offline, reconnect the camera and use **NSFW options → Sync privacy to camera** to send marks to matching files.

Hackmera blurs marked thumbnails and waits for **Tap to reveal** before showing a photo or playing a video. Leaving the viewer covers it again. Unmark the file to use **Share**. To allow marked JPEGs and videos in other galleries, turn on **Show NSFW photos and videos in phone gallery** under **Settings → Phone gallery**.

**The files remain unencrypted and visible on the camera.** When gallery sharing is off for NSFW files, marking a file hides the verified, unchanged version Hackmera shared. Check other copies and cloud backups separately.

## Film simulations and backups

In **Films**, tap the film name to open your library. Start from the included **SWEET NOSTALGY** simulation, duplicate a look or choose **New**. Draw a 16 × 16 pixel icon and adjust 56 controls for colour, exposure, tone, grain, sharpness and more. Use **Versions** to revisit earlier edits.

1. Tap **Choose RAW photos** to pick up to 12 shots from your phone or camera. Matching files appear once. Hackmera selects the first shot’s recorded simulation when it finds a match.
2. Tap the film icon beside **Change RAW** to compare looks. Check the histogram and adjust the same simulation across your selection.
3. Tap **Develop** to save JPEGs in Gallery. The RAW originals stay unchanged. For a JPEG with a matching RAW, open the RAW first.

Use **⋮ → Export PNG** to share a simulation’s icon and settings in one image. You can also back it up as JSON. Choose **Import** to add either file to your library.

### Back up your camera

Use **Photos and videos only** for media and capture records, or **Full card backup** to include recognised settings and support files. Hackmera excludes installers and unrelated files. Open **Camera → Saved backups** to manage ZIPs or import their media.

### Keep your library after reinstalling

Open **Set up your phone library** in Camera or Settings before your first import. Android asks for permission separately for the camera and for the folders on your phone. Reinstalling the app resets those permissions.

1. Tap **Open Documents**. Select **Documents** or its **Hackmera** folder on your phone. Tap **Use this folder → Allow**. Hackmera saves RAW files, private media, backups, film simulations and the information that links your gallery files here.
2. On Android 10 or later, repeat for **Pictures** and **Movies**. You can select the **Hackmera** subfolder in each. Hackmera checks only its own albums for earlier photos and videos before allowing imports.
3. Wait for the check to finish. If you have an older library, Hackmera reopens it. Before uninstalling, check that **Settings → Saved library** says **Up to date**.
4. After reinstalling, open the same folders. Hackmera can reconnect camera-named JPEGs and movies from earlier releases even if you never set up Documents. Resync the card to recover matching camera originals. An earlier uninstall may have erased files and settings that existed only inside the app.

A matching filename alone cannot identify a previous export. Hackmera verifies the contents before reusing a file. It leaves unrelated files, edits made outside the app and pre-existing extra copies alone.

**Keep an independent backup elsewhere.** The library tracks deletions and its files are unencrypted. Anyone with folder access can read them. Uninstalling clears private app data and **Recently deleted**.

## Camera software

> [!CAUTION]
> **The optional camera installation can permanently disable capture or prevent startup.** Only the **SP140A sensor with the 0x9109 display** is supported. A camera running Kodak software cannot confirm both over ordinary USB before the first rewrite. A card backup cannot recover a camera that no longer starts.

The Android restore and reinstall test used one previously modified camera. First installation rewrites the camera’s internal program and resets settings. Hackmera cannot save the untouched factory program first. The APK contains no Kodak firmware. Read [how to verify the required Kodak file](docs/ORIGINAL.md#where-the-original-comes-from), [first installation and recovery](docs/ORIGINAL.md#experimental-first-installation) and [what has been tested](docs/COVERAGE.md#hybrid-program-preparation). If you see **Possible camera modification**, [check the warning before restarting](docs/ORIGINAL.md#when-hackmera-finds-another-modification).

### What the camera extension adds

- **More natural JPEGs.** Hackmera develops colour directly from the sensor data, with its own white balance and tone curve for a more natural look. **Extra detail** starts with 960 × 720 pixels, up from the original 800 × 600. That gives the camera 44% more source pixels before it enlarges the picture to 1440 × 1080. This works in Normal and film simulations, even if you only save JPEGs. Original effects and low-memory captures use 800 × 600.
- **Full-sensor RAW.** Turn on **RAW + JPEG** to keep the full 1280 × 720 sensor frame alongside the 4:3 JPEG from the same exposure. The RAW file keeps an extra 160 pixels on each side. Hackmera’s editor shows the usual 4:3 view. To see the wider frame, open the original RAW in an editor that lets you remove the default crop.
- **Photo stamp.** Add the date or both date and time to the JPEG.
- **Film simulations.** The app imports simulations from a supported camera automatically. In **Films**, tap the film name and choose up to 16 to keep on the camera. Use Up and Down in Photo to cycle through them alongside the original filters you enable.
- **Settings.** Start in Menu, Photo or Video, remember the last film simulation or filter and control camera sounds. The startup sound is fixed. Hold Up in Photo to open settings, move with the arrows and tap Play to change a value. Exit to save.
- **Flash and playback.** Hold Play in Photo to cycle Auto, On and Off. Tap Play to browse saved shots. To delete a shot, stop any video, hold Play for two seconds and confirm. Deleting a JPEG also removes its paired RAW.

Use the yellow **Sync to camera** bar to send settings and film changes together. Wait for verification, then restart the camera. If Android only has read access, look for **Settings → Export settings ZIP** to transfer the changes by computer. Camera software updates and restores are separate actions in **Camera → Camera software** and always require your approval.

## Remote control

![Landscape Android remote with pixel-art controls and an illustrated sunset in the preview](docs/screens/remote-photo.png)

With Hackmera on the camera, mirror its live display in landscape, use the phone or physical buttons, capture photos and videos, open Quick settings or browse saved shots. The sunset above is an illustration.

1. Open **Camera → Camera remote**. Wait for transfers to finish, unplug and turn on the camera. If it starts in Photo, tap Power once for the menu.
2. At **SELECT MODE**, hold Up until **REMOTE - CONNECT USB** appears.
3. Release Up, connect the camera to the phone within 20 seconds and tap **Open remote**.

To manage files, stop playback or recording and wait for saving to finish. Return to **SELECT MODE** and tap **Switch to files** if available. Otherwise, close Remote and reconnect normally. Remote cannot delete files, format the card or power off the camera. [Remote test coverage](docs/COVERAGE.md#landscape-usb-remote)

## Build and test

Use JDK 17, Android SDK 36 and NDK 27.2.12479018. Set `ANDROID_HOME` to your SDK. Use `HM_NDK_HOME` for a separate NDK installation.

```sh
./gradlew testDebugUnitTest assembleDebug
```

Connect only a disposable Android emulator to ADB before running the following tests. They can change the test app’s data.

```sh
./gradlew connectedDebugAndroidTest
```

See [test coverage and optional fixtures](docs/COVERAGE.md), [APK verification](docs/RELEASE.md#verify-the-apk) and the [camera firmware source](https://github.com/ctrlaltjakub/hackmera-firmware). Keep personal photos, backups and camera dumps out of the repository.

## Credits and terms

Hackmera is an independent project by ctrlaltjakub and contributors, unaffiliated with Kodak, RETO or Generalplus. [Support Hackmera on Ko-fi](https://ko-fi.com/G2G4104TZU).

New code uses [PolyForm Noncommercial 1.0.0](LICENSE.md). The bundled extensions retain the [baseline licence](app/src/main/assets/hybrid/BASELINE-LICENSE) and [MIT and 0BSD notices](app/src/main/assets/hybrid/NOTICE). The [original Hackmera](https://github.com/ctrlaltjakub/hackmera) imaging code retains [its 0BSD licence](app/src/main/jni/imaging/LICENSE). The [palette credits](docs/PALETTES.md) include Simply 9 by Obsidiportal. The Gradle wrapper is from the [Gradle project](https://github.com/gradle/gradle) under Apache 2.0. [Monocypher](app/src/main/jni/monocypher/README.md) is used under its BSD two-clause option. AndroidX, Kotlin and third-party components retain their own licences.
