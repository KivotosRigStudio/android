using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

[Serializable] public class FollowRule
{
    public string path,target;
    public Vector3 position,lo,hi,forward;
    public Quaternion rotation,initial;
    public float kp,kq;
    public bool fix;
}
[Serializable] public class ChainRule
{
    public string path;
    public float hz,damping,elasticity,stiffness,inert;
    public Vector3 gravity,force;
    public bool limit;
}
[Serializable] public class PartRule { public string path,part; public int mesh; }
[Serializable] public class GripRule { public string hand,bone,side; }
[Serializable] public class RigRules
{
    public JointPose[] rest;
    public FollowRule[] followers;
    public ChainRule[] chains;
    public PartRule[] parts;
    public GripRule[] grips;
}
[Serializable] public class DeviceActor
{
    public int id;
    public string code;
    public int[] clips;
    public RigRules rig;
}
[Serializable] public class CastRole
{
    [NonSerialized] public Vector2Int mouthGrid;
    public int body,source,clip,next,head,weapon,halo,mouth;
    public int eyeSource,mouthSource;
    public int seat;
    public float x,y,z,yaw,scale;
    public bool flip;
    public bool hideWeapon,hideHalo;
    public int prop,propClip;
    public string mount;
    public string[] hidden,shown,meshes;
    public DeviceTuning tune;
}

public sealed partial class StudioPlayer
{
    Dictionary<int,RigRules> rules=new();
    static JointPose[] BindPose(GameObject actor,RigRules rig)
    {
        var poses=new Dictionary<string,JointPose>();
        var core=actor.transform.Find("bone_root");
        if(!core) core=actor.transform;
        foreach(var t in core.GetComponentsInChildren<Transform>(true))
        {
            string path=RigCast.Path(t,actor.transform);
            poses.TryAdd(path,new JointPose{ path=path,t=t.localPosition,q=t.localRotation,s=t.localScale });
        }
        if(rig?.rest!=null) foreach(var pose in rig.rest)
        {
            // CH0176's Avatar has a posed shoulder. Its prefab matches the actual skin bind pose.
            if(actor.name=="CH0176" && pose.path.EndsWith("/Bip001 L UpperArm",StringComparison.Ordinal))continue;
            poses[pose.path]=pose;
        }
        return poses.Values.ToArray();
    }

    void RestoreActor(GameObject actor,Performer person)
    {
        var rig=rules[person.id];
        if(!actor.GetComponent<Animator>()) actor.AddComponent<Animator>();
        if(rig.followers!=null) foreach(var rule in rig.followers)
        {
            var bone=actor.transform.Find(rule.path);
            if(!bone) continue;
            var follow=bone.gameObject.AddComponent<NativeFollower>();
            follow.FollowTarget=actor.transform.Find(rule.target);
            follow.TargetRelativePosition=rule.position;
            follow.TargetRelativeRotation=rule.rotation;
            follow.ClampMinOffset=rule.lo;
            follow.ClampMaxOffset=rule.hi;
            follow.FollowPositionPower=rule.kp;
            follow.FollowRotationPower=rule.kq;
            follow.FixYRotation=rule.fix;
            follow.LocalForward=rule.forward;
            follow.InitialRotation=rule.initial;
        }
        if(rig.chains!=null) foreach(var rule in rig.chains)
        {
            var target=actor.transform.Find(rule.path);
            if(!target) continue;
            var chain=actor.AddComponent<DynamicStrand>();
            chain.Root=target;
            chain.UpdateRate=rule.hz;
            chain.Damping=rule.damping;
            chain.Elasticity=rule.elasticity;
            chain.Stiffness=rule.stiffness;
            chain.Inert=rule.inert;
            chain.Gravity=rule.gravity;
            chain.Force=rule.force;
            chain.LimitAxisY=rule.limit;
        }
        RestoreMouths(actor);
    }

    // Stars and eye highlights can use the face shader but have only their own accessory bones.
    static bool FaceSkin(SkinnedMeshRenderer skin)=>skin.bones.Any(b=>b && b.name=="Bip001 Head");

