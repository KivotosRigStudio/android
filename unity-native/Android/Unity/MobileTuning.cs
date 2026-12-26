using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Scripting;

[Serializable] public class DeviceTuning
{
    public bool grip,locked,showBag;
    public float arm;
    public string anchor;
    public DeviceOffset[] adjustments;
    public bool Edited=>!grip || locked || showBag || arm!=0 || !string.IsNullOrEmpty(anchor) || adjustments?.Length>0;
}

[Serializable] public class DeviceOffset
{
    public string name,source;
    public float x,y,z,pitch,yaw,roll,sx,sy,sz;
    public bool muted;
}

[Serializable] public class DeviceParts
{
    public string[] renderers,defaultHidden,bones,drivers;
    public int mouthCols,mouthRows,mouth;
}
[Serializable] public class DevicePartsList { public DeviceParts[] slots; }

public sealed partial class StudioPlayer
{
    struct LocalState
    {
        public Vector3 pos,scale;
        public Quaternion rot;
        public LocalState(Transform node)
        {
            pos=node.localPosition;
            rot=node.localRotation;
            scale=node.localScale;
        }
        public void Restore(Transform node)
        {
            node.SetLocalPositionAndRotation(pos,rot);
            node.localScale=scale;
        }
    }
    readonly Dictionary<Transform,LocalState> corrections=new();
    readonly Dictionary<string,Transform> joints=new(StringComparer.OrdinalIgnoreCase);
    readonly Dictionary<string,Transform> driverJoints=new(StringComparer.OrdinalIgnoreCase);
    readonly Dictionary<Transform,LocalState> idlePose=new();
    readonly Dictionary<Transform,JointPose> resting=new();
    readonly List<(Transform upper,Transform elbow,Transform wrist,Transform other,Vector3 offset)> hands=new();
    Transform gun,originalGun,headNode,haloNode,bodyNode,propNode,piano;
    Transform[] bagRoots;
    GameObject gunOwner,haloOwner;
    Renderer[] sourceWeapons,targetWeapons;
    readonly List<Renderer> pieces=new();
    readonly HashSet<string> defaultHidden=new();
    Vector3 anchorOffset;
    Quaternion anchorRotation;

    void ClearTuning()
    {
        corrections.Clear();
        joints.Clear();
        driverJoints.Clear();
        idlePose.Clear();
        resting.Clear();
        hands.Clear();
        gunOwner=haloOwner=null;
        sourceWeapons=targetWeapons=null;
        gun=originalGun=headNode=haloNode=bodyNode=propNode=piano=null;
        bagRoots=null;
        pieces.Clear();
        defaultHidden.Clear();
    }

    void RestoreTuning()
    {
        foreach(var pair in corrections)if(pair.Key)pair.Value.Restore(pair.Key);
        corrections.Clear();
    }
    void Remember(Transform node)
    {
        if(node)corrections.TryAdd(node,new LocalState(node));
    }

    static void FindJoints(GameObject model,Dictionary<string,Transform> result)
    {
        var skeleton=model.transform.Find("bone_root");
        if(!skeleton)skeleton=model.transform;
        foreach(var bone in skeleton.GetComponentsInChildren<Transform>(true))
            if(!bone.TryGetComponent<Renderer>(out _))result.TryAdd(bone.name,bone);
    }

