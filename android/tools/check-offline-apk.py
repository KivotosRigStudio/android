#!/usr/bin/env python3
"""Validate merged offline packages. No emulator, traffic capture or external request.

Requires the Android SDK's aapt on PATH. The check verifies the actual
release/debug APK, not just a source manifest or a disable flag.
"""
import argparse, hashlib, json, re, subprocess, sys, zipfile
from pathlib import Path
BASE = "io.github.kivotos.studio"
QA = BASE + ".validation"
SHIZUKU = "moe.shizuku.manager.permission.API_V23"
RECEIVER = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
HOSTS = (b"huggingface.co", b"static.hf.space", b"schaledb.com", b"static.wikitide.net")
def expect(ok, label):
    if not ok:
        raise ValueError(label)
def aapt(*args):
    proc=subprocess.run(["aapt","dump",*map(str,args)],check=True,capture_output=True)
    return proc.stdout.decode("utf-8","strict")
def fields(xml,key):
    return re.findall(r'\bA: '+re.escape(key)+r'(?:\(0x[0-9a-f]+\))?="([^"]*)"',xml)
def body(xml,element):
    lines=xml.splitlines()
    for index,line in enumerate(lines):
        if not line.strip().startswith("E: "+element+" "):
            continue
        depth=len(line)-len(line.lstrip())
        parts=[]
        for child in lines[index+1:]:
            if child.strip() and len(child)-len(child.lstrip())<=depth:
                break
            parts.append(child)
        yield '\n'.join(parts)
def validation_identity(slot):
    if slot is None:
        return QA, "kivotosrig-qa"
    if slot == "c17":
        return BASE + ".c17.validation", "kivotosrig-c17-qa"
    expect(slot in ("scopedr7","repair1216"), "Unexpected QA slot")
    script = "repair.gradle" if slot=="repair1216" else "validation.gradle"
    config = Path(__file__).resolve().parents[2] / "qa/ch0069" / script
    text = config.read_text(encoding="utf-8")
    package, = re.findall(r"applicationId = '([^']+)'", text)
    scheme, = re.findall(r"manifestPlaceholders\['studioUriScheme'\] = '([^']+)'", text)
    expect(package == BASE + "." + slot + ".validation" and scheme == "kivotosrig-" + slot,
           "Unknown QA identity")
    expect(f'\u0022{scheme}\u0022' in text, "URI constant disagrees with manifest")
    return package, scheme


def main_apk(path, validation_slot=None, native_workbench=False):
    xml=aapt("xmltree",path,"AndroidManifest.xml")
    package,=fields(xml,"package")
    isolated,scheme=validation_identity(validation_slot)
    allowed=(BASE,QA) if validation_slot is None else (isolated,)
    expect(package in allowed,"Unexpected target "+package)
    grants=re.findall(r"uses-permission(?:-sdk-\d+)?: name='([^']+)'",aapt("permissions",path))
    allowed_permissions = {SHIZUKU, package+RECEIVER}
    if native_workbench:
        allowed_permissions.update("android.permission." + name for name in (
            "INTERNET", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "POST_NOTIFICATIONS", "WAKE_LOCK"))
    expect(set(grants)==allowed_permissions, "Wrong final permission list: "+str(grants))
    expect(not fields(xml,"android:sharedUserId"), "Shared UID")
    expect(re.search(r'android:usesCleartextTraffic\(.*?\)=\(type 0x12\)0x0\b',xml),"Cleartext not disabled")
    expected=scheme if package==isolated else "kivotosrig"
    if validation_slot=="repair1216":
        version, = fields(xml, "android:versionName")
        expect(version == "0.5-Repair1216" or re.fullmatch(r"\d+\.\d+-rc\.[1-9]\d*", version), "Unexpected repair version")
    if validation_slot=="scopedr7":
        expect(fields(xml,"android:versionName") in (["0.5"],["0.5-ScopedR7"]),"Unexpected R7 version")
    if native_workbench:
        expected = None
        expect(not fields(xml,"android:scheme") and not fields(xml,"android:host"), "Unexpected deep link")
        expect(BASE+".MusicPlaybackService" in fields(xml,"android:name"), "Missing music service")
    else:
        expect(fields(xml,"android:scheme")==[expected] and fields(xml,"android:host")==["studio"],
               "Only the private studio URI syntax may be registered")
    expect(set(fields(xml,"android:authorities"))=={package+".shizuku",package+".androidx-startup"},
           "Unrecognized provider")
    expect("androidx.emoji2.text.EmojiCompatInitializer" not in fields(xml,"android:name"),
           "Unexpected automatic downloadable emoji font initialization")
    expect("androidx.lifecycle.ProcessLifecycleInitializer" in fields(xml,"android:name"),
           "Process lifecycle initializer must be preserved")
    queries,=body(xml,"queries")
    expect(set(fields(queries,"android:name"))=={"com.YostarJP.BlueArchive","com.RoamingStar.BlueArchive"},
           "Package visibility is not limited to both supported games")
    flags=[r for r in body(xml,"meta-data") if fields(r,"android:name")==["unityplayer.SkipPermissionsDialog"]]
    expect(len(flags)==1 and re.search(r'android:value\(.*?\)=\(type 0x12\)0xffffffff',flags[0]),"Unity prompt filter missing")
    with zipfile.ZipFile(path) as package_zip:
        stories=json.loads(package_zip.read("assets/story-models.json"))
        expect(all("url" not in s and not str(s.get("icon","")).startswith(("https:","http:")) for s in stories),
               "Remote story endpoint")
        dex=metadata=0
        for f in package_zip.namelist():
            if re.fullmatch(r'classes\d*\.dex',f):
                raw=package_zip.read(f)
                expect(not any(host in raw for host in HOSTS), f+": old endpoint in compiled app")
                expect(b"OfflineFixtureCatalog" not in raw and b"jp-actors/" not in raw, f+": fixture reader in app")
                dex+=1
            elif f.startswith("assets/") and f.endswith((".tsv",".json")) and not f.startswith(("assets/bin/","assets/licenses/")):
                expect(not re.search(rb'https?://',package_zip.read(f),re.I),f+": URL in app metadata")
                metadata+=1
        expect(dex and metadata,"Missing app code or assets")
    return {"package":package,"permissions":grants,"scheme":expected,"storyRows":len(stories),
            "appMetadataFiles":metadata,"dexChecked":dex,"unityAutoPermissionDialog":False,
            "sha256":hashlib.sha256(path.read_bytes()).hexdigest(),"name":path.name,
            "evidence":"final APK static inspection only; not network traffic or provider behavior"}