    static void RestoreMouths(GameObject actor)
    {
        foreach(var skin in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
        {
            var materials=skin.sharedMaterials;
            for(int i=0;i<materials.Length;i++)
            {
                var mat=materials[i];
                if(mat && mat.HasProperty("_MouthTileTex") && mat.GetTexture("_MouthTileTex")
                    && (!mat.HasProperty("_KMode") || mat.GetFloat("_KMode")==3) && FaceSkin(skin))
                {
                    var mouth=actor.AddComponent<MouthAtlas>();
                    mouth.MouthRenderer=skin;
                    mouth.MouthMaterialIndex=i;
                    mouth.MouthDefaultUV=mat.GetTextureOffset("_MouthTileTex");
                }
            }
        }
    }

    Performer BuildActor(DeviceActor spec,ActionClip[] actions)
    {
        var prefab=bundles.Get<GameObject>(spec.id,spec.code);
        if(!prefab) throw new InvalidOperationException("资源包中没有模型 "+spec.code);
        var rule=spec.rig??new RigRules();
        rules[spec.id]=rule;
        var person=new Performer{id=spec.id,code=spec.code,label=spec.code,prefab=prefab,
            rest=BindPose(prefab,rule),cutin=new CutinData{directorPath="Ex_Root"}};
        var list=spec.clips.Select(id=>Array.Find(actions,a=>a.id==id)).Where(c=>c!=null).ToList();
        if(list.Count==0)
        {
            var anim=prefab.GetComponent<Animator>();
            if(anim && anim.runtimeAnimatorController)
                foreach(var c in anim.runtimeAnimatorController.animationClips.Distinct().Where(c=>c && !c.legacy))
                    list.Add(new ActionClip { id=-1-list.Count,label=c.name,animation=c,duration=Mathf.Max(c.length,1f/Fps),
                        loop=c.isLooping,effects=Array.Empty<MotionEffect>(),sounds=Array.Empty<SoundCue>() });
        }
        person.actions=list.ToArray();
        return person;
    }

    int ActorIndex(int id)
    {
        int n=Array.FindIndex(library.actors,p=>p.id==id);
        if(n<0) throw new InvalidOperationException("角色资源尚未下载 · "+id);
        return n;
    }

    void Choose(CastRole role,bool embedded=false)
    {
        model=ActorIndex(role.body);
        source=embedded?model:ActorIndex(role.source);
        head=role.head==0?-1:ActorIndex(role.head);
        weapon=role.weapon==0?-1:ActorIndex(role.weapon);
        halo=role.halo==0?-1:ActorIndex(role.halo);
        action=Math.Max(0,Array.FindIndex(Source.actions,a=>a.id==role.clip));
        transition=role.next==0?-1:Array.FindIndex(Source.actions,a=>a.id==role.next);
        FaceOverride=role.mouth;
        currentRole=role;
    }
    CastRole currentRole;

    void SetFaceTexture(int id,string key,string tint)
    {
        var face=HeadDonor?HeadDonor:Cast;
        if(id==0 && (!UsesExRig || key!="_MouthTileTex" || Origin==face || FaceOverride>=0))return;
        var prefab=id==0?Origin:library.actors[ActorIndex(id)].prefab;
        var sourceMat=prefab.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(FaceSkin)
            .SelectMany(r=>r.sharedMaterials).FirstOrDefault(m=>m && m.shader &&
                (m.shader.name=="MX/C-EyesMouth" || m.HasProperty("_KMode") && m.GetFloat("_KMode")==3) && m.GetTexture(key));
        var targets=face.GetComponents<MouthAtlas>();
        if(id==0)
        {
            foreach(var mouth in targets)mouth.motionMouth=sourceMat;
            return;
        }
        if(!sourceMat || targets.Length==0)
        {
            Warnings.Add(key=="_MainTex"?"角色没有兼容的眼睛贴图":"角色没有兼容的口型贴图");
            return;
        }
        var block=new MaterialPropertyBlock();
        foreach(var mouth in targets)
        {
            if(key=="_MouthTileTex")mouth.selectedMouth=sourceMat;
            var mesh=mouth.MouthRenderer;
            mesh.GetPropertyBlock(block,mouth.MouthMaterialIndex);
            block.SetTexture(key,sourceMat.GetTexture(key));
            if(sourceMat.HasProperty(tint))block.SetColor(tint,sourceMat.GetColor(tint));
            mesh.SetPropertyBlock(block,mouth.MouthMaterialIndex);
        }
    }

    static bool Named(string name,string token)=>name.IndexOf(token,StringComparison.OrdinalIgnoreCase)>=0;

    internal static bool FullCostume(SkinnedMeshRenderer skin)
    {
        var bones=skin.bones;
        return bones.Any(b=>b && b.name=="Bip001 Pelvis") && bones.Any(b=>b && b.name=="Bip001 Head");
    }

    bool IsCorePart(GameObject owner,int actorId,Renderer r)
    {
        if(RigCast.IsHalo(r) || RigCast.IsWeapon(r))return true;
        if(Named(r.name,"chair"))return false;
        rules.TryGetValue(actorId,out var rig);
        var parts=rig?.parts;
        var path=RigCast.Path(r.transform,owner.transform);
        var rule=parts?.FirstOrDefault(p=>p.path==path) ??
            parts?.FirstOrDefault(p=>p.path==r.name || p.path.EndsWith("/"+r.name,StringComparison.Ordinal));
        if(rule?.part is "body" or "head" or "hair" or "face" or "halo" or "weapon" or "shield")return true;
        if(rule?.part is "other" or "accessory" && r is SkinnedMeshRenderer accessory && !Named(r.name,"prop"))
        {
            var bones=accessory.bones;
            var head=RigCast.Find(owner,"Bip001 Head");
            if(head && bones.Length>0 && bones.All(b=>b && b.IsChildOf(head)))return true;
        }
        // Some costumes have separate sleeves, arms, hands or legs tagged as "other".
        // Check the joints too: HandGrenade and Handgun are props.
        if(rule?.part=="other" && r is SkinnedMeshRenderer skin)
        {
            if(FullCostume(skin))return true;
            if((Named(r.name,"_Arm") || Named(r.name,"_Hand") || Named(r.name,"_Leg") ||
                Named(r.name,"_Jacket") || Named(r.name,"_Shirt")) &&
                skin.bones.Any(b=>b && (Named(b.name,"Forearm") || Named(b.name,"Calf"))))
                return true;
        }
        if(Named(r.name,"prop") || Named(r.name,"hanky") || (Named(r.name,"box") && !Named(r.name,"boxcat")))return false;
        // A standalone drone or Boxcat is itself the selected model, even when classified as a prop.
        if(owner==Cast && parts?.Length==1 && rule?.part is "prop" or "other")return true;
        if(rule?.part is "accessory" or "prop" or "magazine")return false;
        // Some NPCs have a single skinned costume classified as "other".
        return r is SkinnedMeshRenderer && parts?.Any(p=>p.part=="body")!=true;
    }

    void PartsVisibility()
    {
        Cast.GetComponent<MouthAtlas>()?.BindDriver(Origin.transform);
        if(HeadDonor)HeadDonor.GetComponent<MouthAtlas>()?.BindDriver(Origin.transform);
        SetFaceTexture(currentRole.eyeSource,"_MainTex","_EyeTint");
        if(currentRole.mouthSource!=0)SetFaceTexture(currentRole.mouthSource,"_MouthTileTex","_MouthTint");
        var mouth=(HeadDonor?HeadDonor:Cast).GetComponent<MouthAtlas>();
        var grid=currentRole.mouthGrid=mouth?mouth.Grid:Vector2Int.zero;
        if(FaceOverride>=0 && (FaceOverride%100>=grid.x || FaceOverride/100>=grid.y))
            currentRole.mouth=FaceOverride=-1;
        if(mouth && !mouth.selectedMouth)SetFaceTexture(0,"_MouthTileTex","_MouthTint");
        bool borrowedWeapon=currentRole.prop!=0 && currentRole.meshes.Any(name=>name.IndexOf("Weapon",StringComparison.OrdinalIgnoreCase)>=0);
        foreach(var r in root.GetComponentsInChildren<Renderer>(true))
        {
            if(!string.IsNullOrEmpty(slot?.branch) && currentRole.weapon==0 && RigCast.IsWeapon(r))r.forceRenderingOff=true;
            if(((currentRole.hideWeapon || borrowedWeapon) && RigCast.IsWeapon(r)) || (currentRole.hideHalo && RigCast.IsHalo(r)))
                r.forceRenderingOff=true;
        }
    }
}
