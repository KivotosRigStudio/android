#!/usr/bin/env python3
"""Audit a studio APK, never install or grant permissions.

Requires Python 3.11+, Android build-tools 35+ on PATH and the same 0.5 Unity
AAR and CutInPlayer.cs used at build time. Signed APKs are mandatory except
when explicitly checking an unsigned production release before signing.
"""
import argparse
import gzip
import hashlib
import json
import re
import runpy
import shutil
import struct
import sys
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED

TOOLS = Path(__file__).resolve().parent
ANDROID = TOOLS.parent
BASE = "io.github.kivotos.studio"
MACHINE = {"arm64-v8a": 183, "x86_64": 62}
REQUIRED = {"com.unity3d.player.UnityPlayer", "com.unity3d.player.UnityPlayerActivity",
            "rikka.shizuku.ShizukuProvider"} | {
                BASE + "." + name for name in ("MainActivity", "StudioUnityActivity",
                                                "UnityBundleBridge", "AstcDecoder", "GameFileService")}
NATIVE = {"lib_burst_generated.so", "libc++_shared.so", "libil2cpp.so", "libmain.so",
          "libswappywrapper.so", "libunity.so", "libstudio_astc.so", "libandroidx.graphics.path.so"}


def require(condition, label):
    if not condition:
        raise ValueError(label)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def dex_types(data):
    # DEX class_def_item -> type_id -> string_id -> uleb128 length + MUTF-8 name.
    require(data.startswith(b"dex\n"), "Not a DEX")
    def u32(offset):
        return struct.unpack_from("<I", data, offset)[0]
    strings, types, count, classes = (u32(p) for p in (60, 68, 96, 100))
    for i in range(count):
        offset = u32(strings + 4 * u32(types + 4 * u32(classes + i * 32)))
        while data[offset] & 128:
            offset += 1
        yield data[offset+1:data.index(0, offset+1)]


def fixtures(local_guide):
    # Exact list from Gradle, not a filename wildcard that could exclude new runtime files.
    config = (ANDROID / "app/build.gradle.kts").read_text(encoding="utf-8")
    block = config.split("release.androidResources.ignoreAssetsPatterns.addAll(", 1)[1].split(")", 1)[0]
    names = set(re.findall(r'"([A-Za-z0-9]+\.json)"', block))
    require(names and "jpEx.json" not in names, "Unsafe release exclusions")
    runtime = ANDROID / "app/src"
    for parent in ("main/java", "unity/java"):
        for path in (runtime / parent).rglob("*"):
            if path.suffix in (".kt", ".java"):
                text = path.read_text(encoding="utf-8")
                require(not any(name in text for name in names), f"Fixture referenced at runtime: {path}")
                if local_guide:
                    require('"guide/' not in text, f"Outgoing static guide referenced: {path}")
    return names


