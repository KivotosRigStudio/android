using UnityEngine;

// Serialized FxFollower fields. Advance once per presentation tick, including replays after a seek.
public sealed class NativeFollower : MonoBehaviour
{
    public Transform FollowTarget;
    public Vector3 TargetRelativePosition, ClampMinOffset, ClampMaxOffset, LocalForward;
    public Quaternion TargetRelativeRotation, InitialRotation;
    public float FollowPositionPower, FollowRotationPower;
    public bool FixYRotation;
    Vector3 previous;
    Quaternion rotation;

    public void Sample(bool reset)
    {
        Transform t = FollowTarget;
        if (!t || !isActiveAndEnabled) return;
        Vector3 v = reset ? TargetRelativePosition :
            Vector3.Lerp(t.InverseTransformPoint(previous), TargetRelativePosition, FollowPositionPower);
        v = Vector3.Min(Vector3.Max(v, ClampMinOffset), ClampMaxOffset);
        previous = t.TransformPoint(v);
        Quaternion to = t.rotation * TargetRelativeRotation;
        rotation = reset ? to : Quaternion.Lerp(rotation, to, FollowRotationPower);
        transform.SetPositionAndRotation(previous, rotation);
        if (FixYRotation)
        {
            Vector3 flat = Vector3.ProjectOnPlane(transform.TransformVector(LocalForward), Vector3.up);
            if (flat.sqrMagnitude > 0) transform.rotation = rotation = Quaternion.LookRotation(flat) * InitialRotation;
        }
    }
}
