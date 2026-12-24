using System.Collections.Generic;
using UnityEngine;

// Partial reconstruction of the custom DynamicBone component, evaluated after native animation.
public sealed class DynamicStrand : MonoBehaviour
{
    public Transform Root;
    public float UpdateRate, Damping, Elasticity, Stiffness, Inert, EndLength;
    public AnimationCurve DampingDistrib, ElasticityDistrib, StiffnessDistrib, InertDistrib;
    public Vector3 EndOffset, Gravity, Force;
    public bool LimitAxisY;
    public Transform[] Exclusions;
    sealed class Joint
    {
        public Transform bone;
        public int parent, children;
        public Vector3 previous, position, local, animated;
        public Quaternion orientation;
        public float length, distance, damping, elasticity, stiffness, inertia;
    }
    readonly List<Joint> chain = new List<Joint>();
    Vector3 previousOrigin, localGravity;
    bool posed;
    public float MaxLengthError { get; private set; }
    public int Count => chain.Count;
    public Vector3 Position(int i) => chain[i].position;

    void Append(Transform bone, int parent, Vector3 pos)
    {
        var joint = new Joint { bone = bone, parent = parent, position = pos, previous = pos };
        if (parent >= 0)
        {
            Joint p = chain[parent];
            p.children++;
            joint.length = Vector3.Distance(p.position,pos);
            joint.distance = p.distance + joint.length;
            joint.local = p.bone.InverseTransformPoint(pos);
        }
        int index = chain.Count;
        chain.Add(joint);
        if (!bone) return;
        foreach (Transform child in bone)
            if (Exclusions == null || System.Array.IndexOf(Exclusions,child)<0)
                Append(child,index,child.position);
        if (joint.children==0 && (EndOffset.sqrMagnitude>0 || EndLength>0))
        {
            Vector3 end = EndLength>0 && parent>=0 ? pos+(pos-chain[parent].position)*EndLength : pos+transform.TransformVector(EndOffset);
            Append(null,index,end);
        }
    }

    public void Restore()
    {
        if (!posed) return;
        foreach (var j in chain) if (j.bone)
            j.bone.SetLocalPositionAndRotation(j.animated,j.orientation);
        posed=false;
    }

    static float Factor(float basis, AnimationCurve curve, float t) =>
        Mathf.Clamp01(basis*(curve == null || curve.length==0 ? 1 : curve.Evaluate(t)));

    public void Sample(bool reset)
    {
        if (!Root || !isActiveAndEnabled) return;
        if (reset || chain.Count == 0)
        {
            chain.Clear();
            Append(Root,-1,Root.position);
            float extent = 0;
            foreach(var j in chain) extent = Mathf.Max(extent,j.distance);
            foreach(var j in chain)
            {
                float t = extent>0 ? j.distance/extent : 0;
                j.damping = Factor(Damping,DampingDistrib,t);
                j.elasticity = Factor(Elasticity,ElasticityDistrib,t);
                j.stiffness = Factor(Stiffness,StiffnessDistrib,t);
                j.inertia = Factor(Inert,InertDistrib,t);
            }
            previousOrigin = transform.position;
            localGravity = Root.InverseTransformDirection(Gravity);
            MaxLengthError = 0;
            return;
        }
        foreach (var j in chain) if (j.bone)
        {
            j.animated = j.bone.localPosition;
            j.orientation = j.bone.localRotation;
        }
        posed = true;
        Vector3 motion = transform.position - previousOrigin;
        previousOrigin = transform.position;
        float dt = 1f / (UpdateRate > 0 ? UpdateRate : 60);
        Vector3 down = Gravity.normalized;
        Vector3 gravity = Gravity - down * Mathf.Max(0, Vector3.Dot(Root.TransformDirection(localGravity),down));
        Vector3 acceleration = (gravity + Force) * dt * dt;
        chain[0].position = Root.position;
        for (int i=1;i<chain.Count;i++)
        {
            Joint j = chain[i], parent = chain[j.parent];
            Vector3 inertial = motion*j.inertia;
            Vector3 pos = j.position+(j.position-j.previous)*(1-j.damping)+inertial+acceleration;
            j.previous = j.position+inertial;
            Vector3 delta = parent.bone.TransformVector(j.bone ? j.animated : j.local);
            Vector3 target = parent.position+delta;
            pos = Vector3.Lerp(pos,target,j.elasticity);
            pos = target+Vector3.ClampMagnitude(pos-target,2*j.length*(1-j.stiffness));
            if (LimitAxisY && delta.y<0) pos.y = Mathf.Min(pos.y,parent.position.y);
            Vector3 dir = pos-parent.position;
            j.position = parent.position + (dir.sqrMagnitude > 1e-12f ? dir : delta).normalized*j.length;
            MaxLengthError = Mathf.Max(MaxLengthError,Mathf.Abs(Vector3.Distance(parent.position,j.position)-j.length));
        }
        for (int i=1;i<chain.Count;i++)
        {
            Joint j = chain[i], parent = chain[j.parent];
            if (parent.children==1)
            {
                Vector3 from = parent.bone.TransformVector(j.bone ? j.animated : j.local);
                Vector3 to = j.position-parent.position;
                if (from.sqrMagnitude > 1e-12f && to.sqrMagnitude > 1e-12f)
                    parent.bone.rotation = Quaternion.FromToRotation(from,to)*parent.bone.rotation;
            }
            if (j.bone) j.bone.position = j.position;
        }
    }
}
