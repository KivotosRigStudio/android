using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.SceneManagement;
using UnityEngine.Timeline;

[Serializable] public class SceneShot
{
    public int clip;
    public string path,target;
}
[Serializable] public class DeviceStage
{
    public int id,root,timeline,environment;
    public int setRoot;
    public string setTrack;
    public float setOffset;
    public string director,name;
    public SceneBinding[] bindings;
    public SceneShot[] shots;
    public SoundCue[] cues;
    public float offset,duration;
}

public sealed partial class StudioPlayer
{
    Scene level;
    int environment;
    string levelRegion;
    float stageOffset;
    Camera[] lenses;
    PlayableDirector stageBackdrop;
    PlayableDirector stageSet;
    Animator[] backgrounds;
    ParticleSystem[] ambientFx;
    readonly List<NativeMotion> shotMotions=new();
    readonly List<(TimelineClip span,AnimationClip animation,MouthAtlas[] mouths)> stageFaces=new();
    readonly List<(Transform origin,GameObject effect,float start)> stageEffects=new();
    Transform squadAnchor;
    int squadMove;

    async Awaitable UnloadLevel()
    {
        await SceneManager.UnloadSceneAsync(level);
        level=default;
        environment=0;
        backgrounds=null;
        ambientFx=null;
    }

    async Awaitable LoadLevel(DeviceStage stage,string region)
    {
        if(stage.environment==0 || level.isLoaded)return;
        var owner=bundles.Owner(stage.environment);
        string path=owner.GetAllScenePaths().Single(x=>string.Equals(x,bundles.Entry(stage.environment).path,StringComparison.OrdinalIgnoreCase));
        await SceneManager.LoadSceneAsync(path,LoadSceneMode.Additive);
        level=SceneManager.GetSceneByPath(path);
        if(!level.isLoaded) throw new InvalidOperationException("缺少场景 · "+path);
        environment=stage.environment;
        levelRegion=region;
        var roots=level.GetRootGameObjects();
        foreach(var g in roots)
        {
            foreach(var c in g.GetComponentsInChildren<Camera>(true))c.enabled=false;
            foreach(var listener in g.GetComponentsInChildren<AudioListener>(true))listener.enabled=false;
        }
        backgrounds=roots.SelectMany(g=>g.GetComponentsInChildren<Animator>())
            .Where(a=>a.runtimeAnimatorController && a.runtimeAnimatorController.animationClips.Length==1).ToArray();
        foreach(var a in backgrounds)
        {
            a.cullingMode=AnimatorCullingMode.AlwaysAnimate;
            a.speed=0;
            a.Update(0);
        }
        ambientFx=roots.SelectMany(g=>g.GetComponentsInChildren<ParticleSystem>(true)).ToArray();
        foreach(var ps in ambientFx)
        {
            ps.Stop(false,ParticleSystemStopBehavior.StopEmittingAndClear);
            if(ps.useAutoRandomSeed){ps.useAutoRandomSeed=false;ps.randomSeed=175479435;}
        }
        Debug.Log($"Studio level {level.name}, {roots.Length} roots, lights {LightmapSettings.lightmaps.Length}, {ambientFx.Length} emitters");
    }

    void CloseStage()
    {
        if(stageBackdrop)stageBackdrop.Stop();
        if(stageSet)stageSet.Stop();
        stageSet=null;
        stageBackdrop=null;
        foreach(var anim in shotMotions)anim.Dispose();
        shotMotions.Clear();
        stageFaces.Clear();
        stageEffects.Clear();
        stageOffset=0;
        lenses=null;
        squadAnchor=null;
    }

