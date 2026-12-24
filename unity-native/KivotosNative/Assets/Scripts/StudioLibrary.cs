using System;
using UnityEngine;
using UnityEngine.Audio;
using UnityEngine.Timeline;

[Serializable] public class ActionClip
{
    public int id, bindings, curves, events;
    public string label, file;
    public float duration, rate;
    public bool loop, legacy;
    public AnimationClip animation;
    public SoundCue[] sounds;
    public MotionEffect[] effects;
}

[Serializable] public class MotionEffect
{
    public int ordinal,id;
    public string parent,file;
    public float time,timer;
    public GameObject prefab;
}

[Serializable] public class SceneBinding
{
    public int track, ordinal;
    public string name, kind, path;
}

[Serializable] public class SoundCue
{
    public int id, clip;
    public string file, kind, slot;
    public float start, stop, volume, pitch, delay;
    public AudioClip audio;
}

[Serializable] public class CutinData
{
    public int id, director, camera, partner, partnerClip;
    public string label, key, file, directorPath, cameraPath, partnerTimeline;
    public float partnerStart,partnerEnd;
    public JointPose[] partnerRest;
    public double duration;
    public SceneBinding[] bindings;
    public SoundCue[] cues;
    public TimelineAsset timeline;
    public TimelineAsset soundtrack;
}

[Serializable] public class JointPose
{
    public string path;
    public Vector3 t,s;
    public Quaternion q;
}

[Serializable] public class Performer
{
    public int id, nodes, skins, avatar;
    public JointPose[] rest;
    public string code, label, zh, file;
    public ActionClip[] actions;
    public CutinData cutin;
    public GameObject prefab;
    public ActionClip Find(string name) => Array.Find(actions, a => a.label == name);
}

[Serializable] public class Sequence
{
    public int id, timeline, director, camera;
    public string file, label, cameraPath;
    public double duration;
    public GameObject prefab;
}

[Serializable] public class EffectSample
{
    public int id;
    public string label, file;
    public GameObject prefab;
}

[Serializable] public class Song
{
    public int id;
    public string name, file;
    public float volume, loop_start, loop_end, transition, offset_seconds, duration;
    public bool manual;
    public AudioClip audio;
}

public sealed class StudioLibrary : ScriptableObject
{
    public Performer[] actors;
    public Sequence[] shows;
    public EffectSample[] effects;
    public EffectSample train;
    public Song[] music;
    public string stage;
    public AudioMixer mixer;
}