def check(args):
    apk = args.apk
    abis = set(MACHINE) if args.abi == "universal" else {args.abi}
    compact = args.packaging == "compact"
    mode = ZIP_DEFLATED if compact else ZIP_STORED
    offline = runpy.run_path(str(TOOLS / "check-offline-apk.py"))
    pair = runpy.run_path(str(TOOLS / "check-validation-pair.py"))
    native = runpy.run_path(str(ANDROID / "audit-native-apk.py"))
    unity = runpy.run_path(str(TOOLS / "check-unity-jni.py"))
    run, fields = pair["run"], pair["fields"]
    run("zipalign", "-c", "-P", "16", "4", apk)
    xml = run("aapt", "dump", "xmltree", apk, "AndroidManifest.xml")
    badging = run("aapt", "dump", "badging", apk)
    require(args.validation_slot != "c17" or args.qa_tag,"C17 requires an explicit QA tag")
    if args.rc_version:
        require(args.validation_slot == "repair1216" and not args.qa_tag, "Use the RC slot without a QA tag")
    elif args.validation_slot == "repair1216":
        require(args.qa_tag in ("Repair1216","rc.1","rc.2"),"Unexpected repair tag")
    if args.validation_slot == "scopedr7":
        require(args.qa_tag in (None,"ScopedR7"), "Unexpected scoped R7 tag")
    package = offline["validation_identity"](args.validation_slot)[0] if args.validation_slot or args.qa_tag else BASE
    require(fields(xml, "package") == [package], "Incorrect package")
    require(fields(xml, "android:versionName") == [args.rc_version or "0.5" + ("-" + args.qa_tag if args.qa_tag else "")],
            "Wrong version or Unity fallback")
    launcher = ".StudioActivity" if args.native_workbench else ".MainActivity"
    require("launchable-activity: name='" + BASE + launcher + "'" in badging, "Wrong launcher")
    if args.native_workbench:
        require(args.rc_version and args.local_guide and not args.debug, "Expected native workbench RC")
        major, minor, build = map(int, re.fullmatch(r"(\d+)\.(\d+)-rc\.(\d+)", args.rc_version).groups())
        code = major * 1000000 + minor * 1000 + build
        require(f"versionCode='{code}'" in badging, "Wrong RC version code")
    require(not fields(xml, "split") and not fields(xml, "android:splitName")
            and "E: uses-split " not in xml and "android:isSplitRequired" not in xml, "Split dependency")
    def flag(name):
        match = re.search(r"android:" + name + r"\(.*?\)=\(type 0x12\)(0x[0-9a-f]+)", xml)
        return bool(int(match[1], 16)) if match else None
    require(flag("extractNativeLibs") is compact, "Extraction flag disagrees with ZIP method")
    require(bool(flag("debuggable")) == args.debug, "Unexpected debuggability")
    require(not (args.unsigned and (args.qa_tag or args.validation_slot or args.debug)), "QA/debug must be signed")
    signer = None if args.unsigned else pair["signer"](apk)
    if args.signer_apk:
        require(signer == pair["signer"](args.signer_apk), "Signer changed")

    excluded = fixtures(args.local_guide)
    src = ANDROID / "app/src/main/assets"
    app_files = {p.relative_to(src).as_posix(): p for p in src.rglob("*") if p.is_file()}
    required, libraries = REQUIRED, NATIVE
    if args.native_workbench:
        assets = ANDROID.parent / "unity-native/Android/src/main/assets"
        app_files.update({p.relative_to(assets).as_posix(): p for p in assets.rglob("*") if p.is_file()})
        required = {"com.unity3d.player.UnityPlayer", "rikka.shizuku.ShizukuProvider",
                    BASE+".StudioActivity", BASE+".MusicPlaybackService", BASE+".GameFileService"}
        libraries = NATIVE - {"libstudio_astc.so"}
    require({"jpEx.json", "story-models.json", "local-keys.json"} <= app_files.keys(), "Missing runtime assets")
    if "exCamera.json" not in excluded:
        require("exCamera.json" in app_files, "Missing runtime camera data")
    # Reference-only files need not exist in a source-only checkout. Do not
    # count absent files as omitted or allow them back into a release.
    omissions = set() if args.debug else excluded.intersection(app_files)
    if args.local_guide:
        omissions.update(n for n in app_files if n.startswith("guide/"))
    native_bytes = {abi: {"raw": 0, "zip": 0} for abi in sorted(abis)}
    classes, dex, libs = set(), {}, {}
    with ZipFile(apk) as z, ZipFile(args.unity_aar) as aar:
        names = set(z.namelist())
        require(len(names) == len(z.infolist()), "Duplicate entry")
        if not args.debug:
            require(not any("assets/" + n in names for n in excluded), "Release contains an excluded fixture")
        if args.local_guide:
            require(not any(n.startswith("assets/guide/") for n in names), "Static guide still packaged")
        if args.native_workbench:
            index = ANDROID.parent / "index"
            require(z.read("assets/manifest.json") == (index/"manifest.json").read_bytes(), "Index manifest mismatch")
            for region in ("jp", "cn"):
                path = region + "/index.json"
                require(z.read("assets/" + path) == gzip.decompress((index/(path + ".gz")).read_bytes()),
                        "Bundled regional index mismatch: " + region)
        expected_libs = {f"lib/{abi}/{lib}" for abi in abis for lib in libraries}
        require({n for n in names if n.startswith("lib/") and n.endswith(".so")} == expected_libs,
                "Different native library set")
        for name in sorted(expected_libs):
            info = z.getinfo(name)
            _, abi, lib = name.split("/")
            raw = z.read(info)
            require(info.compress_type == mode, "Wrong storage: " + name)
            require(struct.unpack_from("<H", raw, 18)[0] == MACHINE[abi], "Wrong ELF CPU: " + name)
            libs[name] = hashlib.sha256(raw).hexdigest()
            native_bytes[abi]["raw"] += info.file_size
            native_bytes[abi]["zip"] += info.compress_size
        aar_assets = [n for n in aar.namelist() if n.startswith("assets/") and not n.endswith("/")]
        aar_libs = [n for n in aar.namelist() if n.endswith(".so") and n.split("/")[1] in abis]
        require(aar_assets and len(aar_libs) == 6 * len(abis), "Incomplete Unity AAR")
        for name in aar_assets + aar_libs:
            dest = name.replace("jni/", "lib/", 1) if name.startswith("jni/") else name
            require(z.read(dest) == aar.read(name), "Unity bytes changed: " + dest)
        for name, srcfile in app_files.items():
            key = "assets/" + name
            if name in omissions:
                require(key not in names, "Unexpected fixture: " + name)
            else:
                require(z.read(key) == srcfile.read_bytes(), "Missing or changed app asset: " + name)
        for name in sorted(n for n in names if re.fullmatch(r"classes\d*\.dex", n)):
            info = z.getinfo(name)
            raw = z.read(name)
            require(info.compress_type == mode, "Wrong DEX storage: " + name)
            descriptors = set(dex_types(raw))
            require(classes.isdisjoint(descriptors), "Duplicate DEX type")
            classes.update(descriptors)
            dex[name] = {"raw": info.file_size, "zip": info.compress_size,
                         "classes": len(descriptors), "sha256": hashlib.sha256(raw).hexdigest()}
        for typ in required:
            require(("L" + typ.replace(".", "/") + ";").encode() in classes, "Missing class: " + typ)
    elf = native["audit"](apk)
    require(not elf["failed"] and set(elf["libraries"]) == set(libs), "Unaligned native library")
    jni = unity["check"](Path(shutil.which("dexdump") or "dexdump"), apk, args.player, args.native_workbench)
    return {"file": apk.name, "apkBytes": apk.stat().st_size, "sha256": elf["sha256"],
            "abi": args.abi, "packaging": args.packaging, "package": package, "debug": args.debug,
            "signer": signer, "zipalign16KiB": True, "storedLibrariesPageChecked": not compact,
            "elf16KiB": len(libs), "extractNativeLibs": compact, "nativeBytes": native_bytes,
            "libraryDigests": libs, "dex": dex, "classes": len(classes), "entryClasses": len(required),
            "unityAarSha256": digest(args.unity_aar), "unityLibrariesIdentical": len(aar_libs),
            "unityAssetsIdentical": len(aar_assets), "unityBridge": jni,
            "excludedFixtures": 0 if args.debug else len(excluded),
            "staticGuideOmitted": args.local_guide, "localAssetsIdentical": len(app_files) - len(omissions),
            ("manifestAndAssets" if args.native_workbench else "offline"): offline["main_apk"](apk,args.validation_slot,args.native_workbench),
            "sources": offline["sources"](ANDROID),
            "scope": "Static APK checks only; not installed or measured on a device."}


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("apk", type=Path)
    p.add_argument("--abi", choices=(*MACHINE, "universal"), required=True)
    p.add_argument("--packaging", choices=("direct", "compact"), required=True)
    p.add_argument("--unity-aar", required=True, type=Path)
    p.add_argument("--player", type=Path, default=ANDROID.parent / "unity-player/Assets/CutInPlayer.cs")
    p.add_argument("--local-guide", action="store_true", help="Expect the native guide instead of guide/ images")
    p.add_argument("--native-workbench", action="store_true", help="Verify mobile StudioActivity and native player")
    p.add_argument("--debug", action="store_true", help="Expect debug code and test fixtures")
    p.add_argument("--qa-tag", help="Expect validation application ID and exact QA version tag")
    p.add_argument("--rc-version", help="Expected release candidate version from the Git tag")
    p.add_argument("--validation-slot",choices=("c17","scopedr7","repair1216"))
    p.add_argument("--signer-apk", type=Path, help="Require same signing certificate as this trusted APK")
    p.add_argument("--unsigned", action="store_true", help="Skip signature preflight for production release")
    try:
        print(json.dumps(check(p.parse_args()), indent=2, ensure_ascii=False))
    except (ValueError, KeyError, OSError, struct.error) as error:
        sys.exit("Standalone APK audit failed: " + str(error))