    void BindTuning()
    {
        if(!Cast || currentRole==null)return;
        FindJoints(Cast,joints);
        if(HeadDonor)
        {
            foreach(var node in ownHead.GetComponentsInChildren<Transform>(true))joints.Remove(node.name);
            foreach(var node in otherHead.GetComponentsInChildren<Transform>(true))
                if(!node.TryGetComponent<Renderer>(out _))joints.TryAdd(node.name,node);
            foreach(var entry in library.actors[head].rest)
            {
                var node=HeadDonor.transform.Find(entry.path);
                if(node && node.IsChildOf(otherHead))resting[node]=entry;
            }
        }
        FindJoints(Origin,driverJoints);
        foreach(var node in joints.Values)idlePose[node]=new LocalState(node);
        foreach(var entry in Actor.rest)
        {
            var node=Cast.transform.Find(entry.path);
            if(node)resting[node]=entry;
        }
        bodyNode=Cast.transform.Find("bone_root")??Cast.transform;
        headNode=RigCast.Find(HeadDonor?HeadDonor:Cast,"Bip001 Head");
        var gunModel=gunOwner?gunOwner:Cast;
        var haloModel=haloOwner?haloOwner:Cast;
        var gunRig=rules[weapon>=0?library.actors[weapon].id:Actor.id];
        var link=UsesExRig?gunRig.grips?.FirstOrDefault(g=>g.bone.EndsWith("/Bip001_Weapon_R",StringComparison.Ordinal)):null;
        link??=gunRig.grips?.FirstOrDefault();
        if(link!=null)gun=gunModel.transform.Find(link.bone);
        if(!gun)gun=RigCast.Find(gunModel,"Bip001_Weapon")??RigCast.Find(gunModel,"Bip001 Weapon");
        originalGun=UsesExRig?RigCast.MainWeapon(driverJoints):
            RigCast.Find(Origin,"Bip001_Weapon")??RigCast.Find(Origin,"Bip001 Weapon");
        if(gunModel!=Origin && !currentRole.hideWeapon)
        {
            sourceWeapons=Origin.GetComponentsInChildren<Renderer>(true)
                .Where(r=>RigCast.IsWeapon(r) && r is SkinnedMeshRenderer).ToArray();
            targetWeapons=gunModel.GetComponentsInChildren<Renderer>(true)
                .Where(r=>RigCast.IsWeapon(r) && !r.forceRenderingOff).ToArray();
        }
        var follow=haloModel.GetComponentInChildren<NativeFollower>(true);
        haloNode=follow?follow.transform:RigCast.Find(haloModel,"HaloRoot");
        propNode=RigCast.Find(Origin,"bone_prop");
        if(Actor.code.Equals("CH0251",StringComparison.OrdinalIgnoreCase))
        {
            piano=RigCast.Find(Cast,"bone_root_piano");
            bagRoots=Cast.GetComponentsInChildren<Transform>(true)
                .Where(b=>b.name=="bone_bag_string_01" || b.name=="bone_pianobag").ToArray();
        }
        if(gun && gunRig.grips!=null)
        {
            foreach(var rule in gunRig.grips)
            {
                var idle=gunModel.transform.Find(rule.hand);
                if(!idle || !joints.TryGetValue(idle.name,out var wrist) || !wrist.parent || !wrist.parent.parent)continue;
                if(!driverJoints.TryGetValue(idle.name,out var sourceHand))continue;
                if(Vector3.Distance(idle.position,gun.position)>.5f)continue;
                var offset=gun.InverseTransformPoint(idle.position);
                if(hands.Any(h=>h.wrist==wrist))continue;
                hands.Add((wrist.parent.parent,wrist.parent,wrist,sourceHand,offset));
                if(rule.side=="right")
                {
                    anchorOffset=idle.InverseTransformPoint(gun.position);
                    anchorRotation=Quaternion.Inverse(idle.rotation)*gun.rotation;
                }
            }
        }
        // At this point forceRenderingOff contains only structural exclusions.
        // Record traversal order before applying either kind of user override.
        void Collect(GameObject owner,int actorId,bool mounted=false)
        {
            var ex=owner.transform.Find("Ex_Root") ?? owner.transform.Find("EX_Root");
            foreach(var r in owner.GetComponentsInChildren<Renderer>(true))
            {
                if(r is ParticleSystemRenderer || r.forceRenderingOff || (owner==HeadDonor && !r.enabled) ||
                    r.name.StartsWith("FX_",StringComparison.OrdinalIgnoreCase) || r.name.Contains("[Timeline]") ||
                    (ex && r.transform.IsChildOf(ex)))continue;
                bool core=mounted || IsCorePart(owner,actorId,r);
                if(owner==Origin && Origin!=Cast && core){r.forceRenderingOff=true;continue;}
                pieces.Add(r);
                if(!core)defaultHidden.Add(r.name);
            }
        }
        Collect(Cast,Actor.id);
        if(HeadDonor)Collect(HeadDonor,currentRole.head);
        if(gunOwner)Collect(gunOwner,currentRole.weapon);
        if(haloOwner)Collect(haloOwner,currentRole.halo);
        if(Origin!=Cast && boundRest==null)Collect(Origin,Source.id);
        if(currentRole.prop!=0)Collect(MountProp(),currentRole.prop,true);
        ApplyPieces();
    }

    bool PieceVisible(string name)=>defaultHidden.Contains(name) ?
        currentRole.shown?.Contains(name)==true : currentRole.hidden?.Contains(name)!=true;

    void ApplyPieces()
    {
        foreach(var r in pieces)if(r)r.forceRenderingOff=!PieceVisible(r.name);
    }

