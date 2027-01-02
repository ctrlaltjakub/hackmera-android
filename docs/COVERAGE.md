# Port and verification checklist

## Alpha21 phone gallery warnings

Both startup checks in `GalleryIssueRecoveryTest` reproduced stale warnings on alpha20. They use Android’s gallery database on an emulator. A normal JPEG, a rotated JPEG and a video with verified contents recover without changing the gallery rows or private originals. An unapplied rotation, a same-size edit made outside Hackmera and a missing link without a trusted record still require attention. The tests compare the gallery entries before and after restart, including Android’s revision numbers.

An in-place update on a Fairphone 6 cleared four stale warnings. The original app installation date stayed unchanged. All 101 photo records in the phone gallery kept their IDs, dates, orientations and revision numbers. The four affected files still matched their exported and original hashes. The saved library's gallery entries were unchanged.

## Alpha20 rotation and playback

The Fairphone 6 crash log recorded an old last-page request after the gallery shrank from 103 entries to 102. The Android regression test rotates that last image, merges rows, changes their order and checks navigation and selection. Tests also cover saved RAW pairs, moved files, reused picture numbers, damaged records and interrupted transfers.

On one SP140A camera with display 0x9109, a signed upgrade from alpha19 preserved the app data. The Fairphone app verified the backup and updated the card from 0.3.14-dev to 0.3.15-dev. The owner saw the 90° turn in camera playback. The camera reported the new version and retained its settings. Android and the card agreed at 90°, 180°, 270° and 0°. An initial test build missed a pending 180° edit with all automatic options off. The corrected build picked it up on opening with the camera already attached, then synced 270° and 0° with those same options off. The camera JPEG stayed identical throughout, and the final phone JPEG matched its original bytes. Physical Remote and browsing speed remain unmeasured for this build.

## Alpha19 library recovery

Android 16 emulator runs reproduced the duplicate import in alpha18 and exercised recovery with and without a Documents index. The unindexed test started with an installation that left only shared media on the phone. The indexed run upgraded an alpha17 library, reinstalled and checked the RAW, private photo, custom film, backup and public media on a cold start. Both used synthetic media and debug builds. No cloud account was involved.

[Gallery pair tests](../app/src/androidTest/java/computer/jakub/hackmera/GalleryPairTest.kt) pause the next verification during a refresh and count thumbnails before allowing it to finish. A verified JPEG and its RAW should remain a single tile. Removing the JPEG must reveal the RAW immediately.

Use a disposable phone library. Keep a record of the original bytes, Android gallery IDs and filenames, including Android's numbered suffixes.

1. Import a JPEG and a video on an older release without opening Documents. Update in place. Check the existing gallery files, then uninstall and reinstall without a saved index.
2. Connect the card first and choose **Import all**. Cancel setup and reopen the app. No new gallery rows should exist. Repeat with automatic import enabled on an upgrade.
3. Grant Documents, Pictures and Movies in order. Verify that the two public files reappear. Import the original camera files twice, including one JPEG whose date header changed during publication. Confirm that the same gallery IDs and bytes remain.
4. Delete the recovered phone photo and video. Verify the files and Android gallery rows disappear, the card is unchanged and **Recently deleted** can restore each file once.
5. Repeat with an older saved library. Compare camera files, backups, film simulations and privacy marks after granting access again. Check that removing an album permission blocks import until restored.

## Alpha18 storage and privacy

The [original file tests](../app/src/test/java/computer/jakub/hackmera/OriginalPatchTest.kt) check that a JPEG can be reconstructed byte for byte after a date or orientation change. They also cover unchanged videos, invalid file lengths and edits made during verification. The [video loader tests](../app/src/test/java/computer/jakub/hackmera/ClipLoaderTest.kt) check that a camera file changed after the privacy check cannot reach playback.

Two fresh Android 16 emulator runs upgraded synthetic alpha17 libraries, then uninstalled and reinstalled alpha18. Both recovered the four originals byte for byte, the camera backup, a custom film simulation and the privacy mark. Each run retained the two Android gallery entries, with only the RAW, private photo and backup stored as separate full files in Documents. These checks used debug builds.

[Deletion tests](../app/src/test/java/computer/jakub/hackmera/MediaDeletionTest.kt) cover matching content with a different or missing capture record, ambiguous duplicates, conflicting RAW move records, stale previews, reused file numbers and a phone original changing after review. The JPEG and RAW in a hybrid capture have no common exposure ID. File times within ten seconds are supporting evidence only. The companion checkbox starts off.

Use a disposable library for these upgrade and recovery checks.

1. Import JPEGs, videos and RAW files in alpha17. Mark one photo as NSFW and save a camera backup. Upgrade to alpha18 with `Documents/Hackmera` already authorised. Check that the upgrade starts automatically, leaves one verified working file per original and preserves unrelated files. Repeat without folder access and check that private files stay in app storage until setup.
2. Interrupt a transfer, edit a gallery file and revoke folder access in separate runs. Check that Hackmera keeps earlier files when it cannot verify their replacements. After restoring access, compare **Save original** exports with the source files byte for byte.
3. Wait for **Up to date**, reinstall and allow access to the same `Documents/Hackmera` folder. Approve `Pictures/Hackmera` and `Movies/Hackmera` when requested. Check media, backups, film simulations, favourites, rotations and privacy marks.
4. Delete a phone file in Hackmera and recover it from **Recently deleted**. Move a different file to Trash in the phone gallery and restore it there. Permanently delete a disposable shared file in the phone gallery and check that Hackmera offers no recovery for it. Verify the camera and paired RAW remain unchanged.

## Alpha16 film library and export

The Android 8 emulator tests cover the bundled SWEET NOSTALGY PNG, first launch, upgrading an existing library, avoiding duplicates and restoring a deleted starter film. The export tests reproduce a remembered offline drive competing with Android's file picker. They read the PNG and JSON files back and compare the recipes with the chosen simulation.

On the Fairphone, the alpha15 fix exported SWEET NOSTALGY to Downloads. The exported PNG supplies the exact icon and 56 controls included in alpha16.

First-install tests use temporary card folders and the local v008 reference. Both startup timings have separate settings checks. Recovery tests distinguish an interrupted write using the older Try-X recipe from a new one and reject mismatched data.

## Alpha14 app updates

The [release tests](../app/src/test/java/computer/jakub/hackmera/update/ReleaseFeedTest.kt) cover release ordering, approved GitHub URLs, transfer limits and rejecting incomplete or mismatched APKs. The [update policy tests](../app/src/test/java/computer/jakub/hackmera/update/UpdatePolicyTest.kt) check the daily schedule, cached offers and package identity. The [Settings tests](../app/src/androidTest/java/computer/jakub/hackmera/AppUpdatePanelTest.kt) exercise the yellow dot, notes, manual checks and user-initiated installation.

On Android 8 and 16 emulators, a local test build of the updater used an older version number to discover the real alpha13 release. In Settings we requested installation, allowed Hackmera as an install source and confirmed Android’s prompt. Both installed APKs matched the published file byte for byte and kept the original installation date. On Android 16 we also declined permission, retried, cancelled the installer and retried again. Dark mode stayed selected after the update. The test build was never published. Public alpha13 and earlier versions need a manual APK download to get the updater.

## Alpha13 app icon

We installed the signed alpha13 APK over alpha12 on an Android 16 emulator. The original installation date stayed the same. The app drawer showed the pixel lens and tapping it opened Hackmera. We also previewed the colour and monochrome artwork with circular, rounded and square masks. Individual launchers can crop or tint the artwork differently.

Run `node tools/mark.mjs` with Node 22 or later to regenerate the artwork. Both launcher layers use the same lens pixels as the full camera logo.

## Alpha12 phone gallery checks

The Android 16 [phone gallery tests](../app/src/androidTest/java/computer/jakub/hackmera/PhoneGalleryBackfillTest.kt) check that date repairs preserve the contents and Android media identifiers of existing JPEGs and videos. They cover a JPEG whose time zone offset crosses midnight, files dated by modification time and repeated sync. [Developed JPEG tests](../app/src/androidTest/java/computer/jakub/hackmera/DerivedGalleryTest.kt) check that the shot’s date survives reopening.

