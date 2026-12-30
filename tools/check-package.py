#!/usr/bin/env python3
"""Check an APK against the two release trees. Uses no device or vendor image."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path
import zipfile


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def digest(value):
    return hashlib.sha256(value).hexdigest()


def release_manifest(filename, build_tools, signed):
    aapt=build_tools/"aapt"
    info=subprocess.check_output([aapt,"dump","badging",filename],text=True)
    require("package: name='computer.jakub.hackmera' " in info, "Unexpected application ID")
    require("application-debuggable" not in info, "Refusing a debuggable APK")
    require("sdkVersion:'26'" in info and "targetSdkVersion:'36'" in info, "Unexpected SDK range")
    print("PASS  non-debuggable release manifest", info.splitlines()[0])
    if signed:
        subprocess.run([build_tools/"apksigner","verify","--verbose","--print-certs",filename],check=True)


def check(filename, firmware):
    android=Path(__file__).resolve().parents[1]
    src=android/"app/src/main"
    bundled=src/"assets"
    expected={
        "checks/v008.arm": firmware/"build/reserved-8.module",
        "hybrid/v008.arm": firmware/"build/hybrid/v008.arm",
        "hybrid/loader.arm": firmware/"build/hybrid/loader.arm",
        "hybrid/NOTICE": firmware/"hybrid/firmware/NOTICE",
        "hybrid/BASELINE-LICENSE": firmware/"hybrid/BASELINE-LICENSE",
        "notices/Hackmera.txt": android/"LICENSE.md",
        "notices/Imaging.txt": src/"jni/imaging/LICENSE",
        "notices/Monocypher.txt": src/"jni/monocypher/LICENCE.md",
    }
    for path in ["legacy.json","palettes.json","notices/Apache-2.0.txt"]:
        expected[path]=bundled/path
    require((android/"LICENSE.md").read_bytes()==(firmware/"LICENSE.md").read_bytes(),
            "Repository licences differ")
    with zipfile.ZipFile(filename) as apk:
        names=apk.namelist()
        require(len(names)==len(set(names)), "Duplicate APK entries")
        require(apk.testzip() is None, "Unreadable APK entry")
        forbidden=(".bin",".hmb",".req",".keystore",".jks",".pem",".dng",".avi",".image",".cfg",".hmr",".dat")
        for path in names:
            # Kotlin coroutines 1.8.x includes this Java class as a resource.
            # Only accept the exact distribution bytes at the archive root.
            if path=="DebugProbesKt.bin":
                require(digest(apk.read(path))=="86fecd0235d45839845081c1f91c9a58b40b0ae787f242bdba8f9150da45d0eb",
                        "Unrecognized coroutine resource")
                continue
            require(not (path.startswith("/") or ".." in Path(path).parts or path.lower().endswith(forbidden)),
                    "Unexpected file in package "+path)
        paths={p[7:] for p in names if p.startswith("assets/")}
        allowed={"dexopt/baseline.prof","dexopt/baseline.profm"}
        require(paths-allowed==set(expected), "Check the APK asset list "+str(paths.symmetric_difference(expected.keys())-allowed))
        for name,reference in expected.items():
            value=apk.read("assets/"+name)
            require(value==reference.read_bytes()==(bundled/name).read_bytes(), "Mismatched asset "+name)
        module=apk.read("assets/hybrid/v008.arm")
        catalog=json.loads(apk.read("assets/legacy.json"))["v008"]
        version=(firmware/"hybrid/firmware/VERSION").read_text().strip()
        require(len(module)==65536 and digest(module)==catalog["sha256"] and catalog["version"]==version,
                "Module differs from the release index")
        require((version+"\0").encode() in module,"Missing module version")
        native={p.split("/")[1] for p in names if p.endswith("/libhackmera.so")}
        require(native=={"armeabi-v7a","arm64-v8a","x86","x86_64"},"Unexpected native architectures")
        print("PASS  packaged notices, assets and four native architectures")
        print("PASS ", version, digest(module))
        print("APK   ",digest(filename.read_bytes()))


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk",type=Path)
    parser.add_argument("firmware",type=Path,help="Checked-out firmware tree after building the release components")
    parser.add_argument("--build-tools",type=Path,help="Android SDK build tools directory for manifest checks")
    parser.add_argument("--signed",action="store_true",help="Also verify APK signatures and print the signer")
    args=parser.parse_args()
    require(args.build_tools or not args.signed, "--signed requires --build-tools")
    if args.build_tools:
        release_manifest(args.apk,args.build_tools,args.signed)
    check(args.apk,args.firmware)