    GameObject MountProp()
    {
        var owner=library.actors[ActorIndex(currentRole.prop)];
        var anchor=root.transform;
        if(!string.IsNullOrEmpty(currentRole.mount) && !joints.TryGetValue(currentRole.mount,out anchor))
        {
            anchor=root.transform;
            Warnings.Add("此角色没有挂点 · "+currentRole.mount);
        }
        propNode=new GameObject("Prop").transform;
        propNode.SetParent(anchor,false);
        var item=Spawn(owner.prefab,propNode);
        var pose=Array.Find(owner.actions,a=>a.id==currentRole.propClip);
        if(pose!=null)pose.animation.SampleAnimation(item,0);
        var ex=item.transform.Find("Ex_Root");
        if(ex)ex.gameObject.SetActive(false);
        foreach(var animator in item.GetComponentsInChildren<Animator>(true))animator.enabled=false;
        var bounds=ShowProp(item,currentRole.meshes,true);
        if(anchor!=root.transform)
        {
            var grip=RigCast.Find(item,currentRole.mount);
            if(grip && bounds.SqrDistance(grip.position)<.025f)
            {
                item.transform.rotation=anchor.rotation*Quaternion.Inverse(grip.rotation)*item.transform.rotation;
                item.transform.position+=anchor.position-grip.position;
            }
            else item.transform.position+=anchor.position-bounds.center;
        }
        return item;
    }

    string ListPieces(int count)
    {
        var list=new DevicePartsList{slots=new DeviceParts[count]};
        for(int i=0;i<count;i++)
        {
            var actor=Cast && currentRole?.seat==i?this:ensemble.FirstOrDefault(a=>a!=battle && a.currentRole?.seat==i && a.Cast);
            if(!actor)list.slots[i]=new DeviceParts{renderers=Array.Empty<string>(),bones=Array.Empty<string>(),drivers=Array.Empty<string>()};
            else list.slots[i]=new DeviceParts{renderers=actor.pieces.Select(r=>r.name).Distinct().ToArray(),
                defaultHidden=actor.defaultHidden.ToArray(),bones=actor.joints.Keys.ToArray(),
                drivers=actor.driverJoints.Keys.ToArray()};
            var role=currentTake.roles[i];
            list.slots[i].mouthCols=role.mouthGrid.x;
            list.slots[i].mouthRows=role.mouthGrid.y;
            list.slots[i].mouth=role.mouth;
        }
        return JsonUtility.ToJson(list);
    }

    static void Bend(Transform shoulder,Transform elbow,Transform hand,Vector3 target)
    {
        var axis=target-shoulder.position;
        float length=axis.magnitude;
        float upper=Vector3.Distance(shoulder.position,elbow.position);
        float forearm=Vector3.Distance(elbow.position,hand.position);
        if(length<=Mathf.Abs(upper-forearm)+.0001f || length>upper+forearm)return;
        axis/=length;
        var pole=Vector3.ProjectOnPlane(elbow.position-shoulder.position,axis);
        if(pole.sqrMagnitude<1e-8f)return;
        float d=(upper*upper-forearm*forearm+length*length)/(2*length);
        Vector3 joint=shoulder.position+axis*d+pole.normalized*Mathf.Sqrt(Mathf.Max(0,upper*upper-d*d));
        Quaternion pose=hand.rotation;
        shoulder.rotation=Quaternion.FromToRotation(elbow.position-shoulder.position,joint-shoulder.position)*shoulder.rotation;
        elbow.rotation=Quaternion.FromToRotation(hand.position-elbow.position,target-elbow.position)*elbow.rotation;
        hand.rotation=pose;
    }

    void AlignHands(DeviceTuning tune)
    {
        bool followShot=mode==StudioMode.EX && slot!=null && (currentRole.weapon==0 || currentRole.weapon==currentRole.source);
        if(sourceWeapons!=null && (sourceWeapons.Length>0 || followShot))
        {
            bool visible=!string.IsNullOrEmpty(tune.anchor) || sourceWeapons.Any(r=>r.enabled && r.gameObject.activeInHierarchy);
            foreach(var r in targetWeapons)
            {
                bool shown=visible;
                if(visible && UsesExRig && currentRole.weapon==currentRole.source && string.IsNullOrEmpty(tune.anchor))
                    foreach(var piece in sourceWeapons)
                        if(piece.name==r.name){shown=piece.enabled && piece.gameObject.activeInHierarchy;break;}
                r.forceRenderingOff=!shown || !PieceVisible(r.name);
            }
            if(!visible)return;
        }
        if(!gun || currentRole.hideWeapon || !gun.gameObject.activeInHierarchy)return;
        if(!string.IsNullOrEmpty(tune.anchor) && joints.TryGetValue(tune.anchor,out var mount))
        {
            Remember(gun);
            var q=anchorRotation;
            if(Quaternion.Dot(q,q)<.01f)q=Quaternion.identity;
            gun.SetPositionAndRotation(mount.TransformPoint(anchorOffset),mount.rotation*q);
            return;
        }
        if(!tune.grip || (Retarget==null && !gunOwner) || !originalGun || !originalGun.gameObject.activeInHierarchy ||
            gun.lossyScale.sqrMagnitude<1e-6f || originalGun.lossyScale.sqrMagnitude<1e-6f)return;
        if(UsesExRig)
        {
            // EXs can switch hands or holster the weapon. Follow the closest animated hand.
            float nearest=.18f;
            foreach(var hand in hands)
            {
                float distance=Vector3.Distance(hand.other.position,originalGun.position);
                if(distance>=nearest)continue;
                nearest=distance;
                Remember(gun);
                gun.position=originalGun.position+(hand.wrist.position-hand.other.position);
            }
            return;
        }
        foreach(var hand in hands)
        {
            if(hand.wrist.name!="Bip001 R Hand" || !hand.other)continue;
            // Keep the recipient's handle in the palm only while the driver is holding it.
            if(Vector3.Distance(hand.other.position,originalGun.position)<.18f)
            {
                Remember(gun);
                gun.position+=hand.wrist.position-gun.TransformPoint(hand.offset);
            }
        }
        foreach(var hand in hands)
        {
            if(!hand.other || Vector3.Distance(hand.other.position,originalGun.position)>.5f)continue;
            var target=gun.TransformPoint(hand.offset);
            if(Vector3.Distance(target,hand.wrist.position)>.25f)continue;
            Remember(hand.upper);Remember(hand.elbow);Remember(hand.wrist);
            Bend(hand.upper,hand.elbow,hand.wrist,target);
        }
    }