The tests also check that **Retry** reuses a restored copy, **Keep in Trash** skips it while it remains there and **Save separate copy** preserves an external edit or a trashed copy. [Gallery interaction tests](../app/src/androidTest/java/computer/jakub/hackmera/GalleryWorkflowTest.kt) simulate full storage and check that **Review sync issues** reopens, retries only the affected files and hides marked previews.

## Alpha11 phone gallery checks

The Android 16 emulator verified that existing JPEGs and videos move to the Hackmera folders with the same contents and Android media identifiers. The tests also cover undeclared and edited copies, deleted items, private photos, new JPEG development, rotation, deletion and recovery. The RAW cleanup test checks cancellation and refuses to remove a copy if either file has changed. A separate Settings test opens and closes the Google Photos guide with sharing off.

On a Fairphone 6 with sharing enabled, the development build upgraded in place from alpha10. We verified that the JPEG and video contents and media identifiers stayed unchanged. The signed release also upgraded over the signed alpha10 APK on an Android 16 emulator. These tests cover local storage. Visibility and ordering in the Google Photos timeline depend on its settings and on the dates saved with the photos.

## Alpha10 gallery and film checks

Android emulator tests covered the shared timeline, different shots with matching filenames, mixed selections, deletion choices, date filters, film management, automatic RAW matching and one-tap development. Android system gallery tests covered moving existing shared copies into the camera roll, skipping RAW files, keeping marked photos private, rotating and restoring JPEGs, and preserving an externally edited file. The tests used synthetic media.

On a Fairphone 6, the alpha10 development build updated an existing installation with full gallery sharing enabled. Android reported JPEGs and videos in **DCIM/Camera** and no pending transfers. Existing RAW exports stayed in their earlier location. These checks cover local storage. Online backups and the display order in third-party gallery apps can differ.

## Alpha08 RAW returns and image comparison

On a Fairphone 6 with one 32 GB card, a restricted development build automatically moved one backed-up RAW into an empty private library. It left the JPEG and capture record on the camera. The restriction selected a single test RAW by card identity, path, length and content. The public app has no such test selection. Enabling automatic moves applies to all eligible RAWs.

The alpha07 return code rejected the matching JPEG when the phone only had the RAW. The alpha08 code copied the missing RAW back and verified that a second request needed no copy. Tests also cover a different camera link, a missing move receipt, conflicting movie and photo numbers, and a JPEG or capture record changed while the temporary RAW is being written.

An automated test reproduced a duplicate when the first settings sync linked the card with a RAW temporarily absent. It now checks that after the return and a simulated restart, the gallery still pairs the originals and another move reuses the same private file.

On the Fairphone we opened a generated test chart from the private library using **Show in phone gallery**. Android offered a choice of viewers. Choosing Photos once opened the photo viewer. The shared copy matched the private original byte for byte. Marking the chart NSFW removed the unchanged shared copy, blurred the thumbnail and kept the private original. This checks local visibility only. A cloud service may keep its own backup.

A separate playback check developed a synthetic chart on the phone and saved it as a 720 × 960 portrait JPEG. The camera showed the chart with the correct rotation, took another photo and reopened the chart. On 0.3.14-dev, the first normal cable reconnection from both a movie thumbnail and a still image reached storage in two separate runs. These results cover one phone, camera and card.

We compared two distinct real captures using the same custom simulation at 960 × 720. The app’s native processing code and the 0.3.14-dev ARM module running in an emulator agreed byte for byte after RAW development and again after applying the simulation. After bilinear scaling to 1440 × 1080, the app render differed from the camera JPEG by an average of 2.17 levels per RGB channel out of 255, or 1.92 outside the camera’s date stamp area. This compares the render before Android JPEG compression. Other simulations and sizes were outside this check. A capture whose JPEG length disagreed with its record was excluded.

## Alpha07 gallery and backups

On the Fairphone 6 a rotated test RAW kept its orientation after leaving and reopening the photo. The tester restored its original orientation, used **Delete RAW only** on the phone and restored the individual photo from **Recently deleted**. The private file matched the pre-deletion digest, and the automatic import exclusion for it was cleared.

On the Fairphone, the saved backups list showed three of ten archives and expanded to show the rest. The deletion tests used disposable files. They cover cancellation, removal of only the chosen ZIP, equal timestamps and sizes, pending restore protection and a task finishing while the dialog is open.

On a new physical capture, marking and unmarking the photo as sensitive kept **On phone** visible. The viewer showed Share beside the details when space allowed. Check both orientations, including the side panel in landscape. The test kept automatic public copies off. It did not test a cloud library.

