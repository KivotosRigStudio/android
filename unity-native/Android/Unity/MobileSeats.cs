using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Rendering.Universal;
using UnityEngine.Timeline;

[Serializable] public class SeatWindow { public float start,end; }
[Serializable] public class SeatMove { public int clip; public float start,end,offset,speed,x,y,z,yaw; }
[Serializable] public class DeviceSlot
{
    public int actor;
    public string key,branch,riderTrack,socket;
    public SeatMove[] moves;
    public string[] targets;
    public SeatWindow[] windows;
}

public sealed partial class StudioPlayer
{
    readonly List<StudioPlayer> ensemble=new();
    bool secondary;
    JointPose[] boundRest;
    DeviceSlot slot;
    PlayableDirector localDirector;
    AnimationTrack faceTrack;
    StudioPlayer battle;
    float battleStart;
    readonly List<Renderer> covered=new();
    readonly List<Light> shaded=new();

    void CloseSeats()
    {
        covered.Clear();
        shaded.Clear();
        foreach(var actor in ensemble)
        {
            actor.Close();
            Destroy(actor.gameObject);
        }
        ensemble.Clear();
        battle=null;
    }

    StudioPlayer NewSeat(CastRole role,bool embedded)
    {
        var go=new GameObject("Seat "+(ensemble.Count+1));
        go.transform.SetParent(transform,false);
        var player=go.AddComponent<StudioPlayer>();
        player.enabled=false;
        player.secondary=true;
        player.playing=false;
        ensemble.Add(player);
        player.library=library;
        player.bundles=bundles;
        player.host=host;
        player.rules=rules;
        player.dynamics=dynamics;
        player.overview=overview;
        player.keyLight=keyLight;
        player.mode=StudioMode.Animation;
        player.Choose(role,embedded);
        return player;
    }

    static void EnableBoundTracks(PlayableDirector director)
    {
        if(director.playableAsset is not TimelineAsset tl)return;
        foreach(var track in tl.GetOutputTracks().Where(x=>x.muted))
        {
            var target=director.GetGenericBinding(track);
            if(track is AnimationTrack && target is Animator rig && rig.GetComponentInChildren<Camera>(true) ||
                track is ActivationTrack && target is GameObject item &&
                (item.GetComponent<SkinnedMeshRenderer>() || item.GetComponentInChildren<Camera>(true)))
                track.muted=false;
        }
    }

    void BindRiders(TrackAsset[] tracks)
    {
        foreach(var seat in currentTake.slots)
        {
            if(string.IsNullOrEmpty(seat.riderTrack))continue;
            var track=tracks.OfType<AnimationTrack>().FirstOrDefault(t=>t.name==seat.riderTrack);
            if(!track){Warnings.Add("缺少乘员轨道 · "+seat.riderTrack);continue;}
            var socket=RigCast.Find(Origin,seat.socket);
            if(!socket){Warnings.Add("缺少乘员挂点 · "+seat.socket);continue;}
            var mount=new GameObject("Rider").transform;
            mount.SetParent(socket,false);
            mount.localRotation=Quaternion.Euler(90,0,0);
            var rider=SpawnActor(library.actors[ActorIndex(seat.actor)],mount,false);
            Director.SetGenericBinding(track,rider.GetComponent<Animator>());
        }
    }

    void PrepareGuests(DeviceTake take)
    {
        if(!performanceCamera)
        {
            performanceCamera=Origin.GetComponentsInChildren<Camera>(true).FirstOrDefault(c=>c.gameObject.activeInHierarchy)
                ?? Origin.GetComponentInChildren<Camera>(true);
            if(performanceCamera)CameraView();
            else Warnings.Add("缺少原始镜头，已使用自由镜头");
        }
        BindGuests(Origin,take);
        if(!Origin.GetComponentsInChildren<Light>(true).Any(l=>l.type==LightType.Directional))
            keyLight.enabled=true;
        if(take.battle==0)return;
        var lead=take.roles[0];
        int original=lead.clip;
        lead.clip=take.battle;
        battle=NewSeat(lead,false);
        lead.clip=original;
        battle.Open();
        battle.root.SetActive(false);
        battleStart=Duration;
        Duration+=battle.Duration;
        CollectSeatAudio(battle,battleStart);
        CameraView();
    }

    void CollectSeatAudio(StudioPlayer child,float start)
    {
        foreach(var sound in child.actionSounds)
            AddSound(sound.cue,start+sound.offset);
        Warnings.AddRange(child.Warnings);
    }

