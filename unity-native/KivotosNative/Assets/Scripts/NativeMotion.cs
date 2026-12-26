using System;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

public sealed class NativeMotion : IDisposable
{
    readonly PlayableGraph graph;
    readonly AnimationMixerPlayable mixer;
    readonly AnimationClipPlayable first, second;
    readonly ActionClip action, next;
    readonly MouthAtlas[] mouths;
    public const float BlendSeconds=0.24f;
    readonly bool sequential;
    public float BlendStart => sequential?action.duration:Mathf.Max(0,action.duration-BlendSeconds);
    public float Duration => next == null ? action.duration : BlendStart+next.duration;
    public float Weight { get; private set; }

    public NativeMotion(GameObject actor, ActionClip clip, ActionClip transition=null,bool sequential=false)
    {
        this.sequential=sequential;
        action=clip;
        next=transition;
        var animator=actor.GetComponent<Animator>();
        animator.runtimeAnimatorController=null;
        animator.applyRootMotion=false;
        animator.fireEvents=false;
        animator.cullingMode=AnimatorCullingMode.AlwaysAnimate;
        mouths=actor.GetComponents<MouthAtlas>();
        graph=PlayableGraph.Create("Kivotos "+clip.animation.name);
        graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
        mixer=AnimationMixerPlayable.Create(graph,next==null?1:2);
        first=Input(clip,0);
        if (next!=null) second=Input(next,1);
        var output=AnimationPlayableOutput.Create(graph,"Pose",animator);
        output.SetSourcePlayable(mixer);
        graph.Play();
    }

    AnimationClipPlayable Input(ActionClip input, int slot)
    {
        var p=AnimationClipPlayable.Create(graph,input.animation);
        p.SetApplyFootIK(false);
        p.SetApplyPlayableIK(false);
        p.SetSpeed(0);
        graph.Connect(p,0,mixer,slot);
        return p;
    }

    public static void Face(MouthAtlas[] receivers,AnimationClip clip,float time)
    {
        if(receivers.Length>0)Face(receivers,clip.events,time);
    }

    public static void Face(MouthAtlas[] receivers,AnimationEvent[] events,float time)
    {
        foreach(var e in events)
        {
            if (e.time>time+1e-5f) break;
            if(e.functionName is "AniEvt_DisableChildRenderer" or "AniEvt_EnableChildRenderer")
            {
                receivers[0].SetFaceMesh(e.intParameter,e.functionName=="AniEvt_EnableChildRenderer");
                continue;
            }
            foreach (var mouth in receivers)
            {
                if (e.functionName=="SetMouthTile") mouth.SetMouthTile(e.intParameter);
                if (e.functionName=="SetHorizontallyFlippedMouthTile") mouth.SetHorizontallyFlippedMouthTile(e.intParameter);
                if (e.functionName=="SetMouthTileToDefault") mouth.SetMouthTileToDefault();
            }
        }
    }

    public void Sample(float time)
    {
        Weight=next==null?0:sequential?(time>=BlendStart?1:0):Mathf.Clamp01((time-BlendStart)/BlendSeconds);
        float t=action.loop?Mathf.Repeat(time,action.duration):Mathf.Min(time,action.duration);
        first.SetTime(t);
        mixer.SetInputWeight(0,1-Weight);
        float after=Mathf.Max(0,time-BlendStart);
        if (next!=null)
        {
            second.SetTime(after);
            mixer.SetInputWeight(1,Weight);
        }
        graph.Evaluate(0);
        SampleFace(mouths,time);
    }

    public void SampleFace(MouthAtlas[] receivers,float time)
    {
        if (Weight<0.5f)
            Face(receivers,action.animation,action.loop?Mathf.Repeat(time,action.duration):Mathf.Min(time,action.duration));
        else Face(receivers,next.animation,Mathf.Max(0,time-BlendStart));
    }

    public void Dispose()
    {
        if (graph.IsValid()) graph.Destroy();
    }
}