    void TuneRig()
    {
        var tune=currentRole?.tune;
        if(!bodyNode || tune==null)return;
        bool moveHead=HeadDonor && (tune.locked || tune.adjustments.Length>0);
        var headPosition=moveHead?ownHead.position:Vector3.zero;
        var headRotation=moveHead?ownHead.rotation:Quaternion.identity;
        if(tune.locked && idlePose.TryGetValue(bodyNode,out var initial))
        {
            Remember(bodyNode);
            bodyNode.localPosition=initial.pos;
        }
        if(tune.arm!=0)
        {
            void Spread(string key,float amount)
            {
                if(!joints.TryGetValue(key,out var arm))return;
                Remember(arm);
                arm.Rotate(0,0,amount,Space.Self);
            }
            Spread("Bip001 L UpperArm",tune.arm);
            Spread("Bip001 R UpperArm",-tune.arm);
        }
        if(bagRoots!=null && (Retarget!=null || (mode==StudioMode.Animation && !tune.showBag) ||
            jointMotion || piano && Mathf.Abs(piano.localScale.x)>.05f))
            foreach(var node in bagRoots)
            {
                Remember(node);
                node.localScale=Vector3.one*.001f;
            }
        AlignHands(tune);
        foreach(var edit in tune.adjustments)
        {
            Transform node=edit.name switch{
                "@head"=>headNode,"@body"=>bodyNode,"@halo"=>haloNode,"@weapon"=>gun,
                "@prop"=>propNode,_=>joints.TryGetValue(edit.name,out var match)?match:null
            };
            if(!node)continue;
            Remember(node);
            if(edit.source=="@idle" && idlePose.TryGetValue(node,out var start))start.Restore(node);
            else if(edit.source=="@rest" && resting.TryGetValue(node,out var rest))
            {
                node.SetLocalPositionAndRotation(rest.t,rest.q);
                node.localScale=rest.s;
            }
            else if(!string.IsNullOrEmpty(edit.source) && driverJoints.TryGetValue(edit.source,out var motion))
                node.localRotation=motion.localRotation;
            var delta=Cast.transform.TransformVector(edit.x,edit.y,edit.z);
            node.position+=delta;
            node.localRotation*=Quaternion.Euler(edit.pitch,edit.yaw,edit.roll);
            node.localScale=edit.muted?Vector3.one*.001f:Vector3.Scale(node.localScale,new Vector3(edit.sx,edit.sy,edit.sz));
        }
        if(moveHead)
        {
            // Carry the neck's change to the head root, preserving edits on the donor's own joints.
            var tr=HeadDonor.transform;
            var turn=ownHead.rotation*Quaternion.Inverse(headRotation);
            tr.SetPositionAndRotation(ownHead.position+turn*(tr.position-headPosition),turn*tr.rotation);
        }
    }

    [Preserve] public void ApplyRigEdit(string message)
    {
        if(!Ready || loading || output!=null)return;
        var role=JsonUtility.FromJson<CastRole>(message);
        void Apply(StudioPlayer actor)
        {
            if(!actor.Cast || actor.currentRole?.seat!=role.seat)return;
            actor.currentRole.tune=role.tune;
            actor.currentRole.hidden=role.hidden;
            actor.currentRole.shown=role.shown;
            if(actor!=this || !battle || !battle.root.activeSelf)actor.ApplyPieces();
        }
        Apply(this);
        foreach(var actor in ensemble)Apply(actor);
        Sample(Now,false);
        UpdateLook(Now);
    }
}