    void PrepareStage()
    {
        var stage=currentTake.stage;
        Duration=stage.duration;
        stageOffset=stage.offset;
        var prefab=bundles.Get<GameObject>(stage.root);
        if(!prefab)throw new InvalidOperationException("缺少场景预制体 · "+stage.name);
        Subject=Spawn(prefab,root.transform);
        if(stage.setRoot!=0)
        {
            var scenery=Spawn(bundles.Get<GameObject>(stage.setRoot),root.transform);
            stageSet=scenery.GetComponent<PlayableDirector>();
            stageSet.timeUpdateMode=DirectorUpdateMode.Manual;
            stageSet.extrapolationMode=DirectorWrapMode.Hold;
            foreach(var track in ((TimelineAsset)stageSet.playableAsset).GetOutputTracks())
            {
                if(track.name==stage.setTrack || track.muted)continue;
                mutedTracks.Add((track,false));
                track.muted=true;
            }
        }
        var anchor=string.IsNullOrEmpty(stage.director)?Subject.transform:Subject.transform.Find(stage.director);
        if(!anchor)throw new InvalidOperationException("没有找到导演 · "+stage.director);
        Director=anchor.GetComponent<PlayableDirector>();
        if(Director && (stage.timeline==0 || stage.bindings?.Length>0) && Director.playableAsset is TimelineAsset backdrop)
        {
            // The unbound edits carry only animation tracks. Keep the released set's scenery and FX.
            stageBackdrop=Director;
            stageBackdrop.timeUpdateMode=DirectorUpdateMode.Manual;
            stageBackdrop.extrapolationMode=DirectorWrapMode.Hold;
            foreach(var track in backdrop.GetOutputTracks().OfType<AnimationTrack>())
                if(Director.GetGenericBinding(track) is Animator a &&
                    (a.transform.Find("bone_root") || a.GetComponentInChildren<Camera>(true)))
                    Director.ClearGenericBinding(track);
            Director=null;
        }
        if(stage.timeline!=0)
        {
            var tl=bundles.Get<TimelineAsset>(stage.timeline);
            if(!tl)throw new InvalidOperationException("没有找到场景时间轴 · "+stage.name);
            if(!Director)Director=root.AddComponent<PlayableDirector>();
            if(Director.playableAsset!=tl)Director.playableAsset=tl;
            if(stage.bindings!=null)foreach(var b in stage.bindings)
            {
                var track=tl.GetOutputTracks().OfType<AnimationTrack>().FirstOrDefault(x=>x.name==b.name);
                var target=Subject.transform.Find(b.path);
                if(!track || !target){Warnings.Add("缺少轨道绑定 · "+b.name);continue;}
                Director.SetGenericBinding(track,target.GetComponent<Animator>()??target.gameObject.AddComponent<Animator>());
            }
            foreach(var d in Subject.GetComponentsInChildren<PlayableDirector>(true))
            {
                if(d.playableAsset is not TimelineAsset timeline)continue;
                foreach(var t in timeline.GetOutputTracks().OfType<AnimationTrack>())
                    if(d.GetGenericBinding(t) is Animator animator)animator.runtimeAnimatorController=null;
            }
        }
        else
        {
            if(Director)Director.enabled=false;
            Director=null;
            foreach(var shot in stage.shots)
            {
                Transform t=string.IsNullOrEmpty(shot.path)?RigCast.Find(Subject,shot.target):Subject.transform.Find(shot.path);
                var clip=bundles.Get<AnimationClip>(shot.clip);
                if(!clip || !t) throw new InvalidOperationException("缺少分镜绑定 · "+shot.clip);
                if(!t.GetComponent<Animator>())t.gameObject.AddComponent<Animator>();
                t.gameObject.SetActive(true);
                shotMotions.Add(new NativeMotion(t.gameObject,new ActionClip{animation=clip,duration=clip.length}));
            }
        }
    }

    void BindStage()
    {
        if(stageSet)
        {
            stageSet.RebuildGraph();
            stageSet.Play();
        }
        if(stageBackdrop)
        {
            stageBackdrop.RebuildGraph();
            stageBackdrop.Play();
        }
        var roots=StageRoots(Subject).ToArray();
        if(level.isLoaded)foreach(var go in level.GetRootGameObjects())MapMaterials(go);
        foreach(var scene in roots)MapMaterials(scene);
        lenses=roots.SelectMany(g=>g.GetComponentsInChildren<Camera>(true)).OrderByDescending(c=>c.depth).ToArray();
        foreach(var c in lenses){c.enabled=false;c.targetTexture=null;}
        performanceCamera=lenses.FirstOrDefault(c=>c.gameObject.activeInHierarchy)??lenses.FirstOrDefault();
        if(!performanceCamera)Warnings.Add("场景没有原始镜头，已使用自由镜头");
        keyLight.enabled=!roots.Any(g=>g.GetComponentsInChildren<Light>(true).Any(l=>l.type==LightType.Directional));
        BindGuests(Subject,currentTake);
        BindStageEvents();
        Debug.Log($"Studio stage {Subject.name} lenses {lenses.Length}, seats {ensemble.Count}, directors {roots.Sum(x=>x.GetComponentsInChildren<PlayableDirector>(true).Length)}, emitters {roots.Sum(x=>x.GetComponentsInChildren<ParticleSystem>(true).Length)}, FX events {stageEffects.Count}, faces {stageFaces.Count}");
    }

