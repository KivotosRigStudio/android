using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Scripting;
using UnityEngine.Timeline;

[Serializable] public class DeviceGroup
{
    public string kind,group;
    public int root,timeline;
    public float duration;
    public bool only;
    public string[] meshes;
}

public sealed partial class StudioPlayer
{
    readonly List<(TrackAsset track,bool muted)> mutedTracks=new();
    bool jointMotion;
    Vector3 sceneFocus;
    float sceneDistance;
    ParticleSystem[] furnitureFx;

    void CloseGroup()
    {
        foreach(var t in mutedTracks)if(t.track)t.track.muted=t.muted;
        mutedTracks.Clear();
        furnitureFx=null;
        sceneDistance=0;
    }

    public void ApplyPlacement(CastRole person)
    {
        transform.SetLocalPositionAndRotation(new Vector3(person.x,person.y,person.z),Quaternion.Euler(0,person.yaw,0));
        transform.localScale=new Vector3(person.flip?-person.scale:person.scale,person.scale,person.scale);
    }

    [Preserve] public void PlaceActor(string message)
    {
        if(!Ready || loading || output!=null)return;
        var person=JsonUtility.FromJson<CastRole>(message);
        ensemble[person.seat].ApplyPlacement(person);
    }

    void PrepareFurniture(DeviceGroup group)
    {
        var prefab=bundles.Get<GameObject>(group.root);
        if(!prefab)throw new InvalidOperationException("家具模型不可用");
        Subject=Spawn(prefab,root.transform);
        furnitureFx=Subject.GetComponentsInChildren<ParticleSystem>(true);
        if(group.kind=="object")return;
        var timeline=bundles.Get<TimelineAsset>(group.timeline);
        if(!timeline)throw new InvalidOperationException("家具时间轴不可用");
        var directors=Subject.GetComponentsInChildren<PlayableDirector>(true);
        Director=directors.FirstOrDefault(d=>d.playableAsset==timeline)??directors.FirstOrDefault();
        if(!Director)throw new InvalidOperationException("家具没有导演绑定");
        Director.playableAsset=timeline;
        void Select(TrackAsset track,bool selected)
        {
            bool groupTrack=track is GroupTrack;
            if(groupTrack)selected=track.name==group.group || track.name=="Object_Idle" && string.IsNullOrEmpty(group.group);
            if(track is AnimationTrack && Director.GetGenericBinding(track) is not Animator)selected=false;
            if(track.muted==selected)
            {
                mutedTracks.Add((track,track.muted));
                track.muted=!selected;
            }
            foreach(var child in track.GetChildTracks())Select(child,selected);
        }
        foreach(var track in timeline.GetRootTracks())Select(track,true);
        Director.extrapolationMode=DirectorWrapMode.Hold;
        Director.timeUpdateMode=DirectorUpdateMode.Manual;
        Director.Play();
        Duration=group.duration;
        performanceCamera=Subject.GetComponentInChildren<Camera>(true);
    }

    static Bounds ShowProp(GameObject owner,string[] meshes,bool only)
    {
        Bounds? bounds=null;
        foreach(var part in owner.GetComponentsInChildren<Renderer>(true))
        {
            bool show=meshes.Contains(part.name) || part is SkinnedMeshRenderer mesh &&
                mesh.sharedMesh && meshes.Contains(mesh.sharedMesh.name);
            if(!show)
            {
                if(only)part.forceRenderingOff=true;
                continue;
            }
            part.forceRenderingOff=false;
            if(only)
            {
                part.gameObject.SetActive(true);
                part.enabled=true;
            }
            var b=part.bounds;
            if(bounds.HasValue)b.Encapsulate(bounds.Value);
            bounds=b;
        }
        return bounds??throw new InvalidOperationException("该模型没有匹配的道具部件");
    }

    void OpenGroup(DeviceTake take)
    {
        var settings=take.group;
        root=new GameObject("Stage");
        root.transform.SetParent(transform,false);
        Subject=root;
        Duration=0;
        if(settings.kind=="cafe" || settings.kind=="object")PrepareFurniture(settings);
        for(int i=0;i<take.roles.Length;i++)
        {
            var role=take.roles[i];
            var seat=take.slots[i];
            var cafe=settings.kind=="cafe";
            if(cafe)role.clip=seat.moves[0].clip;
            var actor=NewSeat(role,false);
            actor.jointMotion=settings.kind=="joint";
            if(settings.kind=="prop" && role.clip==0)
            {
                actor.root=new GameObject("Model");
                actor.root.transform.SetParent(actor.transform,false);
                actor.Subject=actor.Origin=actor.Cast=actor.SpawnActor(actor.Actor,actor.root.transform,false);
                actor.CollectRig();
                actor.Duration=4;
            }
            else actor.Open();
            if(cafe)
            {
                actor.squadAnchor=Subject.transform;
                actor.slot=seat;
                actor.squadMove=role.clip;
            }
            else Duration=Mathf.Max(Duration,actor.Duration);
            actor.ApplyPlacement(role);
            CollectSeatAudio(actor,cafe?seat.moves[0].start:0);
            if(settings.kind=="prop")ShowProp(actor.Origin,settings.meshes,settings.only);
        }
        if(Duration<=0)Duration=5;
        CollectRig();
        Rewind();
        FrameGroup(settings);
        CameraView();
    }

    void FrameGroup(DeviceGroup group)
    {
        float size=Mathf.Max(1,ensemble.Count*.52f);
        sceneFocus=new Vector3(0,.56f,0);
        sceneDistance=3.85f+Mathf.Max(0,size-1);
        if(group.kind=="joint" || group.kind=="team")return;
        Bounds? bounds=null;
        foreach(var r in gameObject.GetComponentsInChildren<Renderer>())
        {
            if(r is ParticleSystemRenderer || r.forceRenderingOff || !r.enabled)continue;
            var b=r.bounds;
            if(bounds.HasValue)b.Encapsulate(bounds.Value);
            bounds=b;
        }
        if(bounds.HasValue && bounds.Value.size.sqrMagnitude>.0001f)
        {
            var b=bounds.Value;
            sceneFocus=b.center;
            sceneDistance=Mathf.Clamp(Mathf.Max(b.size.y,b.size.x*.67f,b.size.z*.68f)*3.25f,.7f,18f);
        }
        if(!group.only && group.kind!="object" && group.kind!="local")sceneDistance=Mathf.Max(3.7f,sceneDistance);
    }
}
