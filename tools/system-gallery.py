#!/usr/bin/env python3
"""Verify synthetic gallery copies on a disposable Android 16 AVD only.

Install the debug and test APKs. Run with only the emulator serial for sync
checks. For the full suite, export LEGACY8, build hybrid-remote-lab and pass
the firmware checkout first. Use its Python environment. For --card-probe
select internal MediaProbe in Hackmera beforehand. It must contain only empty
DCIM and SPIDCIM directories, optionally also empty RAW and HMETA directories.
"""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
from unittest.mock import patch


APP = "computer.jakub.hackmera"
RUNNER = APP+".test/androidx.test.runner.AndroidJUnitRunner"
CACHE = "cache/test-guest.avi"
CLIP = "7f94359aefeec6568faf4e1ecf95639182551e098b4e385e0061453e33c54188"


def movie(firmware):
    """Keep the guest’s verified movie in memory. All source frames are synthetic."""
    if not __debug__ or not os.environ.get("LEGACY8"):
        raise SystemExit("Set LEGACY8 and run Python with assertions enabled")
    os.environ["LEGACY8"] = str(Path(os.environ["LEGACY8"]).resolve(strict=True))
    firmware = firmware.resolve(strict=True)
    if not (firmware/"build/hybrid/remote-candidate.lab").is_file():
        raise SystemExit("Run make hybrid-remote-lab in the firmware tree first")
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(firmware/"migration"))
    here = Path.cwd()
    try:
        os.chdir(firmware)
        import remote_video as video
        verify = video.verify
        clips = []

        def capture(host):
            data = verify(host)
            clips.append(data)
            return data

        with patch.object(video, "verify", capture):
            video.run("candidate", "remote")
    finally:
        os.chdir(here)
        sys.path.pop(0)
    clip, = clips
    if len(clip) != 1049088 or sha256(clip).hexdigest() != CLIP:
        raise SystemExit("Unexpected synthetic AVI. Check the firmware candidate")
    return clip


def run(args):
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        raise SystemExit("Supply an emulator serial. Physical devices are excluded.")
    adb = shutil.which("adb")
    if not adb:
        raise SystemExit("Add Android platform-tools to PATH")

    def shell(*command, data=None):
        return subprocess.run([adb, "-s", args.serial, "shell", "-T", *command],
                              input=data, capture_output=True, timeout=180, check=True).stdout.decode().strip()

    def guard():
        if (shell("getprop", "ro.kernel.qemu") != "1" or
                shell("getprop", "ro.build.version.sdk") != "36" or
                not shell("getprop", "ro.hardware").startswith("ranchu") or
                not shell("getprop", "ro.product.model").startswith("sdk_gphone")):
            raise SystemExit("Use a disposable SDK 36 Android emulator")

    def private(command, data=None):
        return shell("run-as", APP, "sh", "-c", shlex.quote(command), data=data)

    def staged():
        result = private(f"test ! -L {CACHE} && "
                         f"if test -e {CACHE}; then sha256sum {CACHE}; else echo missing; fi")
        if result == "missing":
            return False
        if not result.startswith(CLIP+" "):
            raise SystemExit("Unexpected private test clip. Leaving it unchanged.")
        return True

    methods = [
        "SystemGalleryTest#rotatedJpeg",
        "SystemGalleryTest#singleDngStaysPrivate",
        "PhoneGalleryBackfillTest#interruptedPublicationKeepsItsLinkAndResumesWithoutDuplicates",
        "PhoneGalleryBackfillTest#alpha11UpgradeRepairsPhotoAndVideoDatesWithoutRepublishing",
        "PhoneGalleryBackfillTest#charmeraColonDateSurvivesMidnightBeforeTheFirstGalleryScan",
        "PhoneGalleryBackfillTest#newSyncUsesExifOffsetAcrossMidnightAndKeepsTheOriginalBytes",
        "PhoneGalleryBackfillTest#retryAfterGalleryRestoreReusesTheSamePhoto",
        "PhoneGalleryBackfillTest#keepInTrashDoesNotRepublishThePhotoOnSync",
        "PhoneGalleryBackfillTest#saveSeparateCopyLeavesTheOldPhotoInTrashAndReusesTheNewCopy",
        "PhoneGalleryBackfillTest#savingSeparatelyKeepsAnExternalEditAndTracksOnlyTheNewCopy",
        "PhoneGalleryBackfillTest#savingSeparatelyAfterRotationReusesTheAlreadyPublishedRotation",
        "PhoneGalleryBackfillTest#restoringAnIdenticalOriginalReusesTheSurvivingGalleryCopy",
        "PhoneGalleryBackfillTest#enablingPublishesPriorImportsOnceWhileSensitivePhotosStayPrivate",
        "GalleryWorkflowTest#phoneGalleryFailureExplainsTheFileAndCanBeReopenedAndRetried",
        "GalleryWorkflowTest#phoneGalleryConflictKeepsPrivatePreviewsHiddenAndExplainsSeparateCopy",
        "GalleryWorkflowTest#googlePhotosGuideOpensInSettingsWithoutChangingPrivacyOrStartingSync",
        "DerivedGalleryTest#developedJpegKeepsTheRawTimeInTheLibraryAndInThePhoto",
    ]
    options = ["-e", "systemGallery", "emulator"]
    if args.firmware:
        methods.append("SystemGalleryTest#originalAvi")
    if args.card_probe:
        if not args.firmware:
            raise SystemExit("Supply the firmware checkout to use --card-probe")
        methods.append("SystemGalleryTest#providerRoundTrip")
        options += ["-e", "cardProbe", "MediaProbe"]
    selector = ",".join(f"{APP}.{name}" for name in methods)
    guard()
    clip = movie(args.firmware) if args.firmware else None
    guard()
    existing = clip is None or staged()
    if not existing:
        private(f"test ! -e {CACHE} && test ! -L {CACHE} && dd of={CACHE} bs=64k", clip)
        if not staged():
            raise SystemExit("The emulator did not save the test clip")
    try:
        output = shell("am", "instrument", "-w", "-r", *options, "-e", "class", selector, RUNNER)
        # A skipped opt-in test must never count as a successful run.
        if (output.count("INSTRUMENTATION_STATUS_CODE: 0") != len(methods) or
                f"OK ({len(methods)} tests)" not in output):
            raise SystemExit(output or "No test results from the emulator")
        print("PASS  Android system gallery · "+", ".join(methods))
    finally:
        if not existing:
            guard()
            if staged():
                private(f"rm {CACHE}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("firmware", type=Path, nargs="?")
    parser.add_argument("serial", help="Dedicated test emulator, e.g. emulator-5554")
    parser.add_argument("--card-probe", action="store_true", help="Also test the preselected MediaProbe folder")
    run(parser.parse_args())
