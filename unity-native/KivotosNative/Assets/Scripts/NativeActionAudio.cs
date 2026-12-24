using System;
using UnityEngine;
using UnityEngine.Audio;

public sealed class NativeActionAudio : ScriptableObject
{
    [Serializable] public class Settings
    {
        public AudioMixerGroup AudioMixerGroup;
        public AudioClip[] AudioClips;
        public int GroupId, Priority;
        public bool Loop, IgnoreInterruptDelay, IgnoreInterruptPlay, IgnoreVelocity;
        public float Volume, Pitch, Delay, StereoPan, SpatialBlend, MinDistance, MaxDistance;
    }
    public Settings AudioData;

    public SoundCue ToCue(float at)
    {
        if(AudioData.AudioClips.Length==0 || !AudioData.AudioClips[0]) return null;
        var clip=AudioData.AudioClips[0];
        return new SoundCue {audio=clip,file=clip.name,kind=name,start=at,delay=AudioData.Delay,pitch=AudioData.Pitch,
            stop=at+AudioData.Delay+clip.length/AudioData.Pitch,volume=AudioData.Volume};
    }
}
