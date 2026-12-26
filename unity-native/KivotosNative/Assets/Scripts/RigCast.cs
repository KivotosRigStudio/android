using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

// Kivotos Rig Studio adapter. The recipient keeps its own skeleton, skin and unanimated prop tracks.
public sealed class RigCast
{
    struct Binding
    {
        public Transform from, to;
        public Quaternion rotation;
        public Vector3 start, target, scale;
        public bool translate, stretch, face;
    }
    readonly List<Binding> links = new List<Binding>();
    readonly Transform source, recipient;
#if KRS_MOBILE
    readonly Transform turretRig;
    readonly bool staged,exSpace;
    readonly float exScale=1;
    static float Torso(JointPose[] rest) => rest.Where(p=>p.path.EndsWith("/Bip001 Spine") ||
        p.path.EndsWith("/Bip001 Spine1") || p.path.EndsWith("/Bip001 Spine2") ||
        p.path.EndsWith("/Bip001 Neck") || p.path.EndsWith("/Bip001 Head")).Sum(p=>p.t.magnitude);
    internal static Transform MainWeapon(Dictionary<string,Transform> bones) =>
        bones.GetValueOrDefault("Bip001_Weapon") ?? bones.GetValueOrDefault("Bip001 Weapon") ??
        bones.GetValueOrDefault("Bip001_Weapon_R") ?? bones.GetValueOrDefault("Bip001_Weapon_01");
#endif
    readonly float ratio;
    public int Count => links.Count;

    static float Leg(JointPose[] rest) => rest.Where(p=>p.path.EndsWith("/Bip001 L Calf") ||
        p.path.EndsWith("/Bip001 L Foot")).Sum(p=>p.t.magnitude);

