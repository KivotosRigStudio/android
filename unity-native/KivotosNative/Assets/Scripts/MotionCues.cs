using System;
using System.Collections.Generic;
using UnityEngine;

public sealed partial class StudioPlayer
{
    readonly List<(AudioSource player,SoundCue cue,float offset)> actionSounds=new List<(AudioSource,SoundCue,float)>();
    readonly List<(GameObject instance,ParticleSystem[] systems,MotionEffect fx,float start)> actionEffects=
        new List<(GameObject,ParticleSystem[],MotionEffect,float)>();

    public IEnumerable<(SoundCue cue,float offset)> AudioCues()
    {
        if(mode==StudioMode.EX)
            foreach(var cue in Source.cutin.cues) yield return (cue,0);
        foreach(var item in actionSounds) yield return (item.cue,item.offset);
    }

    public AudioSource ActionSource => actionSounds.Count>0?actionSounds[0].player:null;

    void AddSound(SoundCue cue,float offset)
    {
        var player=root.AddComponent<AudioSource>();
        player.playOnAwake=false;
        player.outputAudioMixerGroup=NativeAudio.Group(library.mixer,"Fx Arms");
        player.clip=cue.audio;
        player.volume=cue.volume;
        player.pitch=cue.pitch;
        actionSounds.Add((player,cue,offset));
    }

    void AddEvents(ActionClip actionClip,float offset)
    {
        foreach(var cue in actionClip.sounds) AddSound(cue,offset);
        foreach(var ev in actionClip.animation.events)
        {
            if(ev.functionName!="PlayAudio" || !(ev.objectReferenceParameter is NativeActionAudio config)) continue;
            var cue=config.ToCue(ev.time);
            if(cue!=null) AddSound(cue,offset);
        }
        foreach(var fx in actionClip.effects)
        {
            var parent=Cast.transform.Find(fx.parent);
            if(!parent) { Warnings.Add("缺少动作特效挂点 "+fx.parent); continue; }
            var go=Spawn(fx.prefab,parent);
            var systems=go.GetComponentsInChildren<ParticleSystem>(true);
            go.SetActive(false);
            actionEffects.Add((go,systems,fx,offset+fx.time));
        }
    }

    void ScheduleActionAudio(bool run)
    {
        double now=AudioSettings.dspTime;
        foreach(var entry in actionSounds)
        {
            var player=entry.player;
            player.Stop();
            if(!run) continue;
            float local=Now-entry.offset-entry.cue.start-entry.cue.delay;
            if(local>=entry.cue.audio.length/entry.cue.pitch) continue;
            player.time=Mathf.Max(0,local)*entry.cue.pitch;
#if KRS_MOBILE
            player.pitch=entry.cue.pitch*playbackSpeed;
            player.PlayScheduled(now+Math.Max(0,-local)/playbackSpeed);
#else
            player.PlayScheduled(now+Math.Max(0,-local));
#endif
        }
    }

    void SampleActionEffects(float t,float dt,bool reset)
    {
        foreach(var entry in actionEffects)
        {
            var go=entry.instance;
            float elapsed=t-entry.start;
            bool active=elapsed>=-1e-6f && elapsed<entry.fx.timer;
            bool start=reset || !go.activeSelf;
            if(go.activeSelf!=active) go.SetActive(active);
            if(!active) continue;
            Cues.Add($"AniEvt_InstantiateFx {entry.fx.id} {entry.start:R} {elapsed:R} {entry.fx.parent}");
            foreach(var p in entry.systems)
                if(p.gameObject.activeInHierarchy) Simulate(p,Mathf.Max(0,Mathf.Min(dt,elapsed)),start);
        }
    }
}
