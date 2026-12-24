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
        public bool translate, stretch;
    }
    readonly List<Binding> links = new List<Binding>();
    readonly Transform source, recipient;
#if KRS_MOBILE
    readonly Transform turretRig;
    readonly bool staged;
#endif
    readonly float ratio;
    public int Count => links.Count;

    static float Leg(JointPose[] rest) => rest.Where(p=>p.path.EndsWith("/Bip001 L Calf") ||
        p.path.EndsWith("/Bip001 L Foot")).Sum(p=>p.t.magnitude);

    public RigCast(GameObject from,JointPose[] origin,GameObject to,Performer actor,bool stageSpace=false)
    {
        source=from.transform; recipient=to.transform;
        // Some prefabs were serialized mid-pose. Their Avatar retains the neutral local transforms.
        var sourceBind=origin.ToDictionary(p=>p.path);
        var targetBind=actor.rest.ToDictionary(p=>p.path);
        float length=Leg(origin);
        ratio=length>0 ? Leg(actor.rest)/length : 1;
        var sourceBones=source.GetComponentsInChildren<Transform>(true);
        var rigRoot=recipient.Find("bone_root");
        var unique=sourceBones.GroupBy(t=>t.name).Where(g=>g.Count()==1).ToDictionary(g=>g.Key,g=>g.First());
#if KRS_MOBILE
        // A vehicle animates the driver's hips relative to a moving turret.
        staged=stageSpace || (unique.TryGetValue("Bip001",out var hips) && hips.parent.name=="character_root");
        if(source.name=="CH0242_root" || source.name=="CH0243_root")turretRig=rigRoot;
        if(source.name=="CH0243_root")
            foreach(var bone in sourceBones)
                if(bone.name.StartsWith("Bip002"))
                    unique[bone.name=="Bip002 Prop1"?"Bip001 Weapon":"Bip001"+bone.name.Substring(6)]=bone;
#endif
        foreach(var dst in recipient.GetComponentsInChildren<Transform>(true))
        {
            if (dst==recipient || (rigRoot && !dst.IsChildOf(rigRoot))) continue;
            var path=Path(dst,recipient);
            var src=source.Find(path);
            if (!src && !unique.TryGetValue(dst.name,out src)) continue;
            if (path.Contains("bone_prop/") && !source.Find(path)) continue;
            if(!sourceBind.TryGetValue(Path(src,source),out var a) || !targetBind.TryGetValue(path,out var b)) continue;
            bool face=path.Contains("Bip001 Head/") && (path.ToLowerInvariant().Contains("eye") || path.Contains("Xtra"));
            bool gear=path.Contains("bone_prop/")||path.Contains("Weapon");
            links.Add(new Binding {from=src,to=dst,rotation=b.q*Quaternion.Inverse(a.q),
                start=a.t,target=b.t,scale=new Vector3(
                    Mathf.Abs(a.s.x)>1e-5f?b.s.x/a.s.x:b.s.x,Mathf.Abs(a.s.y)>1e-5f?b.s.y/a.s.y:b.s.y,
                    Mathf.Abs(a.s.z)>1e-5f?b.s.z/a.s.z:b.s.z),
                translate=dst.name=="bone_root" || dst.name=="Bip001" || dst.name=="Bip001 Pelvis" || face || gear,
                stretch=face || gear});
        }
        // An unkeyed phone or bag starts at the recipient's own idle pose.
        if(actor.actions.Length>0) actor.actions[0].animation.SampleAnimation(to,0);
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
            if(!staged && item.to.name is "Bip001_Weapon" or "Bip001 Weapon")
            {
                item.to.localPosition=item.from.localPosition*ratio;
                item.to.localRotation=item.from.localRotation;
            }
            if(staged && item.to.name.StartsWith("Bip001",StringComparison.Ordinal))
            {
                // Scene prefabs may already be positioned metres away along their authored tracks.
                if(item.to.name=="Bip001")item.to.SetPositionAndRotation(item.from.position,item.from.rotation);
                else item.to.localRotation=item.from.localRotation;
                if(item.to.name.Contains("Weapon"))item.to.localPosition=item.from.localPosition;
            }
#endif
            if(item.stretch) item.to.localScale=Vector3.Scale(item.scale,item.from.localScale);
        }
    }

    public static Transform Find(GameObject root,string name) =>
        root.GetComponentsInChildren<Transform>(true).FirstOrDefault(t=>t.name==name);

    public static bool IsWeapon(Renderer r) => r.name.IndexOf("weapon",StringComparison.OrdinalIgnoreCase)>=0;
    public static bool IsHalo(Renderer r) => r.name.IndexOf("halo",StringComparison.OrdinalIgnoreCase)>=0 ||
        r.GetComponentInParent<NativeFollower>(true)!=null;

    public static bool IsActorPart(Renderer r) => IsHalo(r) || IsWeapon(r) ||
        r is SkinnedMeshRenderer && (r.name.EndsWith("_Body") || r.name.Contains("_Face"));

    public static void HideSource(GameObject root)
    {
        // The clip can animate Renderer.enabled. Keep evaluating it while excluding the original costume.
#if KRS_MOBILE
        var ex=root.transform.Find("Ex_Root") ?? root.transform.Find("EX_Root");
#endif
        foreach(var r in root.GetComponentsInChildren<Renderer>(true))
        {
#if KRS_MOBILE
            if(ex && r.transform.IsChildOf(ex))continue;
#endif
            if(IsActorPart(r)) r.forceRenderingOff=true;
        }
    }

    // Partition triangles, keeping the original weights and bind poses on both sides of the neck.
    public static int Partition(GameObject actor,bool keepHead,List<Mesh> owned)
    {
        var head=Find(actor,"Bip001 Head");
        int triangles=0;
        foreach(var r in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
        {
            if (!r.sharedMesh || IsWeapon(r)) { if (keepHead) r.enabled=false; continue; }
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
