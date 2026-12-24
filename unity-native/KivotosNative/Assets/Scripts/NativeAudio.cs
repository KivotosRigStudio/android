using System;
using System.Linq;
using UnityEngine;
using UnityEngine.Audio;

public sealed class NativeAudio : MonoBehaviour
{
    readonly AudioSource[] deck=new AudioSource[2];
    public Song Song { get; private set; }
    public AudioSource Current => deck[current];
    public AudioSource Other => deck[1-current];
    public double Started { get; private set; }
    public double Ends { get; private set; }
    public double NextStart => Ends-Song.transition;
    public float From => Mathf.Max(0,Song.loop_start-Song.transition+1f/60);
    public int Handoffs { get; private set; }
    public float Level { get; private set; }=1;
    int current;

    public static AudioMixerGroup Group(AudioMixer mixer,string name) =>
        mixer ? mixer.FindMatchingGroups(name).First(g=>g.name==name) : null;

    public void Init(AudioMixer mixer)
    {
        var group=Group(mixer,"Music");
        for(int i=0;i<2;i++)
        {
            var a=gameObject.AddComponent<AudioSource>();
            a.playOnAwake=false;
            a.outputAudioMixerGroup=group;
            deck[i]=a;
        }
    }

    public void Stop()
    {
        foreach(var a in deck) if(a) a.Stop();
        Song=null;
    }

    public void StartSong(Song song,float seconds=0)
    {
        Stop();
        if(song==null) return;
        Song=song;
        Handoffs=current=0;
        if(song.audio.loadState==AudioDataLoadState.Unloaded) song.audio.LoadAudioData();
        foreach(var a in deck)
        {
            a.clip=song.audio;
            a.loop=true;
        }
        Started=AudioSettings.dspTime+1.0/60;
        Current.time=seconds;
        Current.volume=song.volume*Level;
        Current.PlayScheduled(Started);
        if(!song.manual) return;
        Ends=Started+song.loop_end-seconds;
        Schedule();
    }

    void Schedule()
    {
        Current.SetScheduledEndTime(Ends);
        Other.time=From;
        Other.volume=0;
        Other.PlayScheduled(NextStart);
    }

    public void SetLevel(float gain)
    {
        Level=gain;
        Update();
    }

    void Update()
    {
        if(Song==null || AudioListener.pause) return;
        float volume=Song.volume*Level;
        if(!Song.manual)
        {
            Current.volume=volume;
            return;
        }
        double now=AudioSettings.dspTime;
        if(now>=Ends)
        {
            current=1-current;
            Handoffs++;
            Ends=NextStart+Song.loop_end-From+Song.offset_seconds;
            Schedule();
        }
        float blend=Mathf.Clamp01((float)(now-NextStart)/Song.transition);
        Current.volume=(1-blend)*volume;
        Other.volume=blend*volume;
    }
}
