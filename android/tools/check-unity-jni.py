#!/usr/bin/env python3
"""Fail if a Unity→Kotlin call lost its public bridge in an app APK.
Compares the provided project's call sites with DEX signatures. Does not run
the app, verify native loading, or assume the supplied AAR matches its sources.
"""
import argparse, hashlib, json, re, subprocess, tempfile, zipfile
from pathlib import Path

STRING = "Ljava/lang/String;"
RETURNS = {None: "V", "bool": "Z", "float": "F", "int": "I", "string": STRING,
           "float[]": "[F", "byte[]": "[B", "int[]": "[I", "string[]": "[" + STRING}


def descriptor(name, arguments):
    # This is a narrow C# call-site checker, not a general expression parser.
    # Require an explicit rule for any new expression instead of guessing a JNI type.
    def parameter(arg):
        arg = arg.strip()
        if arg.startswith("(float)"):
            return "F"
        if arg in ("true", "false"):
            return "Z"
        if arg in ("index", "role", "i", "id", "position", "stickerSession") or arg.isdigit():
            return "I"
        if arg in ("previewOnly", "StickerUnavailable", "message") or (
            name == "captureFailed" and arg.startswith(("liveFailure ??", "sticker ?"))):
            return STRING
        if arg == "pixels":
            return "[I"
        if arg == "(object)rig.readPose":
            return "[F"
        raise ValueError(f"Unknown JNI expression in {name}: {arg}")

    return "(" + "".join(parameter(a) for a in arguments.split(",")[1:]) + ")"


def bridge_calls(player):
    main = player.read_text(encoding="utf-8-sig")
    bridge = re.search(r'const string Bridge = "([^"]+)"', main).group(1)
    expected = {}
    parts = []
    for p in sorted(player.parent.glob("*.cs")):
        source = p.read_text(encoding="utf-8-sig")
        if not re.search(r"\bpartial\s+class\s+CutInPlayer\b", source):
            continue
        parts.append(p.name)
        for m in re.finditer(r'\bhost\??\.CallStatic(?:<([^>]+)>)?\s*\(', source):
            # The only parenthesized arguments supported are simple casts.
            call = re.match(r'\s*"(\w+)"((?:\(float\)|\(object\)|[^()])*)\)', source[m.end():])
            if not call or m[1] not in RETURNS:
                raise ValueError(f"Unrecognized static call in {p.name}")
            name, args = call.groups()
            sig = descriptor(name, args) + RETURNS[m[1]]
            if expected.setdefault(name, sig) != sig:
                raise ValueError("Conflicting Unity signatures for " + name)
        for name, sig in re.findall(r'GetMethodID\(host\.GetRawClass\(\),\s*"([^"]+)",\s*"([^"]+)",\s*true\)', source):
            if expected.setdefault(name, sig) != sig:
                raise ValueError("Conflicting JNI descriptors for " + name)
    # The pinned calls require all shipped partial classes to be present. Extra calls
    # are checked against the final DEX as well, never silently dropped.
    required = {"readBundle": "(" + STRING + ")[B", "originalCutOwners": "()[" + STRING,
                "actorStickerSession": "()I", "replacementPoseFromUnity": "(FI[F)[F",
                "captured": "(I[I)V", "markHaloPreviewOnly": "(" + STRING + ")V"}
    if any(expected.get(k) != v for k, v in required.items()):
        raise ValueError("Missing or changed Unity entry points; check all player partials")
    return bridge, expected, parts


def native_calls():
    root = Path(__file__).resolve().parents[2] / "unity-native/Android/Unity"
    expected = {
        "onStudioReady": f"({STRING}{STRING})V", "onStudioClosed": "()V",
        "onStudioOpened": f"({STRING}{STRING}I)V", "onStudioError": f"({STRING})V",
        "onStudioLoad": "(II)V", "onStudioTime": "(FFZ)V", "onFormationPose": "(I)V",
        "readStudioTake": f"(){STRING}", "openStudioAsset": f"({STRING})I",
        "readStudioModel": "(I)[B", "readStudioPose": "(IF)[F", "readStudioSkin": f"({STRING}{STRING})[B",
        "onStudioPortrait": f"(I{STRING}II[I)V", "onStudioPortraitUnavailable": f"(I{STRING})V",
        "studioBuffer": "()Ljava/nio/ByteBuffer;", "onStudioFrame": f"({STRING})V",
        "onStudioSound": "([FIIFFF)V", "studioTexture": "(I)V", "studioSchedule": "(I)Z",
        "studioWork": "(J)V", "studioRenderThread": "()V",
    }
    calls, parts = set(), []
    for path in sorted(root.glob("*.cs")):
        names = re.findall(r'\b(?:host|target|android)\.Call(?:<[^>]+>)?\("(\w+)"', path.read_text(encoding="utf-8-sig"))
        if names:
            parts.append(path.name)
            calls.update(names)
    if calls != set(expected):
        raise ValueError("Review native JNI calls: " + str(sorted(calls ^ set(expected))))
    return "io.github.kivotos.studio.StudioActivity", expected, parts


def check(dexdump, apk, player, native_workbench=False):
    bridge, expected, parts = native_calls() if native_workbench else bridge_calls(player)
    target="L"+bridge.replace(".","/")+";"
    methods=set()
    # Windows dexdump cannot mmap APK-embedded deflated DEX files. Give it
    # individual DEX members (never assets), including all secondary DEXes.
    with zipfile.ZipFile(apk) as z, tempfile.TemporaryDirectory(prefix="studio-jni-") as tmp:
        for entry in z.infolist():
            if not re.fullmatch(r"classes\d*\.dex", entry.filename):
                continue
            dex = Path(tmp) / entry.filename
            dex.write_bytes(z.read(entry))
            methods.update(read_methods(dexdump, dex, target, static=not native_workbench))
    missing=set(expected.items())-methods
    if missing:raise RuntimeError("Absent JNI methods: "+str(sorted(missing)))
    with apk.open("rb") as stream:
        sha=hashlib.file_digest(stream,"sha256").hexdigest()
    key = "verifiedInstanceDescriptors" if native_workbench else "verifiedStaticDescriptors"
    return {"apk":apk.name,"apkSha256":sha,"bridge":bridge,key:len(expected),"sourceParts":parts}


def read_methods(dexdump,dex,target,static):
    selected=False
    methods=set()
    with subprocess.Popen([str(dexdump),"-e",str(dex)],stdout=subprocess.PIPE,text=True,
                          encoding="utf-8",errors="replace") as proc:
        for line in proc.stdout:
            if "Class descriptor" in line:
                selected="'"+target+"'" in line
                name=sig=None
                continue
            if not selected: continue
            field,sep,value=line.strip().partition(":")
            if not sep: continue
            field=field.strip();value=value.strip().strip("'")
            if field=="name": name=value
            if field=="type": sig=value
            if field=="access" and "PUBLIC" in value and ("STATIC" in value)==static and name and sig:
                methods.add((name,sig))
        if proc.wait():raise RuntimeError("dexdump could not read this APK")
    return methods

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dexdump",type=Path)
    parser.add_argument("apk",type=Path)
    parser.add_argument("player",type=Path)
    print(json.dumps(check(**vars(parser.parse_args())),indent=2))