    void BindStageEvents()
    {
        if(!Director || Director.playableAsset is not TimelineAsset timeline)return;
        foreach(var track in timeline.GetOutputTracks().OfType<AnimationTrack>())
        {
            if(track.mutedInHierarchy || Director.GetGenericBinding(track) is not Animator actor)continue;
            foreach(var span in track.GetClips())
            {
                if(span.asset is not AnimationPlayableAsset asset || !asset.clip)continue;
                var events=asset.clip.events;
                if(events.Any(e=>e.functionName.Contains("MouthTile") || e.functionName.EndsWith("ChildRenderer")))
                {
                    if(!actor.GetComponent<MouthAtlas>())RestoreMouths(actor.gameObject);
                    stageFaces.Add((span,asset.clip,actor.GetComponents<MouthAtlas>()));
                }
                foreach(var cue in events)
                {
                    if(!cue.functionName.EndsWith("InstantiateFx") || cue.objectReferenceParameter is not GameObject prefab)continue;
                    double time=span.start+(cue.time-span.clipIn)/span.timeScale;
                    if(time<span.start-1e-5 || time>span.end+1e-5)continue;
                    var go=Spawn(prefab,root.transform);
                    go.SetActive(false);
                    var systems=go.GetComponentsInChildren<ParticleSystem>(true);
                    var fx=new MotionEffect{parent=actor.name,time=(float)time-stageOffset,timer=1};
                    foreach(var ps in systems)
                    {
                        var m=ps.main;
                        fx.timer=Mathf.Max(fx.timer,m.startDelay.constantMax+m.duration+m.startLifetime.constantMax);
                    }
                    stageEffects.Add((actor.transform,go,fx.time));
                    actionEffects.Add((go,systems,fx,fx.time));
                }
            }
        }
    }

    void BindSquad(CastRole role,DeviceSlot seat,Transform[] targets)
    {
        var anchor=targets.FirstOrDefault(x=>x.name==seat.targets[0]);
        if(!anchor){Warnings.Add("未找到小队站位 · "+seat.targets[0]);return;}
        role.clip=seat.moves[0].clip;
        var member=NewSeat(role,false);
        member.Open();
        member.slot=seat;
        member.squadAnchor=anchor;
        member.transform.SetParent(anchor,false);
        member.Origin.transform.SetLocalPositionAndRotation(Vector3.zero,Quaternion.identity);
        foreach(var r in member.root.GetComponentsInChildren<Renderer>(true))r.gameObject.layer=24;
        member.squadMove=role.clip;
        CollectSeatAudio(member,seat.moves[0].start-stageOffset);
    }

    void SampleSquad(float t,bool reset)
    {
        SeatMove active=null;
        foreach(var move in slot.moves)if(t>=move.start && t<move.end){active=move;break;}
        if(root.activeSelf!=(active!=null))root.SetActive(active!=null);
        if(active==null)return;
        if(squadMove!=active.clip)
        {
            squadMove=active.clip;
            Motion.Dispose();
            action=Array.FindIndex(Source.actions,a=>a.id==squadMove);
            Motion=new NativeMotion(Origin,Action);
            reset=true;
        }
        if(active.speed!=0)
            root.transform.SetLocalPositionAndRotation(new Vector3(active.x,active.y,active.z),Quaternion.Euler(0,active.yaw,0));
        Sample((t-active.start)*(active.speed==0?1:active.speed)+active.offset,reset);
    }

    void SampleStage(float t,float dt,bool reset)
    {
        if(stageSet)
        {
            stageSet.time=t+currentTake.stage.setOffset;
            stageSet.Evaluate();
        }
        if(stageBackdrop)
        {
            stageBackdrop.time=Math.Min(t,Math.Max(0,stageBackdrop.duration-1.0/Fps));
            stageBackdrop.Evaluate();
        }
        foreach(var shot in shotMotions)shot.Sample(t);
        foreach(var (span,animation,faces) in stageFaces)
        {
            if(reset)foreach(var mouth in faces)mouth.ResetPose();
            if(t+stageOffset>=span.start && t+stageOffset<span.end)
                NativeMotion.Face(faces,animation,(float)span.ToLocalTime(t+stageOffset));
        }
        foreach(var (origin,fx,start) in stageEffects)
            if(t>=start-1e-6f && (reset || t-dt<start))
                fx.transform.SetPositionAndRotation(origin.position,origin.rotation);
        if(level.isLoaded)
        {
            foreach(var a in backgrounds)
            {
                var state=a.GetCurrentAnimatorStateInfo(0);
                if(state.length<=0)continue;
                a.Play(state.fullPathHash,0,t/state.length);
                a.Update(0);
            }
            foreach(var ps in ambientFx)if(ps.gameObject.activeInHierarchy)Simulate(ps,dt,reset);
        }
        if(view!=0)return;
        Camera next=null;
        foreach(var c in lenses)
        {
            if(!c || !c.gameObject.activeInHierarchy)continue;
            if(!next)next=c;
            else if(c.enabled)c.enabled=false;
        }
        if(!next)return;
        if(performanceCamera!=next)
        {
            if(performanceCamera)performanceCamera.enabled=false;
            performanceCamera=next;
            CameraView();
        }
        if(!next.enabled)next.enabled=true;
    }
}
