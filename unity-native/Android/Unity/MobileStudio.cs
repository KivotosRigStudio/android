using System;
using System.Linq;
using UnityEngine;
using UnityEngine.Scripting;
using UnityEngine.Timeline;

[Serializable] public class DeviceTake
{
    public string region,mode;
    public DeviceFile[] files;
    public DeviceEntry[] entries;
    public DeviceActor[] actors;
    public ActionClip[] actions;
    public CastRole[] roles;
    public DeviceSlot[] slots;
    public int battle,release;
    public CutinData ex;
    public DeviceStage stage;
    public DeviceGroup group;
    public ImportedModel[] imports;
    public VisualCue[] post;
    public StageShake[] shake;
    public bool playing,loop,dynamics,refresh;
    public float time,speed,master,fxLevel,voiceLevel,bgmLevel;
}
[Serializable] public class StudioInput
{
    public string op;
    public float value,x,y,bgm;
    public bool enabled;
}
public sealed partial class StudioPlayer
{
    AndroidJavaObject host;
    DeviceTake currentTake;
    DeviceBundles bundles=new();
    bool loading,repeat;
    float master=1,fxLevel=1,voiceLevel=1;
    float playbackSpeed=1,lastMessage,distance=2.85f;

    void StartMobile()
    {
        Application.targetFrameRate=60;
        Music=gameObject.AddComponent<NativeAudio>();
        Music.Init(null);
        library=ScriptableObject.CreateInstance<StudioLibrary>();
        playing=false;
        CreateLook();
        Shader.SetGlobalColor("_MxCharLightTone",Color.white);
        Shader.SetGlobalColor("_MxCharShadowTone",new Color(.75f,.75f,.8f));
        Shader.SetGlobalVector("_MxCharLightDir",-keyLight.transform.forward);
        Shader.SetGlobalVector("_MxCharLightData",new Vector4(1,.8f,0,0));
#if UNITY_ANDROID && !UNITY_EDITOR
        using var unity=new AndroidJavaClass("com.unity3d.player.UnityPlayer");
        host=unity.GetStatic<AndroidJavaObject>("currentActivity");
        StartScheduling();
        host.Call("onStudioReady",SystemInfo.graphicsDeviceType.ToString(),SystemInfo.graphicsDeviceName);
#endif
    }

    void StopMobile()
    {
        StopScheduling();
        output?.Dispose();
        ClosePortraits();
        frameBuffer?.Dispose();
        Close();
        bundles.Release();
        host?.Dispose();
        if(library) Destroy(library);
    }

    void Resolve(ActionClip item)
    {
        item.animation=bundles.Get<AnimationClip>(item.id,item.file);
        if(!item.animation) throw new InvalidOperationException("缺少动画 · "+item.file);
        item.duration=Mathf.Max(1f/Fps,item.animation.length);
        float wholeFrames=Mathf.Round(item.duration*Fps)/Fps;
        if(Mathf.Abs(item.duration-wholeFrames)<.00001f)item.duration=wholeFrames;
        item.sounds??=Array.Empty<SoundCue>();
        item.effects??=Array.Empty<MotionEffect>();
        foreach(var sound in item.sounds) sound.audio=bundles.Get<AudioClip>(sound.id);
        foreach(var fx in item.effects) fx.prefab=bundles.Get<GameObject>(fx.id);
        item.sounds=Array.FindAll(item.sounds,c=>c.audio);
        item.effects=Array.FindAll(item.effects,e=>e.prefab);
    }

