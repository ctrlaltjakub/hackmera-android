"""Exercise the Android remote against a virtual ARM7 camera on Linux.
Requires an already running Android emulator with both debug APKs installed.
The test transport only exists in the instrumentation APK.
For hybrid tests, export LEGACY8 and build the remote candidate in the
firmware tree. Only synthetic captures are used. Hybrid screenshots are disabled.
"""
import argparse
import os
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import sys
import tempfile
import threading


def exactly(fp,n):
    b=fp.read(n)
    if len(b)!=n:
        raise EOFError(f"Short camera reply ({len(b)} of {n})")
    return b


def mirror(conn,proc,art,adb,*,files=False):
    with conn.makefile("rb") as src:
        previous=None
        captures=set()
        shot=None
        sent=False
        while request:=src.read(7):
            op,value,index,size=struct.unpack(">BHHH",request)
            if sent or (op,size) not in ((0x55,64),(0x56,512),(0x58 if files else 0x57,24)):
                raise ValueError("Unexpected Android request")
            proc.stdin.write(request)
            if op==0x58:
                command=exactly(src,size)
                if (value,index)!=(1,0) or command[:4]!=b"HMF1":
                    raise ValueError("Unexpected Files transfer")
                print("Switch to files from Menu",flush=True)
                proc.stdin.write(command)
                sent=True
            elif op==0x57:
                command=exactly(src,size)
                print("Gesture",int.from_bytes(command[12:16],"little"),
                      "key",command[16],"hold",bool(command[17]),"mode",command[18],flush=True)
                proc.stdin.write(command)
            proc.stdin.flush()
            reply=exactly(proc.stdout,1 if op in (0x57,0x58) else size)
            conn.sendall(reply)
            if op==0x55:
                state=(int.from_bytes(reply[28:32],"little"),reply[22],reply[23],reply[32])
                if previous!=state:
                    print("Screen · gesture, mode, lock, result",state,flush=True)
                    previous=state
            if art and op==0x55:
                n=struct.unpack_from("<I",reply,28)[0]
                if n in (0,5) and n not in captures:
                    name="menu" if n==0 else "photo"
                    if shot: shot.join(timeout=5)
                    captures.add(n)
                    def grab(dest):
                        import time
                        time.sleep(1.7)
                        dest.write_bytes(subprocess.check_output(adb+["exec-out","screencap","-p"]))
                    shot=threading.Thread(target=grab,args=(art/f"{name}.png",))
                    shot.start()
        if shot: shot.join(timeout=5)


def check_movie(stream):
    # The guest verifies and emits its synthetic movie only after stdin
    # closes. Read it before waiting for exit so the pipe cannot fill up.
    size,=struct.unpack(">I",exactly(stream,4))
    if not 65536<=size<=3*1024*1024:
        raise ValueError("Unexpected synthetic movie size")
    data=exactly(stream,size)
    if (data[:4]!=b"RIFF" or data[8:12]!=b"AVI " or
            struct.unpack_from("<I",data,4)[0]+8!=size or
            not all(tag in data for tag in (b"movi",b"00dc",b"01wb",b"idx1"))):
        raise ValueError("Invalid synthetic AVI")
    print("Verified synthetic AVI ·",size,"bytes",flush=True)


def run(args):
    emulator=args.emulator
    if not emulator.startswith("emulator-") or not emulator[9:].isdigit():
        raise ValueError("Use a dedicated local test emulator")
    adb=["adb","-s",emulator]
    if subprocess.check_output(adb+["shell","getprop","ro.kernel.qemu"]).strip()!=b"1":
        raise ValueError("Only virtual devices are supported")
    if args.hybrid:
        guest="remote_usb" if args.hybrid=="photo" else f"remote_{args.hybrid}"
        bridge=[f"migration/{guest}.py","--bridge","--candidate-remote"]
        method="hybridLinked"
        options=["-e","hybrid",args.hybrid]
    else:
        bridge=["tests/volume_arm.py","--remote-bridge"]
        method="linked"
        options=["-e","preview","3600" if args.screens else "0"]
        if args.screens: args.screens.mkdir(parents=True,exist_ok=True)
    tag="hm"+secrets.token_hex(16)
    name="localabstract:"+tag
    runner="computer.jakub.hackmera.test/androidx.test.runner.AndroidJUnitRunner"
    with tempfile.TemporaryDirectory() as tmp,socket.socket(socket.AF_UNIX) as server:
        path=tmp+"/camera"
        server.bind(path)
        server.listen(1)
        server.settimeout(45)
        subprocess.run(adb+["reverse",name,"localfilesystem:"+path],check=True)
        test=arm=watchdog=None
        try:
            arm=subprocess.Popen([sys.executable,"-B",*bridge],
                cwd=args.firmware,stdin=subprocess.PIPE,stdout=subprocess.PIPE)
            if args.hybrid:
                # The virtual camera boots and encodes on the host. A socket
                # timeout alone cannot interrupt a blocked guest pipe read.
                watchdog=threading.Timer(240,arm.kill)
                watchdog.start()
            test=subprocess.Popen(adb+["shell","am","instrument","-w","-e","class",
                f"computer.jakub.hackmera.RemoteTest#{method}","-e","remoteSocket",tag,
                *options,runner],stdout=subprocess.PIPE,text=True)
            conn,_=server.accept()
            with conn:
                conn.settimeout(120 if args.hybrid else 45)
                mirror(conn,arm,args.screens,adb,files=args.hybrid=="files")
            arm.stdin.close()
            if args.hybrid=="video":
                check_movie(arm.stdout)
            if args.hybrid and arm.stdout.read(1):
                raise ValueError("Unexpected trailing camera output")
            result=test.communicate(timeout=50)[0]
            print(result)
            if "OK (1 test)" not in result or test.returncode or arm.wait(timeout=20):
                raise RuntimeError("Remote test failed")
        finally:
            if watchdog: watchdog.cancel()
            subprocess.run(adb+["reverse","--remove",name],check=False)
            for p in (test,arm):
                if p and p.poll() is None:
                    p.terminate()
                    p.wait(timeout=10)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("firmware",type=Path)
    parser.add_argument("emulator")
    mode=parser.add_mutually_exclusive_group()
    mode.add_argument("--screens",type=Path,help="Save two screenshots of the independent emulator")
    mode.add_argument("--hybrid-photo",dest="hybrid",action="store_const",const="photo",
                      help="Exercise Photo and Back on the v008 candidate")
    mode.add_argument("--hybrid-video",dest="hybrid",action="store_const",const="video",
                      help="Exercise record, stop and Back on the v008 candidate")
    mode.add_argument("--hybrid-navigation",dest="hybrid",action="store_const",const="navigation",
                      help="Exercise Quick settings and saved photo browsing on the v008 candidate")
    mode.add_argument("--hybrid-files",dest="hybrid",action="store_const",const="files",
                      help="Tap Switch to files and verify the v008 storage handoff")
    run(parser.parse_args())
