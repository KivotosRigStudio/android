#!/usr/bin/env python3
"""Fail-closed verification of a same-signature, isolated MuMu QA package pair.

Run with Android 35 build tools on PATH. This helper does not invoke adb, install
or grant any permissions. Optional --production compares the regular APK too.
"""
import argparse, hashlib, json, re, runpy, shutil, subprocess
from pathlib import Path

BASE='io.github.kivotos.studio'
VALIDATION=BASE+'.validation'
def require(condition, label):
    if not condition:raise ValueError(label)
def run(name,*args):
    return subprocess.run([shutil.which(name) or name,*map(str,args)],check=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE).stdout.decode('utf-8','replace')
def fields(tree,field):
    return re.findall(r'\bA: '+re.escape(field)+r'(?:\(0x[0-9a-f]+\))?="([^"]*)"',tree)
def signer(path):
    text=run('apksigner','verify','--verbose','--print-certs',path)
    require('Verified using v2 scheme (APK Signature Scheme v2): true' in text or
        'Verified using v3 scheme (APK Signature Scheme v3): true' in text,'Missing v2/v3 signature')
    certs=re.findall(r'Signer #\d+ certificate SHA-256 digest:\s*([a-fA-F0-9]{64})',text)
    require(len(certs)==1,'Expected one APK signer')
    return certs[0].lower()
def identity(path,expected,main=False,abi='universal',validation=VALIDATION,scheme='kivotosrig-qa'):
    run('zipalign','-c','-P','16','4',path)
    tree=run('aapt','dump','xmltree',path,'AndroidManifest.xml')
    badging=run('aapt','dump','badging',path)
    require(fields(tree,'package')==[expected],f'Package mismatch: {expected}')
    require(not fields(tree,'android:sharedUserId'),'sharedUserId would break isolation')
    permissions=run('aapt','dump','permissions',path)
    require('android.permission.INTERNET' not in permissions,'Internet permission')
    require('android.permission.MANAGE_EXTERNAL_STORAGE' not in permissions,'External storage manager')
    require('android.permission.REQUEST_INSTALL_PACKAGES' not in permissions,'Package installer permission')
    require('android.permission.QUERY_ALL_PACKAGES' not in permissions,'Global package query permission')
    grants=set(re.findall(r"uses-permission(?:-sdk-\d+)?: name='([^']+)'",permissions))
    authorities=fields(tree,'android:authorities')
    require(all(a.startswith(validation+'.') and ';' not in a for a in authorities),'Provider not QA scoped')
    if main:
        require(set(authorities)=={validation+'.shizuku',validation+'.androidx-startup'},'Incorrect QA providers')
        require(grants=={'moe.shizuku.manager.permission.API_V23',validation+'.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'},'Excess QA permissions')
        require('moe.shizuku.manager.permission.API_V23' in permissions,'Missing Shizuku declaration')
        require('permission: '+BASE+'.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION' not in permissions,'Old permission namespace')
        require("launchable-activity: name='"+BASE+".MainActivity'" in badging,'Wrong launcher')
        require(BASE+'.StudioUnityActivity' in fields(tree,'android:name'),'Wrong Unity activity')
        require('rikka.shizuku.ShizukuProvider' in fields(tree,'android:name'),'Missing Shizuku provider')
        require(fields(tree,'android:scheme')==[scheme] and fields(tree,'android:host')==['studio'],'Competing deep-link filters')
        require(not fields(tree,'android:targetPackage'),'Main package must not target another app')
        require("application-label:'Kivotos 验收 " in badging,'Distinct launcher label missing')
        if validation==BASE+'.repair1216.validation':
            require(fields(tree,'android:versionName') in (['0.5-Repair1216'],['0.5-rc.1'],['0.5-rc.2']),'Wrong repair version')
        elif validation==BASE+'.scopedr7.validation':
            require(fields(tree,'android:versionName') in (['0.5'],['0.5-ScopedR7']),'Wrong R7 version')
        else:
            require("versionName='0.5-" in badging,'Wrong or missing native Unity player version')
        native=next((line for line in badging.splitlines() if line.startswith('native-code:')),'')
        expected_abis={'x86_64','arm64-v8a'} if abi=='universal' else {abi}
        require(set(re.findall(r"'([^']+)'",native))==expected_abis,'Unexpected ABI set')
    else:
        require(not grants and not fields(tree,'android:scheme'),'Probe cannot expose permissions or link routes')
        require(fields(tree,'android:targetPackage')==[validation],'Instrumentation targets wrong package')
        require(BASE+'.OriginalExportProbe' in fields(tree,'android:name'),'Unexpected runner')
    return {'name':path.name,'package':expected,'bytes':path.stat().st_size,'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),
        'target':fields(tree,'android:targetPackage'),'authorities':authorities,'schemes':fields(tree,'android:scheme'),
        'version':fields(tree,'android:versionName'),'signer':signer(path),'permissions':sorted(grants),'internet':False}
def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('apk',type=Path);ap.add_argument('probe',type=Path);ap.add_argument('--production',type=Path)
    ap.add_argument('--abi',choices=('universal','arm64-v8a','x86_64'),default='universal',
                    help='Require exactly this standalone ABI set; default is both architectures')
    ap.add_argument('--validation-slot',choices=('c17','scopedr7','repair1216'))
    ap.add_argument('--prior-qa',type=Path,help='Required exact earlier QA reference for C17 no-overlap proof')
    args=ap.parse_args()
    rules=runpy.run_path(str(Path(__file__).with_name('check-offline-apk.py')))
    validation,scheme=rules['validation_identity'](args.validation_slot)
    app=identity(args.apk,validation,True,args.abi,validation,scheme)
    probe=identity(args.probe,validation+'.test',False,args.abi,validation,scheme)
    require(app['signer']==probe['signer'],'Application and probe signers differ')
    if args.validation_slot=='c17':
        require(args.prior_qa is not None,'C17 must explicitly compare prior QA')
        old=run('aapt','dump','xmltree',args.prior_qa,'AndroidManifest.xml')
        require(fields(old,'package')==[VALIDATION] and app['signer']!=signer(args.prior_qa),'C17 not independently signed')
        require(set(fields(old,'android:authorities')).isdisjoint(app['authorities']+probe['authorities']),'C17 provider collides with C16')
        require(set(fields(old,'android:scheme')).isdisjoint(app['schemes']),'C17 scheme collides with C16')
    if args.production:
        old=run('aapt','dump','xmltree',args.production,'AndroidManifest.xml')
        require(fields(old,'package')==[BASE],'Invalid production reference')
        require(set(fields(old,'android:authorities')).isdisjoint(app['authorities']+probe['authorities']),'Duplicate providers')
        require(set(fields(old,'android:scheme')).isdisjoint(app['schemes']),'Competing URI schemes')
    print(json.dumps({'app':app,'probe':probe,'productionCompared':bool(args.production),
                       'priorQaCompared':bool(args.prior_qa),'launcher':validation+'/'+BASE+'.MainActivity',
                       'runner':validation+'.test/'+BASE+'.OriginalExportProbe'},indent=2))
if __name__=='__main__':main()