    void BindGuests(GameObject container,DeviceTake take)
    {
        var targets=StageRoots(container).SelectMany(g=>g.GetComponentsInChildren<Transform>(true)).ToArray();
        for(int i=mode==StudioMode.EX?1:0;i<take.roles.Length;i++)
        {
            var role=take.roles[i];
            var seat=take.slots[i];
            if(seat.moves!=null && seat.moves.Length>0)
            {
                BindSquad(role,seat,targets);
                continue;
            }
            if(role.body==seat.actor && role.head==0 && role.weapon==0 && role.halo==0 && role.mouth<0 && role.prop==0 &&
                role.eyeSource==0 && role.mouthSource==0 &&
                !role.hideWeapon && !role.hideHalo && role.hidden.Length==0 && (role.shown?.Length??0)==0 && role.tune?.Edited!=true)continue;
            bool found=false;
            foreach(var node in targets)
            {
                if(!seat.targets.Contains(node.name.Replace(" [Timeline]","")))continue;
                var source=node.Find("bone_root") || !string.IsNullOrEmpty(seat.branch)?node:node.GetComponentsInChildren<Transform>(true)
                    .FirstOrDefault(x=>x.name=="bone_root")?.parent;
                if(!source)continue;
                var child=NewSeat(role,true);
                child.BindSeat(source.gameObject,seat);
                Debug.Log($"Studio seat {i+1} {node.name} → {child.Actor.code} bones {child.Retarget.Count}");
                found=true;
            }
            if(!found)
            {
                Warnings.Add("未找到席位 · "+string.Join("/",seat.targets));
                Debug.LogWarning("Studio seat roots: "+string.Join(", ",targets.Where(x=>x.name=="bone_root" && x.parent).Select(x=>x.parent.name)));
            }
        }
    }

    IEnumerable<GameObject> StageRoots(GameObject container)
    {
        yield return container;
        foreach(var go in gameObject.scene.GetRootGameObjects())
            if(go.name.EndsWith(" [Timeline]",StringComparison.Ordinal))yield return go;
    }

    void BindSeat(GameObject actor,DeviceSlot spec)
    {
        root=new GameObject("Cast");
        root.transform.SetParent(transform,false);
        root.SetActive(false);
        Origin=actor;
        slot=spec;
        boundRest=BindPose(actor,null);
        PrepareCast();
        if(!string.IsNullOrEmpty(spec.branch))
        {
            foreach(var r in actor.GetComponentInParent<Animator>(true).GetComponentsInChildren<Renderer>(true))
                if(r.name.StartsWith(spec.branch+"_") && r is not ParticleSystemRenderer)r.forceRenderingOff=true;
        }
        foreach(var part in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
            if(!part.name.Contains("GamePad") && !part.name.Contains("Phone") && !part.name.Contains("Bag"))
                part.forceRenderingOff=true;
        foreach(var part in root.GetComponentsInChildren<Renderer>(true))part.gameObject.layer=24;
        localDirector=actor.GetComponentInParent<PlayableDirector>(true);
        if(localDirector && localDirector.playableAsset is TimelineAsset tl)
            faceTrack=tl.GetOutputTracks().OfType<AnimationTrack>().FirstOrDefault(x=>
                localDirector.GetGenericBinding(x) is Animator a && a.gameObject==actor);
        CollectRig();
    }

    bool SampleBattle(float t,bool reset)
    {
        if(!battle)return false;
        bool active=t>=battleStart;
        if(active!=battle.root.activeSelf)
        {
            if(active)
            {
                covered.AddRange(root.GetComponentsInChildren<Renderer>(true).Where(x=>!x.forceRenderingOff));
                shaded.AddRange(root.GetComponentsInChildren<Light>(true).Where(l=>l.enabled));
                foreach(var r in covered)r.forceRenderingOff=true;
                foreach(var l in shaded)l.enabled=false;
                foreach(var child in ensemble)if(child!=battle)child.root.SetActive(false);
            }
            else
            {
                foreach(var r in covered)if(r)r.forceRenderingOff=false;
                ApplyPieces();
                foreach(var l in shaded)if(l)l.enabled=true;
                covered.Clear();
                shaded.Clear();
            }
            keyLight.enabled=active || !root.GetComponentsInChildren<Light>(true).Any(l=>l.type==LightType.Directional);
            battle.root.SetActive(active);
            CameraView();
            reset=true;
        }
        if(active)battle.Sample(t-battleStart,reset);
        return active;
    }

    void SampleSeats(float t,bool reset)
    {
        foreach(var child in ensemble)
        {
            if(child==battle)continue;
            if(child.squadAnchor){child.SampleSquad(t+stageOffset,reset);continue;}
            if(child.slot==null){child.Sample(t,reset);continue;}
            bool visible=child.Origin && child.Origin.activeInHierarchy &&
                (child.slot.windows.Length==0 || Array.Exists(child.slot.windows,w=>t>=w.start && t<w.end));
            bool entered=!child.root.activeSelf;
            if(visible!=child.root.activeSelf)child.root.SetActive(visible);
            if(!visible)continue;
            if(child.faceTrack && child.localDirector)
            {
                double local=child.localDirector.time;
                foreach(var c in child.faceTrack.GetClips())
                    if(local>=c.start && local<c.end && c.asset is AnimationPlayableAsset a && a.clip)
                        NativeMotion.Face(child.mouths,a.clip,(float)c.ToLocalTime(local));
            }
            child.Sample(t,reset || entered);
        }
    }
}
