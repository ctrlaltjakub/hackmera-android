#!/usr/bin/env python3
"""Offline Android provider and v008 guest round trip. Disposable emulator only.

The APKs must already be installed. Create InstallProbe with empty DCIM and SPIDCIM
children in the emulator's internal storage. Select InstallProbe in Hackmera,
close the app, then remove only those two empty folders.
Run once per clean emulator. Never point either project at a physical drive.
"""
from argparse import ArgumentParser
from hashlib import sha256
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

APP = "computer.jakub.hackmera"
RUNNER = APP+".test/androidx.test.runner.AndroidJUnitRunner"
FOLDER = "/sdcard/InstallProbe"
DATA = "no_backup/provider-probe"
REF = "5b352e46f1f52175cb4da2278be8db32ecc36be4943424d58cfd8e2cc9c4386f"


def exercise(serial, firmware, private, update=False, delayed_startup=False):
    assert not (update and delayed_startup)
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise SystemExit("Supply an emulator serial. Physical devices are excluded.")
    original = Path(os.environ["LEGACY8"]).resolve(strict=True)
    assert original.is_file() and original.stat().st_size == 1478656
    assert sha256(original.read_bytes()).hexdigest() == REF
    for name in ("migration/install_cycle.py", "migration/provider_check.py",
                 "build/hybrid/v008.arm", "build/reserved-8.module"):
        assert (firmware/name).is_file(), name

    def adb(*args, data=None):
        return subprocess.run(["adb", "-s", serial, *args], input=data, capture_output=True,
                              check=True, timeout=100).stdout

    def shell(*args):
        return adb("shell", *args).decode().strip()

    def guard():
        assert shell("getprop", "ro.kernel.qemu") == "1"
        assert shell("getprop", "ro.hardware").startswith("ranchu")
        assert shell("getprop", "ro.product.model").startswith("sdk_gphone")
        assert shell("readlink", "-f", FOLDER) == "/storage/emulated/0/InstallProbe"
        prefs = shell("run-as", APP, "cat", "shared_prefs/workshop.xml")
        assert "content://com.android.externalstorage.documents/tree/primary%3AInstallProbe<" in prefs

    def to_private(name, source):
        guard()
        target = DATA+"/"+name
        # A non-PTY shell preserves binary input and waits for dd to close it.
        # exec-in can return before the guest has even created the file.
        data = source.read_bytes()
        adb("shell", "-T", "run-as", APP, "dd", "of="+target, "bs=65536", data=data)
        digest = sha256(data).hexdigest()
        if not shell("run-as", APP, "sha256sum", target).startswith(digest+" "):
            raise RuntimeError("The emulator did not save the requested file")

    def instrument(name):
        guard()
        options = ["-e", "delayedStartup", "true"] if delayed_startup else []
        output = shell("am", "instrument", "-w", "-e", "installProbe", "emulator",
                       *options, "-e", "class", f"{APP}.InstallProviderTest#{name}OnEmulator", RUNNER)
        assert "OK (1 test)" in output, output
        print("PASS  Android DocumentsProvider", name, flush=True)

    def push(folder, name, reservation=None):
        guard()
        target = FOLDER+"/"+name
        if reservation is None:
            shell("test", "!", "-e", target)
        else:
            # Only replace the exact emulator file staged for this request.
            digest = sha256(reservation).hexdigest()
            assert shell("sha256sum", target).startswith(digest)
        adb("push", str(folder/name), target)
        assert shell("sha256sum", target).startswith(sha256((folder/name).read_bytes()).hexdigest())

    def guest(name, **env):
        variables = {k:v for k,v in os.environ.items() if not k.startswith("INSTALL_")}
        if delayed_startup:
            variables["INSTALL_DELAYED_STARTUP"] = "1"
        variables.update(LEGACY8=str(original), **{k:str(v) for k,v in env.items()})
        subprocess.run([sys.executable, "-B", "migration/"+name+".py"], cwd=firmware,
                       env=variables, check=True, timeout=420)

    guard()
    assert not shell("ls", "-A", FOLDER), "Start with an empty emulator folder"
    shell("run-as", APP, "mkdir", DATA)
    shell("mkdir", FOLDER+"/DCIM", FOLDER+"/SPIDCIM")
    photo = private/"PICT0001.JPG"
    photo.write_bytes(b"test\n")
    adb("push", str(photo), FOLDER+"/DCIM/PICT0001.JPG")
    if update:
        options = dict(INSTALL_UPDATE_ROOT=private)
        guest("provider_update", INSTALL_UPDATE_STAGE="before", **options)
        before, after = private/"before", private/"after"
        for name in ("HACK.BIN", "HACKMERA.DAT", "HACKLOG.TXT"):
            push(before, name)
        to_private("status.bin", before/"status.bin")
        instrument("prepareUpdate")
        adb("pull", FOLDER, str(private/"staged"))
        guest("provider_update", INSTALL_UPDATE_STAGE="after", **options)
        push(after, "HACKLOG.TXT", (before/"HACKLOG.TXT").read_bytes())
        to_private("status.bin", after/"status.bin")
        instrument("confirmUpdate")
        assert set(shell("ls", "-A", FOLDER).splitlines()) == {
            "DCIM", "SPIDCIM", "HACK.BIN", "HACKMERA.DAT", "HACKLOG.TXT"}
        print("PASS  verified backup, updated card, same settings and media, no installer")
        return
    to_private("input.bin", original)
    instrument("prepare")
    adb("pull", FOLDER, str(private/"install"))
    guest("install_cycle", INSTALL_PROBE=private/"install", INSTALL_REPORT=private/"report")
    cfg = (private/"install/HACKMERA.DAT").read_bytes()
    status = (private/"report/status.bin").read_bytes()
    assert cfg[20] == delayed_startup and status[12:16] == cfg[4:8]
    log = (private/"report/HACKLOG.TXT").read_bytes()
    assert log.count(b"Deferred power sound ") == 1
    assert b"Deferred power sound %d.\r\n" % delayed_startup in log
    push(private/"report", "HACKLOG.TXT", (private/"install/HACKLOG.TXT").read_bytes())
    to_private("status.bin", private/"report/status.bin")
    instrument("verify")
    tag, = (private/"install").glob("HI??????.TAG")
    shell("test", "!", "-e", FOLDER+"/"+tag.name)
    assert shell("sha256sum", FOLDER+"/HMLINK.ID").startswith(sha256(tag.read_bytes()).hexdigest()+" ")
    instrument("beginCheck")
    adb("pull", FOLDER, str(private/"check"))
    result = private/"result"
    guest("provider_check", INSTALL_PROBE=private/"install",
          INSTALL_CHECK_DIR=private/"check", INSTALL_CHECK_RESULT=result)
    installer, = (private/"install").glob("JH_*.bin")
    assert (result/"HMCOPY.HMB").read_bytes()[:original.stat().st_size] == installer.read_bytes()
    scan = (private/"check/HMSENSE.REQ").read_bytes()
    copy = (private/"check/HMSNAP.REQ").read_bytes()
    for name, reservation in (("HMSENSE.ID", scan), ("HMCOPY.HMB", copy*32768), ("HMCOPY.OK", copy)):
        push(result, name, reservation)
    to_private("live.id", result/"live.id")
    instrument("prepareRestore")
    adb("pull", FOLDER, str(private/"restore"))
    guest("install_cycle", INSTALL_PROBE=private/"install", INSTALL_RESTORE=private/"restore")
    instrument("finishRestore")
    preserved = {name: private/"install"/name for name in ("HACK.BIN", "HACKMERA.DAT", "HMST0.DAT", "HMST1.DAT")}
    preserved.update({"HACKLOG.TXT": private/"report/HACKLOG.TXT", "HMLINK.ID": tag})
    assert set(shell("ls", "-A", FOLDER).splitlines()) == {"DCIM", "SPIDCIM", *preserved}
    for name, source in preserved.items():
        digest = sha256(source.read_bytes()).hexdigest()
        assert shell("sha256sum", FOLDER+"/"+name).startswith(digest+" "), name
    print("PASS  no active installer. Discard the emulator, which contains private test backups.")


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Enable assertions")
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--emulator", required=True)
    parser.add_argument("--firmware", required=True, type=Path)
    variants = parser.add_mutually_exclusive_group()
    variants.add_argument("--card-update", action="store_true",
                          help="Test a card-only update from the previous module. Set HACKMERA_PREVIOUS_MODULE and HYBRID_TEST_OUTPUT.")
    variants.add_argument("--delayed-startup", action="store_true",
                          help="Test first installation with startup sound played after the card loads.")
    args = parser.parse_args()
    if args.card_update:
        assert Path(os.environ["HACKMERA_PREVIOUS_MODULE"]).is_file()
        assert (Path(os.environ["HYBRID_TEST_OUTPUT"])/"first-install.cfg").is_file()
    with tempfile.TemporaryDirectory() as work:
        exercise(args.emulator, args.firmware.resolve(strict=True), Path(work), args.card_update, args.delayed_startup)
