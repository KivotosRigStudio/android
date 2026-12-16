#!/usr/bin/env python3
"""Build offline lookup tables. Only display strings and native lookup keys belong here.
No GLB, timing curves, mouth events, camera samples, media paths or web URLs are read by the app.
Usage: python3 tools/recast_labels.py /reference/catalog /source/src/components/recast
"""
from pathlib import Path
import ast, json, re, sys
from urllib.parse import quote
from collections import Counter

assets=Path(__file__).resolve().parents[1]/'app/src/main/assets'
source,ui=map(Path,sys.argv[1:3])
def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))
data=read(source/'index.json')
models=read(source/'models.json')
assert data['version']==models['version']==1
local=read(assets/'local-keys.json')['actors']
for actor in read(assets/'jpEx.json'):
    if actor['id'] in local:
        local[actor['studio']]=local[actor['id']]
def key(value):
    if not value:return ''
    return local[value]
def label_columns(match):
    values=ast.literal_eval('('+match+',)')
    assert len(values)==4 and all(isinstance(v,str) for v in values)
    return values
def labels(src):
    return re.findall(r"\bl\(((?:\s*'(?:[^'\\]|\\.)*'\s*,?){4})\)",src)
sceneText=(ui/'sceneLabels.ts').read_text()
sceneNames={}
for item in sceneText.splitlines():
    if not item.lstrip().startswith("['"):continue
    name=item.split("'")[1]
    if not name.startswith(('sccutscene-','timeline-','group/')):continue
    identifier=name if name.startswith('group/') else 'scene/'+name
    sceneNames[identifier]=label_columns(labels(item)[0])
assert len(sceneNames)==36
def write(file, records):
    ids=set()
    with (assets/file).open('w',encoding='utf-8',newline='\n') as out:
        for row in records:
            assert not any(any(c in v for c in '\n\t\r') for v in row)
            assert row[0] not in ids, row[0]
            ids.add(row[0])
            print(*row,sep='\t',file=out)
    print(file,len(ids))
roles=[]
for item in sceneText.split("export const storyRoles",1)[1].splitlines():
    if not item.lstrip().startswith("['"):continue
    roles.append((item.split("'")[1],*label_columns(labels(item)[0])))
assert len(roles)==9
write('recast-roles.tsv',roles)
rows=[]
actions={a['id']:a for a in data['actions']}
for id,a in actions.items():
    k=a['kind']
    if k=='formation' and not a['name'].lower().endswith('pickup'):k='idle'
    if a.get('mapping')=='gesture':k='gesture'
    if k=='story':k='takes'
    rows.append((id,k,a['name'],a['rig'].lower(),key(a.get('actor')),key(a.get('driver')),a.get('stage',''),str(round(a['duration'],2))))
for model in models['models']:
    actor=key(model['actor'])
    for clip in model['clips']:
        story=clip.get('story','')
        id='model/'+quote(model['actor'],safe='')+'/'+str(clip['index'])
        rows.append((id,'aliases' if story else 'model',clip['name'],actor,actor,actor,story,str(round(clip['duration'],2))))
write('recast-lookup.tsv',rows)
groups=[]
for scene in data['scenes']:
    roles=[]
    for r in scene['roles']:
        a=next(actions[p['action']] for p in r['parts'] if not p.get('hold'))
        roles.append(r['key']+':'+key(a.get('actor')))
    flag='supplemental' if scene.get('supplemental') else ('suggested' if scene.get('suggested') else '')
    groups.append((scene['id'],scene['name'],','.join(roles),str(round(scene['duration'],2)),flag,*sceneNames[scene['id']]))
write('recast-scenes.tsv',groups)
assert all(k not in (assets/f).read_text() for k in ['https://','.glb.gz','"mouth"','"camera"','.bin'] for f in ['recast-lookup.tsv','recast-scenes.tsv'])
lang={v[0]:v for v in (label_columns(row) for row in labels((ui/'labels.ts').read_text()))}
for row in [
    ('换人','配役','배역','Recast'),('提起学生','生徒をつまむ','학생 들기','Pick up student'),
    ('换演目录暂不可用','配役一覧を開けません','배역 목록을 열 수 없음','Recast list unavailable'),
    ('选择片段','動作を選択','동작 선택','Choose clip'),('匹配本机片段','端末の動作を検索','기기 동작 찾기','Find local clip'),
    ('本机未安装此资源','端末にこのデータがありません','기기에 리소스가 없음','Not installed on device'),
    ('本机动画缺少可用轨道','端末のトラックが見つかりません','기기에 사용 가능한 트랙이 없음','No usable local track'),
    ('菜单时长仅供参考，以本机资源为准。','再生時間は端末内のデータに従います。','재생 시간은 기기 데이터에 따라 다릅니다.','Playback uses the installed version.'),
    ('上移','上へ','위로','Move up'),('下移','下へ','아래로','Move down'),('移除片段','動作を削除','동작 제거','Remove clip'),
    ('原服没有匹配的剧情镜头','この版に対応するカメラがありません','이 버전에는 일치하는 카메라가 없음','No matching local camera'),
    ('未找到本机剧情场景','端末内にシーンがありません','기기에서 장면을 찾을 수 없음','Local story scene unavailable'),
    ('同台需要一至四个片段','動作を1〜4個選択','동작 1~4개 선택','Choose 1–4 clips'),
    ('已换人','配役を変更しました','배역 변경됨','Cast updated'),
    ('片段不在同一镜头','クリップは同じカットではありません','클립이 같은 장면에 속하지 않습니다','Clips do not share a shot'),
    ('当前服缺少所选片段','現在の版にこの動作がありません','현재 서버에 동작이 없음','Selected clip is unavailable on this server')
]:lang[row[0]]=row
write('recast-labels.tsv',lang.values())