    public RigCast(GameObject from,JointPose[] origin,GameObject to,Performer actor,bool stageSpace=false,bool exSpace=false)
    {
        source=from.transform; recipient=to.transform;
        // Some prefabs were serialized mid-pose. Their Avatar retains the neutral local transforms.
        var sourceBind=origin.ToDictionary(p=>p.path);
        var targetBind=actor.rest.ToDictionary(p=>p.path);
        float length=Leg(origin);
        ratio=length>0 ? Leg(actor.rest)/length : 1;
        var sourceBones=(source.Find("bone_root")??source).GetComponentsInChildren<Transform>(true);
        var rigRoot=recipient.Find("bone_root");
        var unique=sourceBones.GroupBy(t=>t.name).Where(g=>g.Count()==1).ToDictionary(g=>g.Key,g=>g.First());
#if KRS_MOBILE
        // Field NPCs wrap a second animator which otherwise overwrites the transferred pose.
        if(!rigRoot)
        {
            var animator=Find(to,"Bip001 Pelvis")?.GetComponentInParent<Animator>(true);
            if(animator)animator.runtimeAnimatorController=null;
        }
        // A vehicle animates the driver's hips relative to a moving turret.
        staged=stageSpace || (unique.TryGetValue("Bip001",out var hips) && hips.parent.name=="character_root");
        this.exSpace=exSpace;
        if(exSpace)
        {
            // Keep oversized bosses in the EX camera's framing, preserving normal height differences.
            var height=Torso(origin);
            var otherHeight=Torso(actor.rest);
            if(height>0 && otherHeight>height*1.5f)exScale=height/otherHeight;
        }
        if(source.name=="CH0242_root" || source.name=="CH0243_root")turretRig=rigRoot;
        if(source.name=="CH0243_root")
            foreach(var bone in sourceBones)
                if(bone.name.StartsWith("Bip002"))
                    unique[bone.name=="Bip002 Prop1"?"Bip001 Weapon":"Bip001"+bone.name.Substring(6)]=bone;
        if(exSpace && MainWeapon(unique) is Transform primary)
        {
            // A single gun may use the right-hand socket of a dual-wield rig.
            unique.TryAdd("Bip001_Weapon",primary);
            unique.TryAdd("Bip001 Weapon",primary);
            unique.TryAdd("Bip001_Weapon_R",primary);
            unique.TryAdd("Bip001_Weapon_01",primary);
            var other=unique.GetValueOrDefault("Bip001_Weapon_L") ?? unique.GetValueOrDefault("Bip001_Weapon_02") ??
                unique.GetValueOrDefault("Bip001_Weapon02");
            if(other)
            {
                unique.TryAdd("Bip001_Weapon_L",other);
                unique.TryAdd("Bip001_Weapon_02",other);
                unique.TryAdd("Bip001_Weapon02",other);
            }
        }
#endif
        foreach(var dst in recipient.GetComponentsInChildren<Transform>(true))
        {
            if (dst==recipient || (rigRoot && !dst.IsChildOf(rigRoot))) continue;
            var path=Path(dst,recipient);
            var src=source.Find(path);
            bool mouth=dst.name.Equals("bone_mouth",StringComparison.OrdinalIgnoreCase);
            if(!src && mouth)src=sourceBones.FirstOrDefault(t=>t.name.Equals(dst.name,StringComparison.OrdinalIgnoreCase));
            if (!src && !unique.TryGetValue(dst.name,out src)) continue;
            if (path.Contains("bone_prop/") && !source.Find(path)) continue;
            if(!sourceBind.TryGetValue(Path(src,source),out var a) || !targetBind.TryGetValue(path,out var b)) continue;
            bool face=path.Contains("Bip001 Head/") && (mouth || path.Contains("eye",StringComparison.OrdinalIgnoreCase) || path.Contains("Xtra"));
            bool gear=path.Contains("bone_prop/")||path.Contains("Weapon");
            links.Add(new Binding {from=src,to=dst,face=face,rotation=b.q*Quaternion.Inverse(a.q),
                start=a.t,target=b.t,scale=new Vector3(
                    Mathf.Abs(a.s.x)>1e-5f?b.s.x/a.s.x:b.s.x,Mathf.Abs(a.s.y)>1e-5f?b.s.y/a.s.y:b.s.y,
                    Mathf.Abs(a.s.z)>1e-5f?b.s.z/a.s.z:b.s.z),
                translate=dst.name=="bone_root" || dst.name=="Bip001" || dst.name=="Bip001 Pelvis" ||
                    exSpace && dst.name=="Bip001 Spine" || face || gear,
                stretch=face || gear || exSpace && dst.name is "Bip001 Head" or
                    "Bip001 L Hand" or "Bip001 R Hand" or
                    "Bip001 L Calf" or "Bip001 R Calf" or "Bip001 L Foot" or "Bip001 R Foot"});
        }
        // An unkeyed phone or bag starts at the recipient's own idle pose.
        if(actor.actions.Length>0)
        {
            var idle=actor.actions[0].animation;
            idle.SampleAnimation(to,0);
#if KRS_MOBILE
            // This summon only has entrance and retreat clips. At time zero the entire costume is inactive.
            if(exSpace && actor.code=="SM999901")
                foreach(var skin in to.GetComponentsInChildren<SkinnedMeshRenderer>(true))
                    if(StudioPlayer.FullCostume(skin) || skin.name.Contains("_Face"))skin.gameObject.SetActive(true);
            // Goliath's skinned cannon segments are siblings of the animated arm chain.
            if(exSpace && actor.code is "Goliath_Decagram_Vulcan" or "Goliath_Decagram_Vulcan_Colour")
                foreach(var arm in new[]{"Bip001 L UpperArm","Bip001 L Forearm","Bip001 R UpperArm","Bip001 R Forearm"})
                    Find(to,arm+"_01").SetParent(Find(to,arm),true);
            // SampleAnimation evaluates curves only. The idle events select mutually exclusive skins.
            foreach(var e in idle.events)
            {
                if(e.time>1e-5f)break;
                if(e.functionName is not ("AniEvt_EnableChildRenderer" or "AniEvt_DisableChildRenderer"))continue;
                if(e.intParameter>=0 && e.intParameter<recipient.childCount &&
                    recipient.GetChild(e.intParameter).TryGetComponent<SkinnedMeshRenderer>(out var skin))
                    skin.enabled=e.functionName=="AniEvt_EnableChildRenderer";
            }
#endif
        }
#if KRS_MOBILE
        if(exSpace && MainWeapon(unique) && !unique.ContainsKey("Bip001_Weapon_L"))
        {
            var offhand=Find(to,"Bip001_Weapon_L") ?? Find(to,"Bip001_Weapon_02") ?? Find(to,"Bip001_Weapon02");
            if(offhand)offhand.localScale=Vector3.one*.001f;
        }
#endif
    }

    public static string Path(Transform t,Transform root)
    {
        string result="";
        for (;t && t!=root;t=t.parent) result=t.name+(result==""?"":"/"+result);
        return result;
    }

    public void Apply()
    {
        recipient.SetPositionAndRotation(source.position,source.rotation);
#if KRS_MOBILE
        // A nested shot can scale the entire actor, including the halo and unskinned attachments.
        if(exSpace)recipient.localScale=source.lossyScale;
        // Each gunner's branch is already in bone_root space.
        if(turretRig)
        {
            recipient.rotation=source.rotation*Quaternion.Inverse(turretRig.localRotation);
            recipient.position+=source.position-turretRig.position;
        }
#endif
        foreach (var item in links)
        {
            item.to.localRotation=item.rotation*item.from.localRotation;
            if(item.translate) item.to.localPosition=item.target+(item.from.localPosition-item.start)*ratio;
#if KRS_MOBILE
            // A gun is a sibling of the pelvis. An idle holster offset from another
            // character must not be added to the authored motion a second time.
            if(!staged && (item.to.name is "Bip001_Weapon" or "Bip001 Weapon" ||
                exSpace && item.to.name is "Bip001_Weapon_R" or "Bip001_Weapon_L" or "Bip001_Weapon_01" or "Bip001_Weapon_02" or "Bip001_Weapon02"))
            {
                item.to.localPosition=item.from.localPosition*ratio;
                item.to.localRotation=item.from.localRotation;
            }
            // EX camera paths are in stage units. Extra parents above the hips can carry an entire shot.
            if((staged || exSpace) && item.to.name=="Bip001")
            {
                item.to.SetPositionAndRotation(item.from.position,item.from.rotation);
                if(exSpace)
                {
                    // Vehicle idle clips shrink the chassis and apply the inverse scale to the rider.
                    var scale=item.from.lossyScale*exScale;
                    var parent=item.to.parent.lossyScale;
                    if(parent.x!=0 && parent.y!=0 && parent.z!=0)
                        item.to.localScale=new Vector3(scale.x/parent.x,scale.y/parent.y,scale.z/parent.z);
                }
                continue;
            }
            // Eye joints can have opposite bind axes even when the body uses the same stage rig.
            if(staged && !(exSpace && item.face) && item.to.name.StartsWith("Bip001",StringComparison.Ordinal))
            {
                item.to.localRotation=item.from.localRotation;
                if(item.to.name.Contains("Weapon"))item.to.localPosition=item.from.localPosition;
            }
#endif
            if(item.stretch) item.to.localScale=Vector3.Scale(item.scale,item.from.localScale);
        }
    }