def sources(root):
    java=root/"app/src/main/java/io/github/kivotos/studio"
    player=root/"app/src/unity/java/io/github/kivotos/studio"
    data={f.name:f.read_text(encoding="utf-8") for parent in (java,player) for f in parent.glob("*.kt")}
    merged="\n".join(data.values())
    forbidden=r'https?://|openConnection\s*\(|\b(?:HttpURLConnection|URLConnection|URL(?=\s*\()|WebView|Socket|ServerSocket|OkHttpClient|Retrofit|DownloadManager|FirebaseAnalytics|WifiManager|ConnectivityManager|NotificationManager)\b|takePersistableUriPermission|\bgrantUriPermission\s*\(|getExternalStorage(?:Public)?Directory\s*\(|isExternalStorageManager\s*\(|ACTION_MANAGE_(?:APP_)?ALL_FILES_ACCESS_PERMISSION|ACTION_OPEN_DOCUMENT_TREE|requestPermissions\s*\('
    for name,src in data.items():
        hit=re.search(forbidden,src)
        expect(hit is None,f"{name}: forbidden API or endpoint: "+(hit.group(0) if hit else ""))
    expect(merged.count("Shizuku.requestPermission(")==1,"Unexpected Shizuku prompt count")
    expect('getBoolean("reconnect"' not in merged and "referenceRoot" not in merged, "Implicit connection or fixture path")
    expect(merged.count("Intent.EXTRA_LOCAL_ONLY")==3,"Missing local-only input or output")
    expect(merged.count("LocalDocumentPicker()")==2 and merged.count("LocalDocumentsPicker()")==4,
           "Unexpected document picker count")
    expect("ParcelFileDescriptor.MODE_READ_ONLY" in data["GameFileService.kt"]
           and "LocalGamePaths.file(" in data["GameFileService.kt"],"File service read policy not found")
    auto=data["ForegroundModels.kt"]
    expect("files.connectIfAuthorized()" in auto and "files.authorizedAssetLease()" in auto,
           "Foreground refresh must use an authorized lease")
    expect(not any(k in auto for k in ("requestPermission(", ".connect(", "startService(", "startActivity(")),
           "Unexpected privilege request in foreground refresh")
    return {"kotlinFiles":len(data),"explicitShizukuRequestSites":1,"localImportPickers":6}
def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("apks",nargs="+",type=Path)
    ap.add_argument("--sources",action="store_true")
    ap.add_argument("--validation-slot",choices=("c17","scopedr7","repair1216"))
    opts=ap.parse_args()
    report={"artifacts":[main_apk(f,opts.validation_slot) for f in opts.apks]}
    if opts.sources:
        report["sourcePolicy"]=sources(Path(__file__).resolve().parents[1])
    print(json.dumps(report,indent=2,ensure_ascii=False))
if __name__=="__main__":
    try:main()
    except (ValueError,KeyError,OSError,zipfile.BadZipFile,subprocess.CalledProcessError) as exc:
        sys.exit("OFFLINE AUDIT FAILED: "+str(exc))

