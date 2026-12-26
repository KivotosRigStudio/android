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
    bool secondary,afterEx;
    bool UsesExRig=>mode==StudioMode.EX || afterEx;
    JointPose[] boundRest;
    DeviceSlot slot;
    SkinnedMeshRenderer[] driverBodies;
    bool DriverVisible=>driverBodies==null || driverBodies.Length==0 ||
        Array.Exists(driverBodies,r=>r.enabled && r.gameObject.activeInHierarchy);
    readonly List<(PlayableDirector director,GameObject driver,TimelineClip span,AnimationEvent[] events,MouthAtlas[] mouths)> faceTracks=new();
    StudioPlayer battle;
    float battleStart;
    readonly List<Renderer> covered=new();
    readonly List<Light> shaded=new();

    void CloseSeats()
    {
        faceTracks.Clear();
        driverBodies=null;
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
        battle.afterEx=true;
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
        var leadPrefix=container.name+"_";
        for(int i=0;i<take.roles.Length;i++)
        {
            var role=take.roles[i];
            var seat=take.slots[i];
            if(seat.moves!=null && seat.moves.Length>0)
            {
                BindSquad(role,seat,targets);
                continue;
            }
            bool original=role.body==seat.actor && role.head==0 && (role.weapon==0 || role.weapon==role.body) && role.halo==0 && role.mouth<0 && role.prop==0 &&
                role.eyeSource==0 && role.mouthSource==0 &&
                !role.hideWeapon && !role.hideHalo && role.hidden.Length==0 && (role.shown?.Length??0)==0 && role.tune?.Edited!=true;
            if(original && mode!=StudioMode.EX)continue;
            bool lead=mode==StudioMode.EX && Cast && i==0;
            bool found=lead;
            foreach(var node in targets)
            {
                Transform source;
                if(lead)
                {
                    // Some shots animate a second full costume in a nested timeline. Ignore outline-only FX.
                    if(node.parent==Origin.transform || !node.name.StartsWith(leadPrefix,StringComparison.Ordinal) ||
                        !node.TryGetComponent<SkinnedMeshRenderer>(out var skin) || !FullCostume(skin) ||
                        !skin.sharedMaterials.Any(m=>m && m.name.StartsWith(leadPrefix+"Face",StringComparison.Ordinal)))continue;
                    source=node.parent;
                }
                else
                {
                    if(!seat.targets.Contains(node.name.Replace(" [Timeline]","")))continue;
                    source=node.Find("bone_root") || !string.IsNullOrEmpty(seat.branch)?node:node.GetComponentsInChildren<Transform>(true)
                        .FirstOrDefault(x=>x.name=="bone_root")?.parent;
                }
                if(!source)continue;
                // Timeline instantiates these animators after Spawn. Hidden drivers must keep writing bones.
                var animator=source.GetComponentInParent<Animator>(true);
                if(animator)
                {
                    animator.cullingMode=AnimatorCullingMode.AlwaysAnimate;
                    animator.fireEvents=false;
                }
                var driver=source.gameObject;
                var director=source.GetComponentInParent<PlayableDirector>(true);
                if(mode==StudioMode.EX)MapMaterials(driver);
                if(original)
                {
                    if(!driver.GetComponent<MouthAtlas>())RestoreMouths(driver);
                    var receivers=driver.GetComponents<MouthAtlas>();
                    if(receivers.Length>0)role.mouthGrid=receivers[0].Grid;
                    BindFaceTracks(director,driver,receivers);
                }
                else
                {
                    var child=NewSeat(role,true);
                    if(mode==StudioMode.EX)child.mode=StudioMode.EX;
                    child.BindSeat(driver,seat);
                    Warnings.AddRange(child.Warnings);
                    BindFaceTracks(director,driver,child.mouths);
                    Debug.Log($"Studio seat {i+1} {node.name} → {child.Actor.code} bones {child.Retarget.Count}");
                }
                found=true;
            }
            if(!found)
            {
                Warnings.Add("未找到席位 · "+string.Join("/",seat.targets));
                Debug.LogWarning("Studio seat roots: "+string.Join(", ",targets.Where(x=>x.name=="bone_root" && x.parent).Select(x=>x.parent.name)));
            }
        }
    }

    void BindFaceTracks(PlayableDirector director,GameObject driver,MouthAtlas[] receivers)
    {
        if(!director || director.playableAsset is not TimelineAsset timeline)return;
        // Masked replacements still need the source costume's renderer events.
        if(receivers.Length==0)
        {
            if(!driver.GetComponent<MouthAtlas>())RestoreMouths(driver);
            receivers=driver.GetComponents<MouthAtlas>();
            if(receivers.Length==0)return;
        }
        void AddClips(AnimationTrack track)
        {
            if(track.mutedInHierarchy)return;
            if(track.infiniteClip && track.infiniteClip.events is { Length: >0 } recorded)
                faceTracks.Add((director,driver,null,recorded,receivers));
            foreach(var span in track.GetClips())
            {
                if(span.asset is not AnimationPlayableAsset asset || !asset.clip)continue;
                var events=asset.clip.events.Where(e=>e.time+1e-5f>=span.clipIn).ToArray();
                // The cut-in preset enables the normal and alternate costumes before their renderer cues.
                if(events.Any(e=>e.functionName=="LoadPresetIndex"))
                    foreach(var skin in driver.GetComponentsInChildren<SkinnedMeshRenderer>(true))
                        if(skin.transform.parent==driver.transform && FullCostume(skin))skin.gameObject.SetActive(true);
                if(events.Length>0)faceTracks.Add((director,driver,span,events,receivers));
            }
            // Override tracks inherit the parent animator and have no output of their own.
            foreach(var child in track.GetChildTracks().OfType<AnimationTrack>())AddClips(child);
        }
        foreach(var track in timeline.GetOutputTracks().OfType<AnimationTrack>())
            if(director.GetGenericBinding(track) is Animator a && a.gameObject==driver)AddClips(track);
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
        // The first Timeline evaluation recreates the cut-in's halo particles under this anchor.
        if(mode==StudioMode.EX && actor.transform.Find("HaloRoot") is Transform originalHalo)
            originalHalo.gameObject.SetActive(false);
        if(!string.IsNullOrEmpty(spec.branch))
        {
            foreach(var r in actor.GetComponentInParent<Animator>(true).GetComponentsInChildren<Renderer>(true))
                if(r.name.StartsWith(spec.branch+"_") && r is not ParticleSystemRenderer)r.forceRenderingOff=true;
        }
        foreach(var part in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
            if(mode==StudioMode.EX ? part.bones.Any(b=>b && b.name is "Bip001 Head" or "Bip001 Pelvis" or
                "Bip001 L Forearm" or "Bip001 R Forearm" or "Bip001 L Calf" or "Bip001 R Calf") :
                !part.name.Contains("GamePad") && !part.name.Contains("Phone") && !part.name.Contains("Bag"))
                part.forceRenderingOff=true;
        foreach(var part in root.GetComponentsInChildren<Renderer>(true))part.gameObject.layer=24;
        CollectRig();
        foreach(var mouth in mouths)mouth.ResetPose();
    }

    bool SampleBattle(float t,bool reset)
    {
        if(!battle)return false;
        bool active=t>=battleStart;
        if(active!=battle.root.activeSelf)
        {
            if(active)
            {
                foreach(var mouth in battle.mouths)mouth.ResetPose();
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
        if(reset)foreach(var entry in faceTracks)foreach(var mouth in entry.mouths)mouth.ResetPose();
        foreach(var (director,driver,span,events,receivers) in faceTracks)
        {
            if(!driver.activeInHierarchy)continue;
            double local=director.time;
            if(span==null)NativeMotion.Face(receivers,events,(float)local);
            // Some cuts write the last expression exactly at the end, before a gap.
            else if(local+1e-5>=span.start && local<=span.end+1e-5)
                NativeMotion.Face(receivers,events,(float)span.ToLocalTime(local));
        }
        if(!secondary && driverBodies!=null)
        {
            bool visible=DriverVisible;
            if(Cast!=Origin && Cast.activeSelf!=visible)Cast.SetActive(visible);
            if(HeadDonor && HeadDonor.activeSelf!=visible)HeadDonor.SetActive(visible);
            if(gunOwner && gunOwner.activeSelf!=visible)gunOwner.SetActive(visible);
            if(haloOwner && haloOwner.activeSelf!=visible)haloOwner.SetActive(visible);
        }
        foreach(var child in ensemble)
        {
            if(child==battle)continue;
            if(child.squadAnchor){child.SampleSquad(t+stageOffset,reset);continue;}
            if(child.slot==null){child.Sample(t,reset);continue;}
            bool visible=child.Origin && child.Origin.activeInHierarchy && child.DriverVisible &&
                (child.slot.windows.Length==0 || Array.Exists(child.slot.windows,w=>t>=w.start && t<w.end));
            bool entered=!child.root.activeSelf;
            if(visible!=child.root.activeSelf)child.root.SetActive(visible);
            if(!visible)continue;
            child.Sample(t,reset || entered);
        }
    }
}