    [Preserve] public async void OpenTake(string message)
    {
        if(loading)return;
        loading=true;
        Ready=playing=false;
        try
        {
            if(message=="close")
            {
                Close();
                freeCamera=grabbing=false;
                currentTake=null;
                view=0;
                CameraView();
                if(level.isLoaded)await UnloadLevel();
                await Awaitable.NextFrameAsync();
                bundles.Release();
                rules.Clear();
                library.actors=null;
                host.Call("onStudioClosed");
                return;
            }
            var take=JsonUtility.FromJson<DeviceTake>(host.Call<string>("readStudioTake"));
            bool keepPickup=take.release!=0 && take.release==currentTake?.release && ReadyForPickup;
            var placement=keepPickup?root.transform.localPosition:Vector3.zero;
            bool dropped=keepPickup && Action.id==take.release;
            grabbing=false;
            bool keepCamera=freeCamera && take.stage?.root==currentTake?.stage?.root && take.ex?.id==currentTake?.ex?.id &&
                take.group?.root==currentTake?.group?.root && take.group?.kind==currentTake?.group?.kind;
            var previousView=overview.transform.localToWorldMatrix;
            var previousDistance=distance;
            var previousFov=overview.fieldOfView;
            Close();
            freeCamera=keepCamera;
            currentTake=take;
            rules.Clear();
            library.actors=null;
            await Awaitable.NextFrameAsync();
            if(level.isLoaded && (take.stage?.environment!=environment || take.refresh || take.region!=levelRegion))
                await UnloadLevel();
            await bundles.Load(host,take.region,take.files,take.entries,take.refresh);
            foreach(var c in take.actions) Resolve(c);
            library.actors=take.actors.Select(spec=>BuildActor(spec,take.actions)).ToArray();
            bool grouped=!string.IsNullOrEmpty(take.group?.kind);
            mode=take.stage!=null && take.stage.root!=0?StudioMode.Timeline:
                take.ex==null || take.ex.id==0?StudioMode.Animation:StudioMode.EX;
            if(mode==StudioMode.Timeline)await LoadLevel(take.stage,take.region);
            else if(!grouped) Choose(take.roles[0]);
            if(mode==StudioMode.EX)
            {
                Source.cutin=take.ex;
                Source.cutin.timeline=bundles.Get<TimelineAsset>(take.ex.id);
                if(!Source.cutin.timeline) throw new InvalidOperationException("缺少 EX 时间轴");
            }
            view=0;
            keyLight.enabled=true;
            repeat=take.loop;
            playbackSpeed=take.speed;
            dynamics=take.dynamics;
            if(take.imports is {Length:>0})OpenModels(take);
            else if(grouped)OpenGroup(take);
            else
            {
                Open();
                if(mode==StudioMode.Animation && currentRole.flip)
                    root.transform.localScale=new Vector3(-1,1,1);
            }
            if(take.release!=0)
            {
                root.transform.localPosition=placement;
                if(dropped)FormationPose(take.release);
            }
            host.Call("onFormationPose",take.release==0?0:Action.id);
            if(mode==StudioMode.EX || mode==StudioMode.Timeline)
            {
                foreach(var cue in mode==StudioMode.EX?Source.cutin.cues:take.stage.cues)
                {
                    cue.audio=bundles.Get<AudioClip>(cue.id);
                    if(cue.audio) AddSound(cue,-stageOffset);
                }
            }
            Mix(take.master,take.fxLevel,take.voiceLevel,take.bgmLevel);
            CollectLook();
            ApplyLook();
            Seek(take.time);
            if(keepCamera)
            {
                view=3;
                CameraView();
                overview.transform.SetPositionAndRotation(previousView.GetColumn(3),previousView.rotation);
                distance=previousDistance;
                overview.fieldOfView=previousFov;
            }
            await Awaitable.EndOfFrameAsync();
            Ready=true;
            Play(take.playing);
            var pieces=ListPieces(take.roles.Length);
            string label=grouped?take.group.kind+" · "+ensemble.Count:mode==StudioMode.Timeline?take.stage.name:Actor.code+" ← "+Source.code;
            Debug.Log($"Studio opened {label}, {mode} {Duration:F3}s, bones {Retarget?.Count}, head {HeadTriangles}, body {BodyTriangles}, followers {Followers.Length}, strands {Strands.Length}, bundles {bundles.Count}, sounds {actionSounds.Count}");
            host.Call("onStudioOpened",pieces,string.Join(" · ",Warnings.Take(3)),view);
            Progress();
        }
        catch(Exception e)
        {
            Debug.LogException(e);
            Ready=false;
            Close();
            if(level.isLoaded)await UnloadLevel();
            bundles.Release();
            host.Call("onStudioError",e.Message);
        }
        finally { loading=false; }
    }

    bool freeCamera;
    bool grabbing;
    bool ReadyForPickup=>root && Motion!=null && currentTake?.release>0;

    void FormationPose(int clip)
    {
        if(Action.id==clip)return;
        Motion.Dispose();
        foreach(var entry in actionEffects)Destroy(entry.instance);
        actionEffects.Clear();
        action=Array.FindIndex(Source.actions,a=>a.id==clip);
        Motion=new NativeMotion(Origin,Action);
        Duration=Motion.Duration;
        AddEvents(Action,0);
        Rewind();
        host.Call("onFormationPose",clip);
    }

