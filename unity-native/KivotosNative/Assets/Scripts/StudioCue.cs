using System;
using UnityEngine;
using UnityEngine.Playables;

// Unsupported MX playables still expose the real graph's local time, weight and activation.
public sealed class StudioCue : PlayableAsset
{
    public string originalType;
    public static event Action<string, string, double, float, bool> Observed;
    public override Playable CreatePlayable(PlayableGraph graph, GameObject owner)
    {
        var p = ScriptPlayable<Signal>.Create(graph);
        p.GetBehaviour().source = this;
        return p;
    }

    public sealed class Signal : PlayableBehaviour
    {
        public StudioCue source;
        public override void PrepareFrame(Playable playable, FrameData info) =>
            Observed?.Invoke(source.originalType, source.name, playable.GetTime(), info.effectiveWeight, info.effectivePlayState == PlayState.Playing);
        public override void OnBehaviourPause(Playable playable, FrameData info) =>
            Observed?.Invoke(source.originalType, source.name, playable.GetTime(), 0f, false);
    }
}
