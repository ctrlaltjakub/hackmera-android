# Original software and recovery checks

Hackmera checks the v008 file separately from the camera’s SP140A sensor and 0x9109 display. The first check is always required. The second is unavailable on an ordinary Kodak USB drive. The experimental first installation below lets an owner proceed with that uncertainty after a separate warning.

## What the camera can tell us

The ordinary camera drive exposes the card. The [manufacturer’s guide](https://www.kodak.retopro.co/pages/kodak-charmera-keychain-digital-camera-quick-start-guide) documents the disk and webcam modes. We have no verified method to export an untouched factory chip or to read both component IDs from those interfaces. In a simulated v008 card update the first chip operation erased the first block. The updater read back the bytes it had just written. Installing a reader this way would lose the original first. The firmware repository has the [reproduction procedure](https://github.com/ctrlaltjakub/hackmera-firmware/blob/main/docs/ORIGINAL.md#reproducible-checks).

On a working, supported Hackmera installation the optional hardware check can back up the chip as it is now. This can include personal settings, photographs and earlier modifications. Keep the ZIP private. Never rename a chip backup to an update filename. Each new check pairs the hardware request with the backup request. The app checks the scan, the receipt for both reads, the stored image and the live USB response from the same camera startup before preparing a restore.

## When Hackmera finds another modification

If **Possible camera modification** appears, open **Camera → Camera software** to see what the app found. **Keep the camera connected if there is an update file on the card. Starting the camera could run it.** Use **Camera → Full card backup** and check the recovery instructions for the modification you used. If you don’t know what is installed, stop before making any software changes. Deleting files or swapping cards can hide the evidence while leaving the internal program unchanged.

| What the app examines | What the result means |
| --- | --- |
| Card filenames and log text | A matching installer name, a known settings file or a distinctive opening line in the startup log is a clue. Files can survive a restore or come from another camera. The absence of clues cannot establish that the camera still runs Kodak software. |
| The card’s `HACK.BIN` | Hackmera compares its contents with known releases. An existing module blocks first installation. Even a recognized module alone cannot confirm what ran. |
| A file selected on the phone | The app compares its SHA-256 fingerprint, calculated from the file contents, with known programs. A recognized modification is rejected as a source of original software, even after renaming. A matching file identifies only that copy. |
| A verified chip backup | The [installed program check](../app/src/main/java/computer/jakub/hackmera/camera/InstalledProgram.kt) recognizes a smaller set of program regions separately from private settings and photos. It also distinguishes some earlier Hackmera builds with custom sounds. A previous check on a movable card cannot authorize a change to the connected camera. |

The [recognition list](../app/src/main/java/computer/jakub/hackmera/camera/ModificationEvidence.kt) contains the names and fingerprints of **38 modified builds** from the [Charmera Toolkit v0.27 catalog](https://github.com/daemond-dev/charmera-toolkit/blob/de8b1f3d31abd7d60a150aa8d8fefce3fabd8031/charmera_toolkit/recipes.json). Entries without modifications are excluded. The app includes no copies of those programs.

Additional fingerprints come from [Charmera RAW](https://github.com/filmicgaze/charmera-raw/blob/d4cfe7a00b89fa939e6e9e1c8ef88a3d1ed6a378/firmware/README.md), [More Pixel Filters](https://github.com/Demon0H/charmera-more-pixel-filters/blob/7c36d2eee9e00f1f924763aabcf73e73724ac8d2/firmware/modified/SHA256SUMS), its [bridge manifest](https://github.com/Demon0H/charmera-more-pixel-filters/blob/7c36d2eee9e00f1f924763aabcf73e73724ac8d2/firmware/bridge/manifest.json) and the [Toolkit research report](https://github.com/daemond-dev/charmera-toolkit/blob/de8b1f3d31abd7d60a150aa8d8fefce3fabd8031/docs/13-PHASE1-REPORT.md). The [Charmera Film Mods installer name](https://github.com/Hyperlite-Media/charmera-film-mods/blob/a18139c434f666c18d151cc2d5b5a9c3e9a1c2c0/docs/INSTALL.txt) is a filename clue only.

A [full card backup](../app/src/main/java/computer/jakub/hackmera/media/Archive.kt) preserves recognized settings and support files alongside your media. These include `HACK.INI`, `HACKEDGE.TXT`, `HACKKEYS.TXT`, `HACKTIME.TXT`, `LASTFILM.DAT`, `SENSOR.TXT` and `SUPPORT/MONOTAB.BIN`. See [Charmera EX](https://github.com/99z/charmera-ex/blob/9ceedbdefd4abead9b030c65206921ebe028e593/docs/INSTALL.md), [EX RAW+](https://github.com/Jcscape/charmera-ex-raw-plus/blob/74d0c3e6d0557e41f9b9530e6130e9a59f4300b6/mods/last_film.c) and [Toolkit usage](https://github.com/daemond-dev/charmera-toolkit/blob/de8b1f3d31abd7d60a150aa8d8fefce3fabd8031/docs/07-USAGE.md).

The backup omits update installers and unrelated files. **Photos and videos only** omits these settings. Importing media from a backup never restores another project’s software or settings.

## Where the original comes from

In Camera → Camera software choose Install or Restore. **Use my original file** checks a local .bin or full 2 MiB chip image. The latter must contain the exact v008 program with the expected erased space up to the settings area. Only the program is kept in Hackmera's private phone storage. The app never uploads the file, the backup or any photos to get firmware.

**Download from GitHub** requests the same file from a [pinned community archive](https://github.com/the-dumping-grounds/charmera-firmware-v008_test/blob/57f517e959d6147ec636202bce99e03175fa8ef9/README.md) after a tap. The [public restore release](https://github.com/Hyperlite-Media/charmera-film-mods/releases/expanded_assets/Charmera_Restore) independently lists its fingerprint. This is a community source. We have no evidence that Kodak distributes this file directly. The app includes no Kodak firmware and makes no claim that this is the exact software supplied with an individual unit.

| Reference | Expected value |
| --- | --- |
| Program length | 1,478,656 bytes |
| SHA-256 | `5b352e46f1f52175cb4da2278be8db32ecc36be4943424d58cfd8e2cc9c4386f` |

Open **Source and file details** to compare the expected fingerprint and view the source. An unexpected file is rejected even when its name matches. The [private copy](../app/src/main/java/computer/jakub/hackmera/camera/OriginalStore.kt) is verified again before use. Remove it with **Remove copy from phone**. Verifying the reference leaves the camera unchanged. Never copy it to a card by hand.

## Experimental first installation

**A wrong build may disable photo and video capture. Even on the intended hardware a failed write could prevent startup and recovery over USB.** A verified card backup protects the photos and videos it contains. It cannot restore a camera that no longer starts.

The [first-installation flow](../app/src/main/java/computer/jakub/hackmera/ui/FirstInstall.kt) has been tested in simulation. On one previously modified camera a supervised Android test restored Kodak v008 and reinstalled Hackmera using the same card. The test used the existing settings and a private record of the restore. A phone connecting to an untouched factory camera has neither. First installation on such a camera remains untested. First installation resets settings and rewrites the internal program, including the part that starts the camera. Removing the card cannot undo that rewrite.

1. Open Hackmera before connecting the camera. Leave the card inside and connect by USB-C. Android must expose one compatible storage device and its writable removable drive. Choose the top folder containing DCIM and SPIDCIM. If the drive was already present when the app started, the app may ask for a reconnect **before copying** to distinguish the camera from storage already in the phone.
2. In Camera → Camera software → Install, verify Kodak v008. Only use this option on a camera still running its original Kodak software. A clean card cannot prove which program is installed. If you have evidence of a different hardware version or modification, stop.
3. Confirm that the camera is fully charged, it is running the original software and you chose its own card. Read the permanent damage warning and review the installation. Only the final confirmation starts preparation.
4. Keep USB-C connected until the copy is verified and Android finishes writing. If media is present, the app automatically saves and verifies a card backup on the phone first. It verifies the extension and the default settings, then activates the verified installer last. If the copy is interrupted, reconnect and check the status before powering on. Cancellation only removes matching files before the first startup.
5. Turn on the camera with the prepared card inside. Leave Upgrade powered until 100%. If it stalls, keep it powered. At 100%, hold Power for two seconds to switch off. Turn it back on and wait for the menu. Reconnect and allow USB access. The app checks the running build, both components and the card’s startup record before offering to remove the installer. If the check fails, don’t repeat the installation.

The [simulated update](https://github.com/ctrlaltjakub/hackmera-firmware/blob/main/docs/ORIGINAL.md#how-much-does-installing-the-loader-rewrite) changes 139 bytes of v008 in the normal image, including the loader, version and clock handling. The updater still erases 24 blocks starting with block zero. The first hardware check in the extension happens **after** that rewrite. The normal image keeps the original startup artwork and sound. The camera starts at the original menu with high detail, RAW off and one example film simulation.

### Startup sound

Leave **Allow muting the startup sound** off to keep Kodak’s original timing. The camera plays its chime before reading the card, so Settings shows it as locked on.

Switch this option on during first installation to make the chime adjustable later under **Settings → Camera sounds**. It starts enabled and plays after Hackmera loads. With a missing or unusable Hackmera card the camera starts silently. The artwork and original sound recording stay unchanged. A card update cannot change the timing on an existing installation. Avoid reinstalling just to change this choice.

The optional program differs from the normal one by four bytes in the first erase block. Both installers rewrite that block, even with the default choice. Changing the option clears the two confirmations. The app verifies the exact program, configuration and filename for the selected timing before activation and during recovery. A delayed-sound installation needs this app version or later to finish an interrupted transfer.

### If copying or startup is interrupted

The phone reserves space for a startup report and two settings saves, so the camera can reuse that space on first boot. Each reservation carries a temporary marker unique to this installation. The phone records the intended drive and file fingerprints before writing. It marks the installation as potentially active **before** the last rename. If the phone loses a reply, Hackmera inspects the actual files again.

- **Cancel before startup** removes only recognized files from this preparation. Once the installer could have become active, cancellation requires the same uninterrupted connection and all three unchanged markers. If the app closed or the camera disconnected, assume it may have started.
- **Finish installation** reads the live version, sensor, display and current card record again. A previous report or a card moved between cameras cannot confirm success. The app turns this installation’s tag into a stable card ID (`HMLINK.ID`). If the phone loses the final reply it can check this ID again, even if a restart has already changed the log.
- **Remove installer only** is available in USB drive mode if Upgrade never started or has finished at 100%. When the files match, this removes the installer and temporary files while keeping the module and settings. The installation remains unverified. If Upgrade is still running, leave the camera powered.

A previous unsupported result or conflicting software on the card can prevent installation. An earlier successful reading by itself never enables a new update or restore. Development cameras with experimental internal programs are excluded from the normal restore path, even if they can run the same card module.

## What is available in this experimental build

- **Stock or unknown camera.** Gallery, backups and local file verification remain available. Only the first installation described above may proceed with unverified hardware. A known mismatch, previous check, pending operation or evidence of modified software blocks this path.
- **Supported web installation.** A verified hardware and software check enables a card-only migration. A running, supported 0.3.1-dev extension can provide a live link for its card-only update. The user starts each update. No install file is used.
- **Finishing a card update.** A verified copy still needs a real startup. Reconnect in normal storage mode, grant USB access and keep the drive writable. The app checks the live response against the expected version, sensor, display, settings and startup log before deleting the previous module. If cleanup is interrupted, finish that step before editing settings or adding files. A saved log or Remote connection alone cannot establish that the camera ran the new software.
- **Restore.** This development path is tested with disposable drives and emulated camera software. It requires the current board-checking card extension, verified original, full-charge confirmation, explicit risk acceptance, a matching live hardware check and a fresh, verified chip backup of the exact supported Hackmera program. Earlier or customized programs are excluded from this restore test. The app saves a separate card backup. Only after verification does the original file get its active name. A random transaction marker lets the app recognize its own files after an interruption.
- **After restore.** Wait for the camera to reach 100% before turning it off. If it stalls, keep it powered. Check Photo and Video after restarting. Returning to disk mode alone cannot prove success. Reconnect and use the explicit cleanup action. It removes only the verified restore transfer. The earlier card module and settings stay in place. A private receipt prevents old records on that card from re-enabling settings sync until the app sees a matching live Hackmera startup.

A matching drive *or* a matching card marker keeps the previous restore warning active. A live Hackmera startup can retire that warning only for an unambiguous match of the original drive and marker together. A copied marker alone cannot clear the original card’s warning. The phone retains the anonymous receipt.

A restore can reset settings and remove the means of verifying hardware for a future reinstall. First installation is unavailable on a card with a previous restore receipt or leftover Hackmera files. The app preserves that history because a stale boot log cannot confirm the running program. A new installation on a separate clean card would still have the original first-installation risks. A backup cannot guarantee recovery if power is lost during an erase.

## Testing

See [coverage](COVERAGE.md#hybrid-program-preparation) for local cross-project fixtures. [ModificationEvidenceTest](../app/src/test/java/computer/jakub/hackmera/ModificationEvidenceTest.kt) covers renamed packages, similar filenames, unmodified Toolkit entries and conflicting evidence. [ModificationArchiveTest](../app/src/test/java/computer/jakub/hackmera/ModificationArchiveTest.kt) checks settings-only cards, backup exclusions, readback and media-only imports. The installation and restore tests exercise untrusted files, consent, loss of a connection at each card operation, mismatched hardware and cleanup.

ReferenceDownloadTest uses a fresh test directory on Android and deletes its copy afterwards. It makes a real network request only when run with the instrumentation argument `fetchReference=yes`.