    public static Transform Find(GameObject root,string name) =>
        root.GetComponentsInChildren<Transform>(true).FirstOrDefault(t=>t.name==name);

    public static bool IsWeapon(Renderer r)
    {
        if(r.name.IndexOf("weapon",StringComparison.OrdinalIgnoreCase)<0)return false;
#if KRS_MOBILE
        // Soldier_Fuuki_MG and SG store the entire costume in a single _Weapon mesh.
        if(r is SkinnedMeshRenderer skin && StudioPlayer.FullCostume(skin))return false;
#endif
        return true;
    }
    public static bool IsHalo(Renderer r) => r.name.IndexOf("halo",StringComparison.OrdinalIgnoreCase)>=0 ||
        r.GetComponentInParent<NativeFollower>(true)!=null;

    public static bool IsActorPart(Renderer r) => IsHalo(r) || IsWeapon(r) ||
        r is SkinnedMeshRenderer && (r.name.EndsWith("_Body") || r.name.Contains("_Face"));

    public static void HideSource(GameObject root)
    {
        // The clip can animate Renderer.enabled. Keep evaluating it while excluding the original costume.
#if KRS_MOBILE
        var ex=root.transform.Find("Ex_Root") ?? root.transform.Find("EX_Root");
        var rig=root.transform.Find("bone_root");
#endif
        foreach(var r in root.GetComponentsInChildren<Renderer>(true))
        {
            if(!IsActorPart(r))continue;
#if KRS_MOBILE
            // FX_CH0331_Body shares the lead skeleton. Background actors have their own rigs.
            if(ex && r.transform.IsChildOf(ex) && (!rig || r is not SkinnedMeshRenderer skin ||
                !skin.bones.Any(b=>b && b.name=="Bip001 Head" && b.IsChildOf(rig))))continue;
#endif
            r.forceRenderingOff=true;
        }
    }

    // Partition triangles, keeping the original weights and bind poses on both sides of the neck.
    public static int Partition(GameObject actor,bool keepHead,List<Mesh> owned)
    {
        var head=Find(actor,"Bip001 Head");
        int triangles=0;
        foreach(var r in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
        {
            if (!r.sharedMesh || IsWeapon(r) || IsHalo(r)) { if (keepHead) r.enabled=false; continue; }
            var boneMask=r.bones.Select(b=>b && b.IsChildOf(head)).ToArray();
            if (!boneMask.Any(v=>v)) { if (keepHead) r.enabled=false; continue; }
#if KRS_MOBILE
            if (boneMask.All(v=>v))
            {
                if (!keepHead) r.forceRenderingOff=true;
                else for(int i=0;i<r.sharedMesh.subMeshCount;i++) triangles+=(int)r.sharedMesh.GetIndexCount(i)/3;
                continue;
            }
#endif
            Mesh mesh=r.sharedMesh;
            if(!owned.Contains(mesh))
            {
                mesh=UnityEngine.Object.Instantiate(mesh);
                owned.Add(mesh);
            }
            var ws=mesh.GetAllBoneWeights();
            var ns=mesh.GetBonesPerVertex();
            var mask=new float[mesh.vertexCount];
            int offset=0;
            for(int i=0;i<ns.Length;i++)
                for(int j=0;j<ns[i];j++)
                {
                    var w=ws[offset++];
                    if(boneMask[w.boneIndex]) mask[i]+=w.weight;
                }
            for(int s=0;s<mesh.subMeshCount;s++)
            {
                var indices=mesh.GetTriangles(s);
                var selection=new List<int>();
                for(int i=0;i<indices.Length;i+=3)
                {
                    bool upper=mask[indices[i]]+mask[indices[i+1]]+mask[indices[i+2]]>=1.5f;
                    if(upper!=keepHead) continue;
                    selection.Add(indices[i]); selection.Add(indices[i+1]); selection.Add(indices[i+2]);
                }
                mesh.SetTriangles(selection,s,false);
                triangles+=selection.Count/3;
            }
            r.sharedMesh=mesh;
            r.updateWhenOffscreen=true;
        }
        return triangles;
    }
}