    void Mix(float level,float effects,float voice,float bgm)
    {
        master=level;
        fxLevel=effects;
        voiceLevel=voice;
        foreach(var entry in actionSounds)
            entry.player.volume=entry.cue.volume*master*(entry.cue.kind.Contains("BGM")?bgm:
                entry.cue.kind.Contains("Voice")?voiceLevel:fxLevel);
    }

    [Preserve] public void Transport(string json)
    {
        if(!Ready || output!=null)return;
        var input=JsonUtility.FromJson<StudioInput>(json);
        switch(input.op)
        {
            case "mix":Mix(input.value,input.x,input.y,input.bgm);break;
            case "play":
                if(input.enabled && Now>=Duration) Seek(0);
                Play(input.enabled);
                break;
            case "seek":
                accumulator=0;
                Seek(input.value);
                if(playing)ScheduleActionAudio(true);
                break;
            case "step":
                Play(false);
                Seek(Now+input.value/Fps);
                break;
            case "speed":playbackSpeed=input.value; ScheduleActionAudio(playing);break;
            case "loop":repeat=input.enabled;break;
            case "camera":
                ChangeCamera((int)input.value,(int)input.x);
                break;
            case "grab":
                if(!ReadyForPickup)return;
                var ray=ActiveCamera.ViewportPointToRay(new Vector3(input.x,input.y));
                grabbing=Cast.GetComponentsInChildren<SkinnedMeshRenderer>()
                    .Any(r=>r.enabled && !r.forceRenderingOff && r.bounds.IntersectRay(ray));
                if(grabbing)FormationPose(currentRole.clip);
                break;
            case "drop":
                if(!grabbing)return;
                grabbing=false;
                var place=root.transform.localPosition;
                root.transform.localPosition=new Vector3(place.x,0,place.z);
                FormationPose(currentTake.release);
                break;
            case "lens":
                if(ActiveCamera!=overview)DetachCamera();
                overview.fieldOfView=input.value;
                return;
            case "orbit":
                if(grabbing)
                {
                    var delta=overview.transform.TransformVector(-input.x,-input.y,0)*distance*.0038f;
                    var point=root.transform.localPosition+delta;
                    root.transform.localPosition=new Vector3(Mathf.Clamp(point.x,-1,1),Mathf.Clamp(point.y,0,.8f),Mathf.Clamp(point.z,-1,1));
                    return;
                }
                if(ActiveCamera!=overview)DetachCamera();
                freeCamera=true;
                var center=overview.transform.position+overview.transform.forward*distance;
                overview.transform.RotateAround(center,Vector3.up,-input.x);
                overview.transform.RotateAround(center,overview.transform.right,input.y);
                return;
            case "zoom":
                if(ActiveCamera!=overview)DetachCamera();
                freeCamera=true;
                float dist=Mathf.Clamp(distance/input.value,.18f,150);
                overview.transform.Translate(input.x*distance,input.y*distance,distance-dist);
                distance=dist;
                return;
        }
        Progress();
    }

    void Progress()
    {
        lastMessage=Time.realtimeSinceStartup;
        host.Call("onStudioTime",Now,Duration,playing);
    }
    int screenWidth,screenHeight;
    void UpdateMobile()
    {
        BeginWork();
        if(!recording && (screenWidth!=Screen.width || screenHeight!=Screen.height))
        {
            screenWidth=Screen.width;
            screenHeight=Screen.height;
            if(ActiveCamera)ApplyViewport(ActiveCamera);
        }
        if(!Ready || !playing) return;
        float t=Now+Time.unscaledDeltaTime*playbackSpeed+accumulator;
        accumulator=0;
        if(t>=Duration && !repeat) Play(false);
        if(repeat)t%=Duration;
        // Seek already simulates each crossed 60 Hz tick. Keep the fractional remainder
        // instead of evaluating the entire Timeline again for every display refresh.
        if(playing && playbackSpeed>=1)
        {
            float tick=Mathf.Min(Mathf.Round(t*Fps)/Fps,Duration);
            if(t>=Now)tick=Mathf.Max(tick,Now);
            accumulator=t-tick;
            t=tick;
        }
        Seek(t);
        if(!playing || Time.realtimeSinceStartup-lastMessage>.09f)Progress();
    }
}