The baseline is [Hackmera 0.2.7](https://github.com/ctrlaltjakub/hackmera/tree/dda9743b89512838a455f008de399673fe8d2c67). Check each workflow on a small phone, a large phone and a tablet. A simulated card exercises file handling. It cannot certify USB hardware, a particular phone’s storage provider, or camera startup.

| Area | Baseline and Android additions | Evidence to collect |
| --- | --- | --- |
| Connect | Detect USB, identify card, link, disconnect, forget, reconnect across restart and card swap, identify stale files | Real phone and card reader, permission revoked, multiple USB devices |
| Overview | Version on card and last boot, camera family evidence, power and capacity with source, counts, estimates, in-context controls | Original and modified cards, stale and missing records |
| Backup | Media only, complete backup, verify all members, no pending installers, personal firmware where available | Interrupted, full and damaged storage, restore rehearsal |
| Firmware | Preflight, consent, evidence of sensor, validated recovery material, install, manual fallback, progress, confirmation and safe cleanup | No release for an untested device. A copy does not establish a successful boot |
| Update | Check and inform, preserve preferences, photos and clock, require explicit start | Tampered releases, interrupted writes, rollback, cold boot |
| Restore | Personal factory backup vs verified compatible build, guided transfer and cleanup | No reflash from guesses, invalid size, repeated stamp, no upgrade |
| Settings | Startup, format, detail, flash, memory, date and time stamp, five sounds, original filter switches | Old settings imported from HMF1/HMF2 + HMS1, write, read back and compare at boot |
| Library | 16 active simulations, individual PNG and JSON import and export, rename, copy, delete, switch, ordering, review sync, handle conflicts | Cross-read samples generated by web v1 and v2 |
| Develop | DNG, R10, RF16, latest RAW, as-shot crop, compare, histogram, tone and colour tools, all 56 dials, grain, reset, undo, redo, rotate and JPEG export | Native development compared to web output byte for byte with synthetic photos |
| Pixel art | Import, grid, draw, erase, fill, pick, zoom, undo, redo, clear, colour picker, custom palettes and attribution | Real touch gestures, screen reader and landscape |
| Gallery | Card and phone timelines, filter, playback, zoom, pan, swipe, delete, saved rotation, metadata, RAW pairs, download, share, AVI audio, seek and fullscreen | Decode real files offline. Missing or stale pair must not remove another file |
| Media sync | Select either direction, private by default, publish to device library by choice, no overwrite or unintended delete | Test with original card layout and Hackmera card independently of backups |

Never infer a physical sensor solely from the name of a USB drive, a JPEG header, file name, user-selected build or an old log. Keep observation, inference and proof separate. Do not mix the legacy web app’s tested cameras with independent firmware test counts.

## Alpha07 development checks

Since 0.3.10-dev the card module can copy verified changes from the first file allocation table to the second on supported FAT32 cards. The [debug app](../app/src/debug/java/computer/jakub/hackmera/LinkProbe.kt) reads counters for the current startup. A verified change only covers the sectors observed. Zero changes are inconclusive. The release app does not request these counters.

The Fairphone 6 accepted an in-place development update. With its existing camera permission, the app imported the three simulations on the camera alongside one phone-only example. A new startup kept the same four phone entries and three import receipts. The app proposed no upload. The two verified card backups from before the 0.3.8 and 0.3.9 updates contained identical media.

The Android 16 viewer tests cover an incomplete import check during a privacy rescan, a JPEG with only one member of its pair on the phone and reusing a full-resolution neighboring bitmap across a swipe. The active photo and its immediate neighbors are retained only in the current viewer. An unknown check leaves the import action unavailable. Additional tests cover camera version conflicts, preserving phone edits and deletions, and the simulator under **Settings → Developer settings**.

The owner recovery rehearsal is exclusive to a private development build selected with an explicit Gradle property. A release always disables this path. Its restore requires a matching lab program, verified chip evidence, matching hardware and an independent archive. Reinstallation is gated by a single-use receipt for that card and a new connection. These measures cannot establish an untouched factory identity through stock USB.

## Local alpha06 checks

The alpha06 build used the 0.3.8-dev card assets. Local unit and integration checks covered the three independent connection switches, recovery and RAW-only removal, camera numbering and privacy, rotated sharing, capture metadata and simulation versions. All 387 tests passed with the local fixtures. Android 8 and 16 emulator runs covered 155 cases each. The Android 16 run preceded the final automatic-removal guard and recovery timestamp refinements. Focused emulator tests cover those screens again after the refinements.

The Android 8 tests reproduced taps blocked by an earlier success message above the new selection tray. Selection now dismisses that message. The tests check the message and tap locations. The Studio test catches a stale previous-photo action after swiping. In synthetic gallery checks we opened the Android share chooser without sending anything, reviewed portrait and landscape layouts, selected three RAW photos and reopened a developed JPEG with its recorded simulation.

At alpha06, physical checks remained for USB attachment, automatic RAW moves and playback of a returned JPEG. See the later results above. Use disposable photos and keep an independent backup when testing.

## Local alpha05 checks

The Android test report on 30 December 2026 recorded 361 passing local tests. Android 8 and Android 16 phone emulators each passed the 139-test interaction run. A further 25 checks on each emulator included a new simulation removal case and repeated the related settings and editor checks. The removal case verifies that changing cards dismisses the review, cancellation leaves the card unchanged, and saving proposes only the selected removal. No real card receives a write in this test. All 20 gallery, timeline and thumbnail tests passed again on each emulator after the final compact landscape change. At 130% text size the two selected photos remained visible after rotation.

An Android 16 emulator with 220 synthetic photographs exercised repeated scrolling, orientation changes and gallery access with large text. A direct tap opened the selected file in Google Photos. Confirming an NSFW mark removed Hackmera’s shared copy while preserving a separate same-named file. No account or cloud backup was used. The Android media library test also verified rotated JPEG, original DNG and AVI copies.

An Android 8 emulator accepted alpha04 to alpha05 upgrades for the development and release signatures separately. These checks cover app updates. They do not establish phone-specific frame rates, physical card writes or behavior on every gallery provider. The optional historical snapshot comparison was unavailable.

## Check a local APK

**Settings → About Hackmera** displays the Android version and the version of the card module inside the app. A camera may still be running an earlier module. The [About screen](../app/src/main/java/computer/jakub/hackmera/ui/About.kt) explains the installation risks and private storage, credits the palettes, and includes licence texts that can be read offline. [AboutTest](../app/src/androidTest/java/computer/jakub/hackmera/AboutTest.kt) exercises this without choosing a camera.

To compare an APK with local sources, use matching Android and [firmware](https://github.com/ctrlaltjakub/hackmera-firmware/tree/main/hybrid) checkouts. Run the following from the Android repository, substituting your APK path and firmware directory. Building these components requires the firmware project’s ARM toolchain and Python environment. No camera or Kodak image is needed.

```sh
make -C ../hackmera-firmware hybrid-kit build/reserved-8.module
python3 -B tools/check-package.py path/to/Hackmera.apk ../hackmera-firmware
```

The [package check](../tools/check-package.py) compares the loader, card module and one-start helper byte for byte with the firmware build. It checks the asset list, notices, module version and fingerprint, and the presence of the native library for four Android architectures. It prints a SHA-256 fingerprint of the complete APK. This check alone cannot establish who built the APK, which build variant it contains or whether a camera can run the included software.

## One-start legacy test

On one working camera running legacy v008 with the exact 0.2.7-dev module, the Android storage logic ran on Fedora through a filesystem adapter. One physical startup completed both requests. Three sensor reads agreed on 0x140A and the 2 MiB archive matched the earlier diagnostic byte for byte. Automatic cleanup restored every original file. No device firmware was rewritten. The transfer logic also recovered from forced interruptions after eight staging operations and eight cleanup operations on disposable cards.

An Android emulator ran the actual touch flow with a disposable folder. After a forced app stop, a separate ARM emulator processed its requests, the cold-started Android app verified the results and restored the original. The lab test does not establish a phone’s ability to mount a particular USB drive, confirm a cold boot of the independent firmware, read an untouched factory chip, or validate another board.

The one-start utility is compiled from [Hackmera firmware](https://github.com/ctrlaltjakub/hackmera-firmware/tree/main/migration) using the target `make build/reserved-8.module`. Its exact ARM bytes are in `app/src/main/assets/checks/v008.arm`. The app compares SHA-256 before use. The utility uses the file and sensor interfaces of a running legacy installation. It contains no manufacturer code and cannot be used as an SD updater. It has no internal programming or erase routine. Never publish your own chip image.

A separate button diagnostic revealed that a long wait inside card mounting can prevent normal periodic camera services from starting. The current helper defers all writes and both chip reads until those services start. The earlier helper can only be removed when recovering an interrupted session. The current Android storage code and the revised ARM program completed a simulated round trip with both chip reads and verified cleanup. On the same working v008 camera, the revised helper returned three matching sensor IDs and two complete chip reads. Every byte matched the earlier independent backup. The phone-side storage code ran on Fedora for this test. All files matched the original card after cleanup.

Android reserves each result file and checks its contents against that session’s requests before switching modules. The helper overwrites only exact reservations and never changes their lengths. Unfinished chip reads can leave private material on the card. The app preserves any unverified bytes, identifies the affected files and asks the owner to keep them private.

## USB on a physical Android phone

One Fairphone 6 running Android 17 used a USB-C cable and the camera's own card interface. Android's system picker granted the first folder permission. The native app reopened the card on a cold app start, after Android released and remounted the volume with the cable in place, and after physical removal and reconnection. During physical reconnection the scan took 692 ms once the drive became available. Storage events are independent of cable events. A separate unit test covers a read-only remount, duplicate IDs and removing an unrelated drive.

A physical test verified a temporary ZIP against an independent inventory, reimported JPEGs, DNGs and a video into a private scratch directory, developed RAW files and decoded a movie frame. A valid capture record linked one pair. A mismatched record left two files independent. A separate opt-in wrote a temporary file, flushed it, verified the contents before and after renaming it and removed it. The original checksums matched after reconnection. Synthetic RAW previews matched the web engine byte for byte on ARM64.

These checks used a single 32 GB card in a legacy modified camera. They do not exercise installation, stock firmware, a separate reader, every Android device, or other physical card capacities. No personal media, identifiers or chip dumps are fixtures in this repository.

In a later USB-C session the same phone opened the saved drive with write access, read the running 0.3.2-dev status and confirmed a user-initiated clock sync. Wi-Fi debugging was off. The phone did not flash the camera in that test.

The Fairphone subsequently performed a 0.3.2-dev to 0.3.3-dev card update over USB-C. It saved and checked a private backup, verified the replacement, matched the running version and settings after restart and removed the parked module. The phone reopened the drive and displayed three battery bars. The gallery showed JPEGs, RAW files and video. Sorting worked both ways and the header scrolled out of view. This test did not measure battery calibration.

A separate physical startup with the phone's temporary hardware check produced a verified 2 MiB backup. The program region matched the expected experimental build. The phone restored the usual card module and the next startup returned to Photo. This exercise used an existing loader. It does not show that an unmodified camera can expose its original program over USB.

## Live battery and gallery

The Camera overview uses one panel. It only displays the battery when a supported live protocol provides a current estimate. A JPEG record and a connection-time reading cannot supply that icon. The 0.3.3-dev card extension uses recent channel-1 measurements. The app reads USB status every five seconds. No level is a guarantee of safe updating. The clock stays in Settings. Sensor and display details are available on demand.

### Dates and photo details

[Gallery](../app/src/main/java/computer/jakub/hackmera/ui/Gallery.kt) starts with file dates and shows the newest day first. As the scan finishes, JPEG and DNG capture times take precedence. Only verified partners share a capture time. Videos and files without a recorded capture time use the file date, which can change during copying. Undated files stay last in both sort directions.

When the chosen type contains several date groups, **Filter by date** offers a year, month, day or inclusive range. Either field follows the other until both have been edited. **Date unknown** finds undated files. **Clear** removes the filter. The calendar count covers the current media type. A filename search can narrow it further. Importing the filtered results includes verified partners even when a filter hides them. The transfer count includes those extra originals.

**File details** reads the original JPEG dimensions before scaling. A verified capture record can supply the camera's source dimensions and time from shutter press to JPEG completion. Zero or missing times are omitted. For a RAW file the viewer distinguishes the sensor dimensions from the preview crop. [GalleryFileDetailsTest](../app/src/androidTest/java/computer/jakub/hackmera/GalleryFileDetailsTest.kt) covers both files, sampled images and damaged records.

The viewer shows 24-hour time and labels a fallback time **File modified**. Where available, it shows the camera model, ISO, exposure, aperture, focal length, filter, source dimensions, flash and camera profile. **Recorded adjustments** shows only values that differed from the defaults when the picture was taken, using the editor’s units. An all-default recipe has its own message. See the [display rules](../app/src/main/java/computer/jakub/hackmera/ui/GalleryDetails.kt) and [timeline tests](../app/src/androidTest/java/computer/jakub/hackmera/GalleryTimelineTest.kt).

### Photo and video privacy in the viewer

[GalleryWorkflowTest](../app/src/androidTest/java/computer/jakub/hackmera/GalleryWorkflowTest.kt) checks portrait and landscape layouts, zoom, delete confirmation and privacy controls for individual files, video selections and mixed selections. A marked video must wait for a tap before playback, stay unavailable to **Share** and be covered again on return. Phone gallery sharing requires explicit approval. [ThumbnailCacheTest](../app/src/androidTest/java/computer/jakub/hackmera/ThumbnailCacheTest.kt) checks reuse after a rescan, aspect ratios and eviction without requiring a physical card. The thumbnail cache is bounded and stays in memory.

[PhotoPrivacyTest](../app/src/test/java/computer/jakub/hackmera/PhotoPrivacyTest.kt) covers phone and card marks, mixed selections, offline transfers, archive import, reused filenames, renamed copies, corrupt card markers and interrupted writes. The card mark is a separate file under `DCIM/HMPRIV`. A digest (a fingerprint of the entire file) distinguishes videos even when they start with the same frames. Unreadable marks block sharing. A photo or video copied on its own carries no mark. Camera playback, third-party copies and cloud backups are outside this protection.

### Automatic import, RAW moves and clock

The three switches are independent and off by default. [ConnectionSync](../app/src/main/java/computer/jakub/hackmera/ConnectionSync.kt) arms them at attachment. The app needs foreground access to one recognized camera and its matching removable drive. Multiple drives, read-only software checks in progress, pending software transfers and Remote are excluded. Import needs either a fresh mount seen with the camera or a matching live startup. Camera time also requires a live, compatible connection and permission to talk to it. Power cycling or restarting the app can start another scan. Automatic import compares contents to avoid duplicates and remembers deleted phone files by content. A full backup and copying back to the card remain manual.

[Connection tests](../app/src/test/java/computer/jakub/hackmera/ConnectionSyncTest.kt) cover scheduling, changes during transfer and deletion exclusions. [Gallery interaction tests](../app/src/androidTest/java/computer/jakub/hackmera/GalleryWorkflowTest.kt) use a synthetic read-only card and private phone directory. They check the copy and clock switches, swipe and zoom, cancelling a delete and then deleting again, single and multiple deletion, and automatic versus manual reimport. On a physical Fairphone 6 reconnect with 0.3.13-dev, the card opened without a new folder prompt. The phone reported all readable originals already saved. The camera had the reset date before connection. Without a manual clock request, the firmware returned the updated date and time and Android displayed **Camera clock verified**.

**Move RAWs to this phone** is independent of ordinary copy. Automatic removal requires a new observed attachment after an empty USB and removable-volume state. A recognized, writable Hackmera card, supported family, no update or restore, an unchanged camera address and a matching removable root are required. The live link must match the startup on that card. Late USB permission can enable a pending move after a private import. Permission to copy never authorizes removal by itself. The app rechecks the mount and address before each delete. An unrelated removable SD, an already-mounted drive at startup and a live mismatch can block automatic moves.

[PhoneLibraryTest](../app/src/androidTest/java/computer/jakub/hackmera/PhoneLibraryTest.kt) checks explicit consent, change counts, stock drive state and restoring a phone deletion. Raw transfer tests exercise interrupted operations, file number reuse, altered backups and loss of the mount just before removal. Test the complete USB path on a backed-up camera before relying on automatic removal.

On one Fairphone 6 and 0.3.14-dev, we tested the automatic move after leaving Remote and reconnecting from Gallery. A private test build limited automatic removal to one backed-up RAW by card identity, path, length and file digest. Gallery auto-copy was off. The phone already had a private copy. It verified that copy and removed the matching card RAW. Comparing full backups confirmed every JPEG, movie, capture record and other RAW stayed intact. We then disabled moves and copied the pair back. Only the missing RAW was added. The test did not cover the first import of an unseen RAW in the same move.

### Deletion and transfers

[MediaDeletion](../app/src/main/java/computer/jakub/hackmera/media/MediaDeletion.kt) verifies the source, media and companions before confirmation and checks them again before removal. It never follows a shared-gallery receipt to delete the public copy. Camera deletion is restricted to numbered media under an authorized removable volume root and excludes SPIDCIM originals. A copy on a different drive with exactly the same identity and bytes cannot be distinguished on stock USB. A disconnection can leave a partly removed pair. The app reports confirmed progress and requires a fresh review. [Tests](../app/src/test/java/computer/jakub/hackmera/MediaDeletionTest.kt) cover changed contents, wrong roots, reused shot numbers, missing records and failures between deletions. A camera copy that appears to be already present is checked again by content before it can count as a skip or receive a capture record.

The RAW-only path excludes JPEGs and their records. Phone files deleted inside Hackmera enter **Recently deleted** for 30 days. The app checks file identities before restoration or expiry. Developed JPEGs are independent photos carrying simulation metadata. [DerivedMediaTest](../app/src/test/java/computer/jakub/hackmera/DerivedMediaTest.kt) checks unused numbers, collisions and duplicate returns. Hardware playback of a phone-developed or rotated JPEG remains unverified.

For the system media library tests, install the debug app and its Android test APK on a disposable Android 16 emulator. Run `python3 tools/system-gallery.py emulator-5554` with that emulator’s serial number for the sync checks, including date repairs and recovery from interrupted writes. These checks use synthetic files and require no camera or firmware. For an additional camera video test, use the firmware test environment from the Remote section, including a private LEGACY8 reference, and build the firmware with `make hybrid-remote-lab`. With adb on PATH, run `python3 tools/system-gallery.py ../hackmera-firmware emulator-5554` using the emulator’s serial number. This covers private originals, shared orientation, date repairs, duplicate prevention and Trash recovery. It exercises Android’s media library without a Google account or cloud upload.

For the optional document provider test, first make an empty MediaProbe folder in the emulator’s shared storage with empty DCIM and SPIDCIM folders inside it. Select MediaProbe in Hackmera and allow access. Append `--card-probe` to the command. This additional check returns a synthetic JPEG, DNG, video and verified photo record, imports them back into an isolated directory and tests repeat copies and repair. Only the matching test files are cleaned up. This exercise cannot confirm behavior of physical USB media.

### Film simulations from Gallery

**Open in film simulations** is available on RAW photos only. JPEGs expose recorded settings for viewing. Even a JPEG renamed as a RAW file is rejected. Choosing RAW on a paired JPEG first opens its verified companion. The [matching logic](../app/src/main/java/computer/jakub/hackmera/film/Engine.kt) reuses a simulation with the same values or saves a separate copy without overwriting an edited one. A failed RAW decode leaves the library alone. [GalleryPairTest](../app/src/androidTest/java/computer/jakub/hackmera/GalleryPairTest.kt) covers RAW development, read-only JPEGs and reused filenames.

Film simulation exports keep the chosen recipe, source and orientation through Android's file picker. An export counts as saved only when its bytes can be read back and matched. An untagged RAW uses the Extra detail setting. A recorded width takes priority. Tests cover a source change, rotation, readback failures and reimport of the simulation.

### Backups and two-way transfer

Saved backups lists the newest three private ZIPs first. Expanding the list never changes retention. Removal requires confirmation and rechecks the selected file in the private backup folder. The app preserves imported media, exported copies and the separate private hardware check records. During the supervised restore trial the software archive is needed again after disconnecting, so the app also checks for a pending reinstall receipt. [SavedBackupTest](../app/src/test/java/computer/jakub/hackmera/SavedBackupTest.kt) covers replaced files, unfinished archives and links. [PhoneLibraryTest](../app/src/androidTest/java/computer/jakub/hackmera/PhoneLibraryTest.kt) covers expanding the list, cancellation and deleting one of four test archives.

The gallery accepts media in the root of a backup or under a camera subdirectory such as DCIM/100KODAK. Media-only ZIPs use a stable identifier derived from sorted paths and verified content. Renaming or reordering a ZIP preserves the association with previous imports. A verified empty capture is reported separately. A missing file, unexpected empty replacement or changed checksum still fails verification.

The media-only ZIP includes a valid HMR capture record only alongside its original numbered JPEG in DCIM. The round-trip test uses the extension’s own DNG header, a blank sensor plane and verified JPEG settings. It checks matching before and after restoring the archive, then compares the JPEG, RAW and capture record byte for byte after copying them to a new card. A previously exported ZIP without that record cannot recreate missing settings.

Private imports pin the capture record alongside the original. Replacing, removing or adding a record outside the app prevents copying that shot to a camera. Older copies had no independent fingerprint for that record. Their first read saves the fingerprint after checking the format and the size of the associated JPEG. It cannot prove the previous record was unchanged.

Direct imports verify that a file reported as empty really ends at byte zero. They continue with the other originals and report skips and public-gallery errors separately. A length mismatch stops the import. When returning files to the camera, the app checks the writable card, link, software and file listing again before each copy and rename. Leaving an uncertain temporary file in place is safer than deleting a file on a different card.

### Rotations and phone gallery storage

[Rotations](../app/src/main/java/computer/jakub/hackmera/media/Rotations.kt) follow the original image contents. Gallery reads the full image when decoding it. A verified JPEG and RAW partner share rotations in Gallery and the editor. Ambiguous matches do not carry the change to another file. An unrelated replacement with the same filename, timestamp and size can have a different rotation. **Save original**, card backups and copies back to the camera preserve the original bytes.

On Android 10 and later, Hackmera uses the same JPEGs and videos as the phone gallery. This includes developed JPEGs and media imported from backups. RAW exports use **Save original** or **Share**. Photos and videos marked as NSFW stay private by default. On Android 8 and 9 use **Save gallery copy** to choose a destination. Other apps with permission can see shared files and may back them up online.

[Phone gallery tests](../app/src/androidTest/java/computer/jakub/hackmera/PhoneGalleryBackfillTest.kt) cover changes in both directions, including hiding an NSFW file without treating that as a deletion. When the gallery holds the only working file, Android’s Trash is the recovery path for a deletion in the phone gallery. Permanent removal there leaves no file for Hackmera to restore. An uncertain link or a missing permission requires review.

[Saved library tests](../app/src/test/java/computer/jakub/hackmera/LibraryMirrorTest.kt) cover preserving media and films across an uninstall, verifying stored files, and preventing a failed write from replacing the last completed save. [Card selection tests](../app/src/test/java/computer/jakub/hackmera/CameraCardsTest.kt) cover remembered grants, missing cards and ambiguous drives.

A [shared JPEG](../app/src/main/java/computer/jakub/hackmera/media/PhoneGallery.kt) carries the saved rotation in its orientation tag without recompressing pixels. Hackmera keeps the changed header information needed to reconstruct the camera original. It checks ownership and contents before moving or deleting a file. Manual exports can keep separate orientations. See [GalleryRotationTest](../app/src/androidTest/java/computer/jakub/hackmera/GalleryRotationTest.kt) and [MediaPublicationTest](../app/src/test/java/computer/jakub/hackmera/MediaPublicationTest.kt).

## Card access

A live USB report that the drive is ejected or protected overrides an older writable card record in the overview, gallery transfer, camera checks and settings sync. The firmware can still expose media for backup when its two file maps disagree. It cannot safely replace its last saved status file in that case. The live permission and the Android folder permission are separate. A stock camera only exposes the folder. Live protection flags are covered by protocol and Android unit tests. No physical card was modified to produce this condition.

## Direct date and time

The Settings tab uses the phone's local date and time, including seconds, for an explicit clock sync. A compatible live interface must first advertise support. The hybrid 0.3.2-dev module checks the native setter, proposes the time over USB and reads it back from the clock after applying it. A proposal expires after 1.5 seconds. The app never sends that request to an ordinary USB volume or the web-era Charmera extension. A file that is read later at startup would set an already stale time. Older connections show where to set the clock manually. The phone can read detailed status only with Android's USB permission. Folder access remains independent.

The Kotlin sender exchanged real requests and replies with the firmware USB handler using a desktop pipe. Simulated tests cover midnight on a leap day, a time zone change, the last second of 2099, a changed camera, a lost acknowledgement and stale or missing receipts. Set HACKMERA_CLOCK_TOOL to the firmware build/clock executable to run this optional test. The Fairphone subsequently confirmed a real clock change on the hybrid 0.3.2-dev module. That test did not measure drift or clock retention across a power cycle.

## Independent firmware settings

The independent runtime and Android app exchange HMF settings and HMU1 handoff records. The app preserves the last applied settings until the camera confirms a new fingerprint. A second edit before disconnect updates only the pending copy. Slot and receipt damage block changes without blocking media reads.

The firmware test generated a card with two simulations. The Kotlin test loaded it, reversed their order, enabled date and time on stills and video, and changed the startup mode, date order and sounds. An ARM build independently imported the phone output, verifying the order, icon pixels and each setting. See the [firmware storage test guide](https://github.com/ctrlaltjakub/hackmera-firmware/blob/main/docs/STORAGE.md) for reproduction. Power interruption tests cover four stages of publication.

The time sync tests also passed against the full independent ARM7TDMI program running in Unicorn. The exercise used the real storage, settings, USB and calendar code, a disk overlay, emulated clock registers and a local byte stream in place of a physical USB link. The real v008 clock was separately sampled three times in read-only mode. It agreed with the running calendar within one second. The Android clock implementation later set a real camera’s time using a Linux USB adapter. One proposal and one confirmation were accepted on 0.3.2-dev. The camera reported the current local time within one second. The separate Fairphone test above subsequently confirmed the direct time adjustment on the hybrid build.

## Landscape USB remote

![Quick settings on the hybrid Remote with the round Menu key beside the shutter](screens/remote-quick.png)

The quick settings illustration and the README sunset use the app’s hybrid controls with simulated display contents. The earlier independent simulator appears below.

![Landscape controls and a synthetic sunset from the ARM emulator](screens/remote.png)

The Android app supports two experimental remote profiles. The independent camera simulator uses the full set of buttons. The hybrid v008 module starting with 0.3.4-dev advertises which taps each screen can accept. On a compatible USB connection, Camera offers **Open remote**. Only the foreground remote reads the display. Switch apps or close the remote to stop. The phone does not save the preview or send it to a server.

At SELECT MODE on 0.3.7-dev or later, hold **Up** until **REMOTE - CONNECT USB** appears. Release the button, then connect to the phone while the prompt is visible. The invitation expires after about 20 seconds. Press **Down** to cancel. Nothing is written to the card for this request. For 0.3.4 through 0.3.6 hold Up before and during connection, then release after three seconds. The 160 × 80 picture comes from the same buffer as the camera screen. The camera keeps control of the card. Use Up and Down to move, then Play or Shutter to open Photo or Video. Press Shutter for a picture, or to start and stop video. The top button returns to the menu from an idle viewfinder. Recording disables Back. The camera’s own buttons take priority. The app keeps the original control limits on older versions.

Since 0.3.11-dev, `HNV1` identifies support for Quick settings and Gallery. Hold Up in Photo or select the third menu icon for Quick settings. Tap Play in Photo for Gallery. The phone checks the filename number and playback state before accepting a tap during a movie. A new picture from the same playing movie does not cancel a tap. A different file, mode or playback state does. Remote cannot send a power, delete or format command.

**Shortcuts in 0.3.13-dev.** The extra shortcuts require `HKS1` alongside `HNV1` and the camera’s permission for each action. Hold Play at SELECT MODE for Quick settings or in Photo to cycle flash modes. Shutter closes Quick settings. Tapping Play opens Gallery from idle Video. Older cameras retain the existing controls.

**Switch to files.** Only a fresh offer on the idle menu can enable the button. In the simulator a single request to leave Remote was followed by the normal USB storage descriptors with no change in cable power. A successful request alone cannot establish that Android has detected a drive. The phone retires the old connection even on a lost response and waits for storage detection. After eight seconds it shows manual recovery steps, stops polling and allows the display to sleep. The app never sends a second request automatically. Closing Remote with × sends no command.

**Fairphone 6 observations.** On 0.3.10-dev, Gallery remained on the video thumbnail across two failed attempts to reconnect in storage mode. The phone saw cable power. The camera observed an early USB reset without a subsequent setup request. A third connection worked.

On 0.3.11-dev, gestures sent to the Fairphone app through Android’s debugging tool (ADB) opened Quick settings from the third menu icon and by holding Up in Photo. The app enabled RAW + JPG, took a photo with a film simulation and restored JPG. Storage opened on the first connection from the menu. The phone imported both the JPEG and DNG. The camera reported six changed allocation table sectors, all six verified, with no errors. This check covered the observed changes only.

Gallery on 0.3.11-dev showed `MOVI0047.avi` with the controls disabled. The camera treated the filename number as a position in the file list. On 0.3.12-dev the phone browsed from `PICT0048` to `MOVI0047` despite gaps in the numbering. Shutter paused the six-second movie at two seconds, but the phone still showed **Playing**. Pressing Shutter on the camera resumed playback and the movie finished normally.

After 5.2 seconds unplugged, reconnecting from the movie thumbnail failed on 0.3.12-dev. Both USB attempts ended without a setup request, including the retry. The second lasted 102 camera ticks and saw one reset at tick 1. Unplugging, tapping Power once to return to SELECT MODE and reconnecting restored storage without a restart.

On 0.3.13-dev the phone showed **Paused** at two seconds, resumed the same movie and stopped at its thumbnail with a slower Back press. It opened Quick settings by holding Play on the menu, returned to Photo with Shutter and entered Gallery with Play from idle Video. When the camera display had gone to sleep before the app opened Remote, the phone could still browse the menu. A physical Up press woke the display and enabled **Switch to files**. Android saw storage 1.127 seconds after the old USB interface disappeared. The camera reported no power drop and no failed probe. The app verified the new version and settings and opened all 45 photos, three RAW entries and three videos in its index.

On 0.3.14-dev the Fairphone verified a full card backup, copied the new card module and confirmed its version and settings on reconnect. After roughly 175 seconds at SELECT MODE without opening Remote, the phone opened Remote and offered **Switch to files** without a physical button press. Storage appeared with the same cable connection. We did not independently observe the physical display during the wait. Automatic clock sync also corrected the reset camera clock to the phone time.

In a separate physical run on 0.3.14-dev, the phone used the round Menu key to close Quick settings, opened Gallery in Photo and played the same six-second movie. Reconnecting directly from its stationary thumbnail yielded storage on the first attempt. Android observed 6.877 seconds from Remote disconnect to storage detection. The camera recorded one power drop and no failed probe. This is a single success, so keep the menu fallback.

**Simulator checks.** The 0.3.11-dev tests cover one retry from an idle thumbnail and verify that a cable drop, button press, second reset or late reset cancels it. They also check a reconnection during a settings write and verify the new value after restart.

The simulator reproduced the stale **Playing** status when v008 drew the pause icon before updating its playback state. On 0.3.13-dev the next request can report Paused for that same movie without another screen update. A separate USB experiment asks the controller to disconnect after Remote and between attempts. The model checks the controller state. Physically unplugging and reconnecting from a Gallery thumbnail after the controller change still needs a separate test.

A test checks the Android gallery reader against a complete movie written by the emulated camera, including its frame index and audio blocks. It supplies simulated image and audio data. To exercise the touch sequences, use a disposable emulator with both debug APKs installed, export LEGACY8 and build the firmware’s remote candidate as described in the [remote test guide](https://github.com/ctrlaltjakub/hackmera-firmware/blob/main/docs/REMOTE.md#reproduce-the-v008-tests). From the Android repository use the Python interpreter with Unicorn installed and replace the example emulator ID.

```sh
python3 -B tools/remote-test.py ../hackmera-firmware emulator-5570 --hybrid-photo
python3 -B tools/remote-test.py ../hackmera-firmware emulator-5570 --hybrid-video
python3 -B tools/remote-test.py ../hackmera-firmware emulator-5570 --hybrid-navigation
python3 -B tools/remote-test.py ../hackmera-firmware emulator-5570 --hybrid-files
```

The navigation test holds Up in Photo, toggles RAW twice in Quick settings, takes two pictures and checks the selected file after each arrow tap. It verifies that browsing makes no changes to the simulated card.

The files test taps **Switch to files** on the Android screen. The simulated camera checks that it receives one request and no follow-up button or screen polls. It then responds to a simulated USB host as a drive. The Android test checks that the waiting screen replaces the previous controls.

The Photo and Video UI sequences passed on a disposable emulator. Photo saved one JPEG. Video recorded, stopped and returned to the menu with a complete AVI file. These tests do not save screenshots or read a physical device. Only the test process receives the synthetic AVI over a local pipe after the simulated session. Sustained USB frame rate and microphone quality are unmeasured.

One previously modified SP140A and 0x9109 camera ran the same 0.3.4-dev module after a card update from 0.3.3-dev. The Fairphone 6 mirrored the main menu and a changing Photo preview. Phone taps took a photo, started and stopped a short video and returned to the menu. The phone lost USB about ten minutes after connection, after recording stopped. The cause remains open. On ordinary reconnect the app confirmed startup, verified the settings and removed the parked module. A new backup matched all earlier media. The JPEG decoded at 1440 × 1080 with a valid shot record. All 142 video index entries referenced 95 distinct decodable 1440 × 1080 pictures. The AVI contained 16 kHz mono audio. RAW was off.

A separate simulation reproduced idle shutdown during screen polling with 0.3.4-dev. In 0.3.5-dev each valid request to read the camera screen counts as activity. Closing Remote stops the requests so the camera can sleep again.

On the same camera the Fairphone verified a 0.3.4-dev to 0.3.5-dev card copy. All entries matched the previous backup. In Remote the user pressed the camera’s Down button once. Both screens selected Video. The USB session lasted over 13 minutes and a phone tap returned the selection to Photo. The app also rejected a tap during menu animation. A single longer session does not determine why the previous one ended or guarantee future uptime.

On the first attempt to switch back to storage, the phone reported cable power but no USB device and the camera screen was black. Power brought back the menu immediately without the boot logo. Reconnecting from the visible menu restored storage. The phone verified 0.3.5-dev with the saved settings and completed cleanup. The failed attachment has no confirmed cause.

A separate replay reproduced a missed reconnect with a 0.51-second interruption of cable power. The camera observed 13 of the required 18 consecutive unplugged samples before power returned. Remote had ended, but the disk service never saw a new attachment. The screen slept after about 155 simulated seconds without polling. A longer unplug and a brief Power press restored the menu and then storage. The actual cable timing was not measured. An automatic retry in a separate experiment interrupted video recording, so this build leaves the original cable handling intact.

The v008 menu changes the size of its selected icon even when no one presses a button. In its small phase, three different menu selections can show identical pixels. From 0.3.6-dev the camera includes the selection with the captured screen. Android can keep a tap through the animation and still reject one if a physical button changed the selection. Older modules retain the original pixel check.

A card update that explicitly reports a refused startup is separate from an update awaiting its first restart. A user can restore the previous card file only if both complete versions, the same settings, the card and the connection still match. An unfamiliar or incomplete startup log cannot trigger automatic cleanup.

The Fairphone verified a 0.3.5-dev to 0.3.6-dev card update and confirmed the new version and settings at startup. Only the module and startup record changed in the next backup. On two attempts to hold Up and connect from the menu, the camera opened storage. The first log included **Remote available**. The emulator accepted the same two-second pre-hold and three-second post-hold, including on the lab program and with delayed card mounting.

On 0.3.6-dev a five-tick interruption in the Up contact at the first power sample sent a simulated camera to storage even with Up held for the rest of the connection. The real button signal was not recorded. On 0.3.7-dev an explicit long press requests one Remote session. The original controller still waits for stable power. A connection that begins before the deadline can finish after it. Tests check the visible banner, the clean mirrored image, physical cancellation, late attachment, brief cable interruptions and a subsequent ordinary disk connection. The simulated host never mounted the card.

On 0.3.7-dev the camera displayed **REMOTE - CONNECT USB** before connecting. The Fairphone detected Remote without a drive. Down selected Video, Up returned to Photo and Play opened the expected mode in both cases. The phone sent these taps while the selected icon was changing size. No new capture was requested during this test.

After closing Remote, unplugging for ten seconds and reconnecting from the menu, the phone supplied power but did not detect a USB device. The menu stayed on screen. A full power cycle while unplugged followed by a normal connection restored storage. The phone confirmed 0.3.7-dev with the saved settings and read the card’s media. The physical cause of the missed connection is unknown.

The [three-step guide](screens/remote-guide.png) shows just the steps for the last detected version. Without a known version it shows the current steps and puts the older method under **Need help?**. While a transfer is active it shows a wait message instead of unplug instructions.

Android shows when the guide is waiting for a camera and brings **Open remote** to the top once it detects one. The user must tap to open a live view. A progress indicator occupies the screen until the first picture arrives. The physical camera buttons remain available.

The next Fairphone trial with 0.3.7-dev showed the connection indicator and **Open remote** button. On the first attempt to return to storage, the phone saw power but no USB device for 188 seconds. The camera displayed the menu or live picture. Unplugging and connecting again restored storage without a camera restart. These observations distinguish a missing USB device from a missing Android folder permission. They do not establish which part of the connection failed.

The 0.3.8-dev card module added a temporary count of connection attempts, power drops and USB resets. The debug app reads it once on a compatible storage connection. The release app never asks for it. After Remote, the real camera detected power and an early reset but received no setup request during a 107-tick probe. Android registered cable power only. A second connection succeeded.

On 0.3.9-dev, the same camera and phone returned from Remote to storage with one unplug and reconnect. The cable was out for about 3.7 seconds. Android detected the drive interface 1.48 seconds after connection and mounted the card after 3.04 seconds. The camera recorded no missed probe on that run. It did not need the new limited retry. A simulated replay tests that retry separately.

Remote and storage are mutually exclusive. If Remote opens during an outstanding card update, the app keeps verification pending until storage returns. Closing Remote sends no stop command. If the link drops during recording, check the camera screen and, if necessary, use its shutter to stop recording before reconnecting.

The [rear product photo](https://www.jbhifi.com.au/products/kodak-charmera-digital-keyring-camera-blind-box) and the test camera informed the proportions. The art is original. The front and rear have the same silhouette on a 66 by 28 grid. Artwork generation checks every mirrored outline pixel. The bezel uses a darker shade of Ink to separate it from the unmodified LCD colours. The screen fills 30 by 15 units inside a 36 by 18 bezel. Compared with the physical camera, this halves each border and increases display area by 56%. The screen centre follows the centre of the phone window even though the strap loop and keys are asymmetric. Small drawn keys and large adjacent controls respond to the same gestures. Only the large controls are exposed to accessibility services.

The right-side controls have at least 15 dp of clear space at the tested phone sizes. The instrumentation suite checks their bounds, target sizes, gesture mapping and LCD alignment. Android 8 and 16 phone emulators rotate to landscape. On [Android 16 large screens](https://developer.android.com/about/versions/16/behavior-changes-16), the system can keep a portrait window. We also ran the linked camera test at 800 × 1200 dp in portrait. The same controls remain available, with a hint to turn the tablet. The logo on the connection screen has a separate test for overlap at this width.

The desktop unit tests check damaged pages and headers, a lost response, stale permissions to press, blocked input, counter wrap and the race between a new tap and a scheduled refresh. A cross-project test runs the Kotlin protocol against ARM code. For touch testing on a Linux workstation, run `make remote-arm` in the firmware tree, install both debug APKs on a dedicated Android emulator and run the following command using a Python interpreter with Unicorn installed.

    python3 tools/remote-test.py ../hackmera-firmware emulator-5570

Replace the emulator ID with your test emulator. Add `--screens build/remote` to capture its two test screens. The test-only socket crosses a local ADB reverse connection. It is absent from the application APK. The ARM system processes taps through the simulated register interface, captures a synthetic sunset and saves to a disposable card overlay. A separate physical v008 lab ran the isolated renderer and switch logic over real USB. Real live image capture while operating the independent USB controller is still unverified.

## Update checks

The Camera screen separates Install, Update and Restore. The independent update protocol has **no qualified hardware profiles or public release key**. The separate [hybrid first installation](ORIGINAL.md#experimental-first-installation) can prepare a v008 installer for a retail camera after explicit risk acceptance. In particular a private copy of a modified chip is not a factory image. A JPEG header or legacy sensor check cannot authorize a download or a flash write.

For a qualified independent device the app can check a 256-byte signed release header on connection. The check can be disabled. It sends no card information. GitHub receives the ordinary HTTPS connection. Only an explicit request to update initiates backup and firmware transfer. An offline signed package uses the same checks. Both the included board list and the signed release must approve all four hardware values. No trust material comes from the network, selected device or file.

The phone matches the current USB record against the card, saves and re-reads the camera backup, confirms the drive and connection again and transfers into temporary camera memory. The app persists a receipt before requesting physical confirmation. A second check after startup requires a newer session, matching card, hardware, reported build and version, working sensor and confirmed boot. The previous working version is reported separately. An interrupted or unverified transfer never prompts an automatic retry.

For local integration tests build `make download share` in the firmware tree. Point HACKMERA_TEST_FIRMWARE to its build directory and rerun `./gradlew testDebugUnitTest --rerun`. This uses a temporary test key and non-executable synthetic packages. The Kotlin sender and C receiver communicate through local pipes with emulated storage. Tests include a stale card, an unauthorized profile, rejected consent, interrupted transfer, lost final reply, verification after restart and fallback. Physical firmware installation and USB upgrade transport remain untested.

For a second, packet-level integration test, build `make runtime-arm wire-arm` as well. Set HACKMERA_TEST_ARM_PYTHON to the absolute path of a Python interpreter with Unicorn installed and ensure arm-none-eabi-nm is available. The Android transfer test then runs the ARM camera runtime with a simulated USB controller, clock, SD card and software banks. It repeats disconnection, altered checksums and a lost final reply. After a successful transfer the emulator replays measured button levels to test confirmation, tries the signed fixture and checks the resulting bank selection. This exercises the installer logic with synthetic data. No camera is programmed.

The connected Android 8 and Android 16 emulator tests cover signed headers and damaged headers, the safety screens with no known board, touch drawing, and image processing parity. On Android 16 a system key provider advertised Ed25519 but rejected import of the external public key. The app uses the same Monocypher verifier as the firmware on systems without a suitable importer.

## Minimal startup test over USB

The debug variant's Camera tab recognizes the dedicated `Hackmera startup lab` interface. It appears only for that interface. Grant USB access, open the matching private test session file and tap **Restart camera**. The app reads the old report again and sends one command. It accepts a result only when the same session returns with a new boot number, the expected program and a matching new record count. An unconfirmed write is never retried automatically.

This command is limited to the independent startup test. It is absent from the release variant, Kodak firmware and legacy Hackmera. It cannot install firmware or restore a camera. A future normal update will require a verified post-update report. A return to Kodak firmware would need another check because Kodak cannot answer Hackmera's command.

For the optional cross-project unit tests build `make minimal-usb standalone card-startup` in the firmware repository. Set HACKMERA_TEST_FIRMWARE to its absolute build directory and HACKMERA_TEST_ARM_PYTHON to the absolute path of the Python interpreter with Unicorn installed. Run `./gradlew testDebugUnitTest --tests '*StartupSessionTest*'`. The Kotlin client drives two complete software restarts on each of three emulated ARM programs. The second model uses the early clock and gate values measured on the board. The third starts on battery, verifies and loads a signed startup program from two nonadjacent parts of a virtual card and connects after saving its first report. The guest checks the three launches against the card journal and verifies that the next cold start skips the spent file. The client checks that each report has a consistent clock sample and that only bit 8 can change during startup. The virtual guest supplies a disposable session. This test never opens the computer’s USB devices.

## Hybrid program preparation

**First installation on an untouched factory camera is unverified.** On an already modified camera the Fairphone verified each card update from 0.3.7-dev through 0.3.14-dev. It confirmed the running version and settings after each of the last three updates. A card backup cannot recover a camera that loses power during the internal rewrite.

On 30 December 2026 a Fairphone 6 prepared a supervised restore from a known experimental program on one SP140A camera with display ID 0x9109. Two full internal reads agreed before the transfer. The phone verified the Kodak v008 file. Upgrade reached 100% and the owner confirmed that Photo and Video both showed live images after restart. On reconnect the phone found the original card and verified the restore file again. The ordinary USB drive cannot report the running Kodak program. The diagnostic source exception is restricted to a private test build.

On the same day the Fairphone reinstalled Hackmera 0.3.13-dev on that restored camera. The private test build required its own record of the successful restore for this card. The owner saw Upgrade reach 100% and a live Photo preview. Android verified the running version, the SP140A sensor, display ID 0x9109 and a fresh startup record before removing the installer. Existing settings loaded. An independent comparison with the backup verified every media file and found only the expected change to the startup log. This was a reinstall with an existing card. First installation on an untouched factory camera remains untested.

See [original software and recovery checks](ORIGINAL.md) for what a verified file establishes. The Android emulator exercised the actual HTTPS download and readback using a disposable private directory. Test cards cover both permitted program variants, unexpected software, damaged backups, removal during staging and cleanup, and a change to the files while awaiting the final USB response. The user must confirm a full charge. Early stock battery readings can show three bars before the camera has sampled the battery.

Only the verified v008 program is accepted. A complete private chip read must also have the expected erased gap after the program. Settings and photographs from the chip never enter the update. The original stays untouched. The app checks the loader, extension, program and both possible installer fingerprints. The two installers differ in the handling of the startup sound. Both retain the original startup artwork and skip the clock reset on the first startup. Restoration requires the exact unmodified program. Preparing the files in memory grants no permission to write a drive.

FirstInstallTest uses disposable card folders. It checks refusal on known hardware, other modifications, non-root drives, pre-existing phone storage, unavailable space and late changes. It interrupts each creation, write, rename and cleanup operation. FirstInstallScreenTest verifies separate consent, changing cameras, cancelling, read-only re-selection, waiting for live verification and finishing. These tests do not establish which physical volume belongs to a USB interface or guarantee that a phone flushes writes before removal.

The local integration test uses a private v008 file in `HACKMERA_TEST_ORIGINAL` and the firmware repository’s `hybrid/tests/fixtures` in `HACKMERA_HYBRID_FIXTURES`. Set `HYBRID_TEST_OUTPUT` to a private, temporary directory outside both repositories. Run `./gradlew testDebugUnitTest --tests '*HybridKitTest*' --tests '*FirstInstallTest*' --rerun-tasks`. Then run `make test-hybrid` in the firmware repository with the same output directory and `LEGACY8` pointing to the same original program. With first-install.cfg present, the startup test also runs the exact Android default image with its installer still on the simulated card. It checks the settings fingerprint and live link record on display 0x9109 and verifies that the extension declines to run on 0x9107. Run the full Android suite after generating current `build/hybrid/status.bin` and `build/hybrid/clock-link.bin`. The separate candidate runs write to `build/hybrid/candidate/` and do not replace these recordings. Remove the private output directory afterwards. It contains local program copies. Never share them or include them in a release.

### Rehearse installation and restore with Android storage

Use a disposable Android emulator with the debug app and its test APK installed. Create an `InstallProbe` folder at the top of the emulator’s internal storage with two empty child folders, `DCIM` and `SPIDCIM`. Select `InstallProbe` in Hackmera, wait for the Camera tab, then close the app and remove just the two empty folders. This preserves Android’s permission while leaving an empty test directory. Keep an authorized local v008 program outside both repositories. Set `LEGACY8` to its absolute path and build the firmware components with `make hybrid-kit build/checks-8.module build/reserved-8.module`. Use a Python environment with the firmware test dependencies and `adb` on PATH. Replace the emulator serial and firmware directory below with your own.

```sh
python3 -B tools/provider-cycle.py --emulator emulator-5576 --firmware ../hackmera-firmware
```

Run the command again with `--delayed-startup` on a separate fresh emulator to check compatibility with the legacy delayed chime. This is a test variant only. Each run verifies the configuration, program digest, filename, time of the startup sound request relative to loading the card module, and backup of the selected program. The guest observes the request to play the chime. It does not record physical audio.

[StartupSoundTest](../app/src/test/java/computer/jakub/hackmera/StartupSoundTest.kt) covers a card moved between the two installation types. The app uses timing from the same complete, matching startup as the applied settings. A missing or ambiguous timing field leaves the saved preference intact. A sound report cannot authorize a firmware change.

The runner accepts only an emulator, checks its storage path and saved folder permission, then stages a synthetic photo and a local test program. It alternates between Android’s document provider and a simulated v008 camera. It exercises installer staging, live startup confirmation, a two-pass chip read, restore preparation and cleanup. The guest supplies the USB responses as files. This bypasses USB permission, cable timing and phone-to-card write durability. Discard the emulator after the test. Its private storage contains copies of the local test program.

### Rehearse a card-only update

These optional comparisons use earlier development modules retained by testers. They are not included with the initial public source. The current build and its ordinary checks do not require this archive.

Use another empty emulator folder and app state as described above. Keep the Gradle-generated `first-install.cfg` in `HYBRID_TEST_OUTPUT` and set `HACKMERA_PREVIOUS_MODULE` to the path of the verified 0.3.14-dev module. Run the same command with `--card-update`. A virtual camera first loads 0.3.14-dev. Android checks its matching live report and archives the photo, settings and old module. After the transfer the previous startup log must leave the backup in place. The second virtual startup runs the actual 0.3.15-dev file copied by Android. The test verifies both the new log and response before Android removes the old file. The settings and media must match the initial files. No installer is present at either startup.

For optional recovery unit tests, set `HACKMERA_MODULE_0313` to the verified 0.3.13-dev module, `HACKMERA_MODULE_0312` to the verified 0.3.12-dev module, `HACKMERA_MODULE_0311` to the verified 0.3.11-dev module, `HACKMERA_MODULE_0310` to 0.3.10-dev, `HACKMERA_MODULE_039` to 0.3.9-dev, `HACKMERA_MODULE_038` to 0.3.8-dev, `HACKMERA_MODULE_037` to 0.3.7-dev, `HACKMERA_MODULE_036` to 0.3.6-dev, `HACKMERA_MODULE_035` to 0.3.5-dev, `HACKMERA_MODULE_034` to 0.3.4-dev, `HACKMERA_MODULE_033` to `build/hybrid/legacy-033/v008.arm` and `HACKMERA_MODULE_032` to 0.3.2-dev.

## Hardware reading over USB

A working v008 Hackmera installation can run a single-start check. During that session, the optional Hackmera ID connection offers the same hardware report that the phone requested on the card. USB permission is separate from selecting a folder. Android compares the full reports, including the phone's unique request. A previous report by itself has no authority. The ordinary Generalplus disk never receives Hackmera requests. On one camera the instrumented check returned identical results through both paths with a laptop host. A prior check without instrumentation produced no record. A missing reading cannot approve an update or restore. The experimental first installation keeps the hardware explicitly unverified until the modified camera reports both parts.
