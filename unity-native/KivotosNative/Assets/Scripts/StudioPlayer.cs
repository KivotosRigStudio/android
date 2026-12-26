using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Playables;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.SceneManagement;
using UnityEngine.Timeline;

public enum StudioMode { Character, Animation, Particle, Material, Timeline, Stage, EX }

public sealed partial class StudioPlayer : MonoBehaviour
{
    public StudioLibrary library;
    public StudioMode mode;
    public Camera overview;
    public Light keyLight;
    public GameObject editPreview;
    public int model, source, action, effect=3, sequence, view;
    public int head=-1, weapon=-1, halo=-1, transition=-1, partner=-1;
    static (int actor,int head,int weapon,int halo,bool dynamicBones)? selected;
    static int selectedHeight=1080;
    public int[] seats={7,8,9,10};
    public bool dynamics=true, playing=true;
    public float Now { get; private set; }
    public float Duration { get; private set; }
    public bool Ready { get; private set; }
    public GameObject Subject { get; private set; }
    public GameObject Cast { get; private set; }
    public GameObject Origin { get; private set; }
    public PlayableDirector Director { get; private set; }
    public PlayableDirector Soundtrack { get; private set; }
    public NativeAudio Music { get; private set; }
    public IReadOnlyList<AudioSource> Tracks => audioTracks;
    public Camera ActiveCamera { get; private set; }
    public TrainRoofDay Day { get; private set; }
    public ParticleSystem[] Emitters { get; private set; }
    public DynamicStrand[] Strands { get; private set; }
    public NativeFollower[] Followers { get; private set; }
    public NativeMotion Motion { get; private set; }
    public RigCast Retarget { get; private set; }
    public GameObject HeadDonor { get; private set; }
    public GameObject Partner { get; private set; }
    RigCast partnerMotion;
    PlayableDirector partnerDirector;
    AnimationClip partnerClip;
    MouthAtlas[] partnerFaces;
    public int HeadTriangles { get; private set; }
    public int BodyTriangles { get; private set; }
    public int BoundSeats { get; private set; }
    public int FaceOverride=-1;
    public readonly List<GameObject> Squad = new List<GameObject>();
    public readonly List<string> Warnings = new List<string>();
    public readonly List<string> Cues = new List<string>();
    public bool Testing;
    GameObject root;
    Camera performanceCamera;
    readonly List<Mesh> parts=new List<Mesh>();
    readonly List<RigCast> gear=new List<RigCast>();
    readonly List<AudioSource> audioTracks=new List<AudioSource>();
    readonly List<(AnimationPlayableAsset asset, AnimationClip clip, AnimationPlayableAsset.LoopMode loop)> seatClips=new List<(AnimationPlayableAsset, AnimationClip, AnimationPlayableAsset.LoopMode)>();
    Transform ownHead,otherHead;
    MouthAtlas[] mouths;
    AnimatedTint[] tints;
    float accumulator;
    int frame;
    public const int Fps=60;
    public Performer Actor => library.actors[model];
    public Performer Source => library.actors[source];
    public ActionClip Action => Source.actions[action];
    public Sequence Show => library.shows[sequence];
    public EffectSample Effect => library.effects[effect];

    IEnumerator Start()
    {
#if KRS_MOBILE
        StartMobile();
        yield break;
#else
        if(editPreview) editPreview.SetActive(false);
        Testing=StudioCheck.Running;
        playing=!Testing;
        if(!Testing && selected.HasValue)
        {
            var take=selected.Value;
            model=source=take.actor;head=take.head;weapon=take.weapon;halo=take.halo;
            dynamics=take.dynamicBones;
        }
        if(!Testing) Resolution=selectedHeight;
        Application.targetFrameRate=Testing?-1:Fps;
        Music=gameObject.AddComponent<NativeAudio>();
        Music.Init(library.mixer);
        bool trainStage=mode==StudioMode.Timeline || mode==StudioMode.Stage;
        if (GraphicsSettings.currentRenderPipeline is UniversalRenderPipelineAsset pipeline) pipeline.shadowDistance=trainStage?100:75;
        if (trainStage)
        {
            yield return SceneManager.LoadSceneAsync("TrainRoof",LoadSceneMode.Additive);
            SceneManager.SetActiveScene(SceneManager.GetSceneByName("TrainRoof"));
            Day=FindFirstObjectByType<TrainRoofDay>();
            Day.Apply();
            keyLight.enabled=false;
        }
        Open();
        Ready=true;
#endif
    }

    void OnEnable() => StudioCue.Observed+=RecordCue;
    void OnDisable() => StudioCue.Observed-=RecordCue;
    void RecordCue(string kind,string label,double local,float weight,bool active)
    {
        if(active && weight>0) Cues.Add($"{kind}/{label} {local:R} x {weight:R}");
    }

    void Close()
    {
#if KRS_MOBILE
        if(!secondary)ClearLook();
        ClearTuning();
        CloseSeats();
        CloseStage();
        CloseGroup();
        CloseModels();
        ReleaseMaterials();
#endif
        Motion?.Dispose();
        Motion=null;
        if(Director) Director.Stop();
        if(Soundtrack) Soundtrack.Stop();
        foreach(var a in audioTracks) if(a) a.Stop();
        audioTracks.Clear();
        actionEffects.Clear();
        actionSounds.Clear();
        foreach(var item in seatClips) if (item.asset) { item.asset.clip=item.clip; item.asset.loop=item.loop; }
        seatClips.Clear();
        if (root) {root.SetActive(false); Destroy(root);}
        foreach(var m in parts) Destroy(m);
        parts.Clear(); gear.Clear(); Squad.Clear(); Warnings.Clear(); Cues.Clear();
        Director=Soundtrack=null;
        partnerMotion=Retarget=null;
        partnerDirector=null; partnerClip=null;partnerFaces=null;
        Origin=Subject=Cast=HeadDonor=Partner=null;
        HeadTriangles=BodyTriangles=BoundSeats=0;
        performanceCamera=null;
    }

    void OnDestroy()
    {
#if KRS_MOBILE
        if(secondary)return;
        StopMobile();
#else
        ReleasePreview();
        Close();
#endif
        AudioListener.pause=false;
        if ((mode==StudioMode.Timeline || mode==StudioMode.Stage) && GraphicsSettings.currentRenderPipeline is UniversalRenderPipelineAsset p) p.shadowDistance=75;
    }

    public static string SceneName(StudioMode m) => m+"Test";
#if !KRS_MOBILE
    public void ChangeScene(StudioMode m)
    {
        if(Cast) selected=(model,head,weapon,halo,dynamics);
        selectedHeight=Resolution;
        SceneManager.LoadScene(SceneName(m));
    }
#endif

    public void Open()
    {
        Close();
        root=new GameObject("Sample");
        root.SetActive(false);
        root.transform.SetParent(transform,false);
        overview.enabled=true;
        switch(mode)
        {
            case StudioMode.Timeline:
#if KRS_MOBILE
                PrepareStage();
#else
                PrepareSequence();
#endif
                break;
            case StudioMode.Stage:
                Duration=10;
                Subject=Day.gameObject;
                break;
            case StudioMode.Particle:
                Subject=Spawn(Effect.prefab,root.transform);
                Duration=Mathf.Max(1,Subject.GetComponentsInChildren<ParticleSystem>(true).Max(p=>p.main.duration+p.main.startDelay.constantMax));
                break;
            case StudioMode.EX:
                PrepareEX();
                break;
            default:
                Origin=SpawnActor(Source,root.transform,false);
                Subject=Origin;
                PrepareCast();
                break;
        }
        root.SetActive(true);
#if KRS_MOBILE
        if(mode==StudioMode.Animation && Source.actions.Length==0)Duration=4;
        else
#endif
        if (mode==StudioMode.Character || mode==StudioMode.Animation || mode==StudioMode.Material)
        {
#if KRS_MOBILE
            Motion=new NativeMotion(Origin,Action,transition<0?null:Source.actions[transition],jointMotion);
#else
            Motion=new NativeMotion(Origin,Action,transition<0?null:Source.actions[transition]);
#endif
            Duration=Motion.Duration;
            AddEvents(Action,0);
            if(transition>=0) AddEvents(Source.actions[transition],Motion.BlendStart);
        }
        foreach(var p in root.GetComponentsInChildren<ParticleSystem>(true))
        {
            p.Stop(false,ParticleSystemStopBehavior.StopEmittingAndClear);
            if (p.useAutoRandomSeed && mode!=StudioMode.Timeline && mode!=StudioMode.EX)
            {
                p.useAutoRandomSeed=false; p.randomSeed=175479435;
            }
        }
        if (Director)
        {
            Director.timeUpdateMode=DirectorUpdateMode.Manual;
            Director.extrapolationMode=DirectorWrapMode.Hold;
#if KRS_MOBILE
            Director.RebuildGraph();
#endif
            Director.Play();
#if KRS_MOBILE
            if(mode==StudioMode.EX)PrepareGuests(currentTake);
#endif
            if(mode==StudioMode.EX && Source.cutin.partner!=0 && partner>=0) PreparePartner();
        }
#if KRS_MOBILE
        if(mode==StudioMode.Timeline)BindStage();
#endif
        Emitters=Subject.GetComponentsInChildren<ParticleSystem>(true);
        if(Day)
        {
            Emitters=Day.gameObject.scene.GetRootGameObjects().SelectMany(o=>o.GetComponentsInChildren<ParticleSystem>(true)).ToArray();
            uint seed=175479435;
            foreach(var p in Emitters)
            {
                p.Stop(false,ParticleSystemStopBehavior.StopEmittingAndClear);
                if(p.useAutoRandomSeed) {p.useAutoRandomSeed=false; p.randomSeed=seed++;}
            }
        }
        CollectRig();
#if KRS_MOBILE
        if(mode==StudioMode.EX && Cast)BindFaceTracks(Director,Origin,mouths);
        if(!secondary)
#endif
        CameraView();
        accumulator=0;
        Rewind();
    }

    void CollectRig()
    {
        Followers=root.GetComponentsInChildren<NativeFollower>(true);
        Strands=root.GetComponentsInChildren<DynamicStrand>(true);
        mouths=(Cast?Cast.GetComponents<MouthAtlas>():Array.Empty<MouthAtlas>())
            .Concat(HeadDonor?HeadDonor.GetComponents<MouthAtlas>():Array.Empty<MouthAtlas>()).ToArray();
        tints=root.GetComponentsInChildren<AnimatedTint>(true);
    }

    GameObject Spawn(GameObject prefab,Transform parent)
    {
        var go=Instantiate(prefab,parent,false);
        go.name=prefab.name;
#if KRS_MOBILE
        MapMaterials(go);
#endif
        foreach(var cam in go.GetComponentsInChildren<Camera>(true)) cam.enabled=false;
        foreach(var listener in go.GetComponentsInChildren<AudioListener>(true)) listener.enabled=false;
        foreach(var a in go.GetComponentsInChildren<Animator>(true))
        {
            a.fireEvents=false;
            a.cullingMode=AnimatorCullingMode.AlwaysAnimate;
        }
        foreach(var r in go.GetComponentsInChildren<SkinnedMeshRenderer>(true))
            r.updateWhenOffscreen=true;
        foreach(var d in go.GetComponentsInChildren<PlayableDirector>(true)) d.playOnAwake=false;
        go.SetActive(true);
        return go;
    }

    GameObject SpawnActor(Performer performer,Transform parent,bool cutin)
    {
        var actor=Spawn(performer.prefab,parent);
#if KRS_MOBILE
        RestoreActor(actor,performer);
#endif
        var exRoot=actor.transform.Find(performer.cutin.directorPath);
        if(exRoot && exRoot!=actor.transform) exRoot.gameObject.SetActive(cutin);
        var animator=actor.GetComponent<Animator>();
        if(animator) animator.runtimeAnimatorController=null;
        return actor;
    }

    void PrepareCast()
    {
        Cast=Origin;
#if KRS_MOBILE
        if(mode==StudioMode.EX && (model!=source || boundRest!=null || head>=0 || weapon>=0 || halo>=0))
            driverBodies=Origin.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Where(r=>r.transform.parent==Origin.transform && FullCostume(r)).ToArray();
        if(model!=source || boundRest!=null)
#else
        if(model!=source)
#endif
        {
            Cast=SpawnActor(Actor,root.transform,false);
#if KRS_MOBILE
            Retarget=new RigCast(Origin,boundRest??Source.rest,Cast,Actor,
                boundRest!=null && (!localDriver || lockPlacement),UsesExRig);
#else
            Retarget=new RigCast(Origin,Source.rest,Cast,Actor);
#endif
            RigCast.HideSource(Origin);
        }
        if(head>=0 && head!=model)
        {
            HeadDonor=SpawnActor(library.actors[head],root.transform,false);
            HeadDonor.name+=" [Head]";
            BindAttachment(HeadDonor,head,true);
#if KRS_MOBILE
            ReadSkins(Cast,Actor);
            ReadSkins(HeadDonor,library.actors[head]);
#endif
            BodyTriangles=RigCast.Partition(Cast,false,parts);
            HeadTriangles=RigCast.Partition(HeadDonor,true,parts);
            ownHead=RigCast.Find(Cast,"Bip001 Head");
            otherHead=RigCast.Find(HeadDonor,"Bip001 Head");
            foreach(var r in HeadDonor.GetComponentsInChildren<Renderer>(true))
                if (!(r is SkinnedMeshRenderer)) r.enabled=false;
        }
        if(weapon>=0 && weapon!=model) Attach(weapon,true);
        if(halo>=0 && halo!=model) Attach(halo,false);
#if KRS_MOBILE
        PartsVisibility();
        BindTuning();
#endif
    }

    void BindAttachment(GameObject donor,int index,bool followSource)
    {
#if KRS_MOBILE
        // The replacement body may lack a mouth bone or use different weapon sockets.
        if(UsesExRig)
        {
            gear.Add(followSource
                ?new RigCast(Origin,boundRest??Source.rest,donor,library.actors[index],boundRest!=null,true)
                :new RigCast(Cast,Actor.rest,donor,library.actors[index],exSpace:true));
            return;
        }
#endif
        gear.Add(new RigCast(Cast,Actor.rest,donor,library.actors[index]));
    }

    void Attach(int index,bool gun)
    {
        var donor=SpawnActor(library.actors[index],root.transform,false);
        donor.name+=gun?" [Weapon]":" [Halo]";
#if KRS_MOBILE
        if(gun)gunOwner=donor;else haloOwner=donor;
#endif
        BindAttachment(donor,index,gun);
        foreach(var r in donor.GetComponentsInChildren<Renderer>(true))
            r.forceRenderingOff=gun?!RigCast.IsWeapon(r):!RigCast.IsHalo(r);
        foreach(var r in Cast.GetComponentsInChildren<Renderer>(true))
            if(gun?RigCast.IsWeapon(r):RigCast.IsHalo(r)) r.forceRenderingOff=true;
    }

    void PrepareEX()
    {
        keyLight.enabled=false;
        var ex=Source.cutin;
        Origin=SpawnActor(Source,root.transform,true);
        Subject=Origin;
#if KRS_MOBILE
        // Some EXs spawn the lead inside one or more Control clips. The outer battle rig never moves.
        if(!currentTake.slots[0].targets.Contains(Origin.name))
        {
            RigCast.HideSource(Origin);
            foreach(var skin in Origin.GetComponentsInChildren<SkinnedMeshRenderer>(true))
                if(skin.transform.parent==Origin.transform)skin.forceRenderingOff=true;
        }
        else
#endif
        PrepareCast();
        var host=Origin.transform.Find(ex.directorPath);
#if KRS_MOBILE
        if(!host) throw new InvalidOperationException("缺少 EX 导演节点 · "+ex.directorPath);
        Director=host.GetComponent<PlayableDirector>()??host.gameObject.AddComponent<PlayableDirector>();
#else
        Director=host.GetComponent<PlayableDirector>();
#endif
        Director.playableAsset=ex.timeline;
        Duration=(float)ex.duration;
        var tracks=ex.timeline.GetOutputTracks().ToArray();
#if KRS_MOBILE
        int nextTrack=0,omitted=0;
#endif
        foreach(var b in ex.bindings)
        {
            var node=b.path==""?Origin.transform:Origin.transform.Find(b.path);
            int index=b.ordinal;
#if KRS_MOBILE
            // Unity omits unavailable custom tracks. Preserve authored order for repeated track names.
            bool Matches(TrackAsset t)=>t.name==b.name && t.GetType().Name==b.kind;
            index-=omitted;
            if(index>=tracks.Length || !Matches(tracks[index]))
                index=Array.FindIndex(tracks,nextTrack,Matches);
            if(index>=0)
            {
                nextTrack=index+1;
                omitted=b.ordinal-index;
            }
#endif
            if (!node || index<0 || index>=tracks.Length || tracks[index].name!=b.name)
            {
                Warnings.Add($"Track {b.name} target {b.path}");
                continue;
            }
            var track=tracks[index];
            UnityEngine.Object target=b.kind=="AnimationTrack"?(UnityEngine.Object)node.GetComponent<Animator>():node.gameObject;
            if(!target) Warnings.Add("No target: "+b.name);
#if KRS_MOBILE
            if(target is Animator animator && animator.runtimeAnimatorController && animator.GetComponentInChildren<Camera>(true))
                animator.runtimeAnimatorController=null;
#endif
            Director.SetGenericBinding(track,target);
        }
#if KRS_MOBILE
        BindRiders(tracks);
        EnableBoundTracks(Director);
        if(!string.IsNullOrEmpty(ex.cameraPath))
            performanceCamera=Origin.transform.Find(ex.cameraPath)?.GetComponent<Camera>();
#else
        performanceCamera=Origin.transform.Find(ex.cameraPath).GetComponent<Camera>();
#endif
        foreach(var r in root.GetComponentsInChildren<Renderer>(true))
            if(r is SkinnedMeshRenderer || RigCast.IsHalo(r)) r.gameObject.layer=24;
        if(ex.soundtrack)
        {
            Soundtrack=root.AddComponent<PlayableDirector>();
            Soundtrack.playOnAwake=false;
            Soundtrack.playableAsset=ex.soundtrack;
            Soundtrack.timeUpdateMode=DirectorUpdateMode.DSPClock;
            int i=0;
            foreach(var track in ex.soundtrack.GetOutputTracks())
            {
                var audio=root.AddComponent<AudioSource>();
                audio.playOnAwake=false;
                var cue=ex.cues[i++];
                audio.volume=cue.volume;
                audio.outputAudioMixerGroup=NativeAudio.Group(library.mixer,
                    cue.kind.Contains("Voice")?"Voice Cutin":cue.kind.Contains("BGM")?"EX Skill Cutin Music":"Fx Timeline");
                Soundtrack.SetGenericBinding(track,audio);
                audioTracks.Add(audio);
            }
        }
    }

    void PreparePartner()
    {
        var role=Source.cutin;
        partnerDirector=Origin.GetComponentsInChildren<PlayableDirector>(true)
            .Single(d=>d.playableAsset && d.playableAsset.name==role.partnerTimeline);
        var actor=library.actors[partner];
        Partner=SpawnActor(actor,root.transform,false);
        Partner.name+=" [Partner]";
        foreach(var child in Partner.GetComponentsInChildren<Transform>(true)) child.gameObject.layer=24;
        partnerMotion=new RigCast(partnerDirector.gameObject,role.partnerRest,Partner,actor);
        RigCast.HideSource(partnerDirector.gameObject);
        partnerClip=Source.actions.Single(a=>a.id==role.partnerClip).animation;
        partnerFaces=Partner.GetComponents<MouthAtlas>();
    }

    void PrepareSequence()
    {
        Subject=Spawn(Show.prefab,root.transform);
        Director=Subject.GetComponent<PlayableDirector>();
        Duration=(float)Show.duration;
        // A bound background Animator also carries its own automatic idle controller.
        foreach(var output in Director.playableAsset.outputs)
            if(Director.GetGenericBinding(output.sourceObject) is Animator bound)
                bound.runtimeAnimatorController=null;
        performanceCamera=Subject.transform.Find(Show.cameraPath).GetComponent<Camera>();
        var child=Subject.GetComponentsInChildren<PlayableDirector>(true).FirstOrDefault(d=>d.name.EndsWith("_Squad"));
        if(!child || !(child.playableAsset is TimelineAsset squad)) return;
        string[] slots={"Main First","Main Second","Main Third","Main Fourth"};
        foreach(var t in squad.GetOutputTracks().OfType<AnimationTrack>().Where(t=>t.name.StartsWith("Seat ")))
        {
            int seat=int.Parse(t.name.Substring(5))-1;
            var parent=RigCast.Find(child.gameObject,slots[seat]);
            var person=library.actors[seats[seat]];
            var actor=SpawnActor(person,parent,false);
            actor.transform.SetLocalPositionAndRotation(Vector3.zero,Quaternion.identity);
            foreach(var b in actor.GetComponentsInChildren<Transform>(true)) b.gameObject.layer=24;
            Squad.Add(actor);
            foreach(var c in t.GetClips())
            {
                if (!(c.asset is AnimationPlayableAsset asset)) continue;
                var clip=person.Find(c.displayName);
                if (clip==null) {Warnings.Add(person.label+" missing "+c.displayName);continue;}
                seatClips.Add((asset,asset.clip,asset.loop));
                asset.clip=clip.animation;
                asset.loop=AnimationPlayableAsset.LoopMode.UseSourceAsset;
            }
            child.SetGenericBinding(t,actor.GetComponent<Animator>());
            BoundSeats++;
        }
    }

    public void CameraView()
    {
        if(performanceCamera) performanceCamera.enabled=false;
        if(Day) Day.stageCamera.enabled=false;
        ActiveCamera=overview;
        overview.enabled=true;
        overview.clearFlags=Day?CameraClearFlags.Skybox:CameraClearFlags.SolidColor;
        overview.backgroundColor=new Color(0.17f,0.21f,0.27f);
        overview.fieldOfView=29;
        overview.cullingMask=-1;
        overview.nearClipPlane=0.01f;
        overview.farClipPlane=500;
        var additional=overview.GetUniversalAdditionalCameraData();
        additional.requiresDepthTexture=true;
        additional.renderPostProcessing=false;
        if(view==0 && performanceCamera
#if KRS_MOBILE
            && (!battle || !battle.root.activeSelf)
#endif
        )
        {
            overview.enabled=false;
            ActiveCamera=performanceCamera;
            ActiveCamera.enabled=true;
            var data=ActiveCamera.GetUniversalAdditionalCameraData();
            data.SetRenderer(-1);
            data.requiresDepthTexture=true;
        }
        else if(Day)
        {
            overview.cullingMask=Day.stageCamera.cullingMask;
            overview.fieldOfView=32;
            overview.nearClipPlane=2.6f;
            overview.farClipPlane=150;
            Vector3 center=new Vector3(-4,0,14);
            if (mode==StudioMode.Timeline)
                center=Subject.transform.Find("Event_Root").position+new Vector3(4,0,Now*4);
            overview.transform.position=center+(view==1 ? new Vector3(6,10,-20) : new Vector3(19,13,-12));
            overview.transform.LookAt(center);
            if (view==2 && mode==StudioMode.Stage)
            {
                overview.enabled=false;
                ActiveCamera=Day.stageCamera;
                ActiveCamera.enabled=true;
                var data=ActiveCamera.GetUniversalAdditionalCameraData();
                data.SetRenderer(-1);
                data.requiresDepthTexture=true;
            }
        }
        else if(mode==StudioMode.Particle)
        {
            Vector3 focus=effect switch
            {
                1=>new Vector3(6,-1,54), 2=>new Vector3(0,2,33), 3=>new Vector3(6,0,58),
                4=>new Vector3(5.9f,2.6f,60), 9=>new Vector3(5,-1,44),
                8=>new Vector3(0,1,-2), _=>Vector3.zero
            };
            float distance=effect switch {0=>.1f,1=>16,2=>5,3=>18,4=>3,5=>.1f,6=>12,7=>.1f,8=>7,9=>18,_=>7};
            if(view==1) distance*=.6f;
            if(view==2) distance*=2.3f;
            overview.transform.position=focus+new Vector3(0,0,-distance);
            overview.transform.LookAt(focus);
            overview.fieldOfView=(effect==0||effect==5||effect==7)?15:38;
        }
        else
        {
#if KRS_MOBILE
            Vector3 center=view==1?new Vector3(0,.76f,0):new Vector3(0,.56f,0);
            distance=view==1?1.66f:3.82f;
            if(sceneDistance>0)
            {
                center=sceneFocus;
                distance=sceneDistance*(view==1?.6f:1);
            }
            var angle=view==2?new Vector3(.7f,.24f,.7f):new Vector3(0,sceneDistance>0?.19f:.055f,1);
            if(view==0 && currentTake?.group?.kind=="cafe")angle=new Vector3(-1,.47f,.36f);
            if(view==0 && currentTake?.group?.kind=="joint" && ensemble.Count==2)
            {
                var line=ensemble[0].transform.position-ensemble[1].transform.position;
                if(Mathf.Abs(line.z)>.18f)angle=new Vector3(-Mathf.Sign(line.x)*line.z,.16f,Mathf.Abs(line.x)+.04f);
            }
            overview.transform.position=center+angle.normalized*distance;
#else
            Vector3 center=view==1?new Vector3(0,.705f,0):new Vector3(0,.555f,0);
            overview.transform.position=center+(view==1?new Vector3(0,.025f,1.66f):view==2?new Vector3(1.99f,.43f,1.99f):new Vector3(0,.2f,2.85f));
#endif
            overview.transform.LookAt(center);
        }
#if KRS_MOBILE
        ActiveCamera.ResetAspect();
        ConfigureCamera();
#else
        ActiveCamera.aspect=16f/9;
        SetPreview();
#endif
    }

    public void Play(bool running)
    {
        playing=running;
#if KRS_MOBILE
        accumulator=0;
#endif
#if !KRS_MOBILE
        AudioListener.pause=!running;
#endif
        ScheduleActionAudio(running);
        if (!Soundtrack) return;
        if (!running) Soundtrack.Pause();
        else
        {
            Soundtrack.time=Now;
            Soundtrack.Play();
        }
    }

    void Rewind()
    {
        frame=0;
        foreach(var m in mouths) m.ResetPose();
        if(Partner) foreach(var m in partnerFaces) m.ResetPose();
        Sample(0,true);
        if((Soundtrack || actionSounds.Count>0) && playing && !Testing) Play(true);
    }

    public void Seek(double time)
    {
#if KRS_MOBILE
        if(!secondary)RemoveShake();
#endif
        float t=Mathf.Clamp((float)time,0,Duration);
        if(t<Now || (t==0 && Now>0)) Rewind();
        int target=(int)Math.Floor(t*Fps+0.0001);
#if KRS_MOBILE
        if(localModels.Count>0)frame=target;
#endif
        while(frame<target)
        {
            ++frame;
            Sample(frame/(double)Fps,false);
        }
        if (Mathf.Abs(t-Now)>0.00001f) Sample(t,false);
        if(Soundtrack && !playing) Soundtrack.time=t;
#if KRS_MOBILE
        if(!secondary)UpdateLook(t);
#endif
    }

    public static void Simulate(ParticleSystem ps,float delta,bool restart)
    {
        if (restart) ps.Simulate(0,false,true,false);
        float step=Time.maximumDeltaTime;
        while(delta>step) { ps.Simulate(step,false,false,false); delta-=step; }
        if (delta>0) ps.Simulate(delta,false,false,false);
    }

    void Sample(double timestamp,bool reset)
    {
        float t=(float)timestamp;
        float dt=reset?0:t-Now;
        Now=t;
#if KRS_MOBILE
        if(SampleBattle(t,reset))return;
        RestoreTuning();
        foreach(var model in localModels)model.Sample(host,t);
#endif
        Shader.SetGlobalFloat("_StudioTime",t);
        Cues.Clear();
        foreach(var strand in Strands) strand.Restore();
        if(Day) Day.Sample(t);
        Motion?.Sample(t);
        if (Director)
        {
#if KRS_MOBILE
            Director.time=timestamp+stageOffset;
#else
            Director.time=timestamp;
#endif
            Director.Evaluate();
            foreach(var tint in tints) tint.Apply();
#if !KRS_MOBILE
            if(mode==StudioMode.EX)
            {
                var track=Source.cutin.bindings.FirstOrDefault(b=>b.kind=="AnimationTrack" && b.path=="");
                if(track!=null)
                {
                    var timeline=Source.cutin.timeline.GetOutputTracks().ElementAt(track.ordinal);
                    foreach(var c in timeline.GetClips())
                        if(t>=c.start && t<c.end && c.asset is AnimationPlayableAsset asset && asset.clip)
                            NativeMotion.Face(mouths,asset.clip,(float)c.ToLocalTime(t));
                }
            }
#endif
        }
        if(mode==StudioMode.Particle || Day)
            foreach(var ps in Emitters) if(ps.gameObject.activeInHierarchy) Simulate(ps,dt,reset);
        if(Partner)
        {
            bool on=partnerDirector.gameObject.activeInHierarchy && t>=Source.cutin.partnerStart && t<Source.cutin.partnerEnd;
            if(Partner.activeSelf!=on) Partner.SetActive(on);
            if(on)
            {
                partnerMotion.Apply();
                NativeMotion.Face(partnerFaces,partnerClip,(float)partnerDirector.time);
            }
        }
#if KRS_MOBILE
        if(mode==StudioMode.Timeline)SampleStage(t+stageOffset,dt,reset);
        if(furnitureFx!=null)foreach(var p in furnitureFx)if(p.gameObject.activeInHierarchy)Simulate(p,dt,reset);
        SampleSeats(t,reset);
#endif
        Retarget?.Apply();
        foreach(var transfer in gear) transfer.Apply();
        if(HeadDonor)
        {
            var tr=HeadDonor.transform;
            tr.rotation=ownHead.rotation*Quaternion.Inverse(otherHead.rotation)*tr.rotation;
            tr.position+=ownHead.position-otherHead.position;
        }
        if(Motion!=null && (Retarget!=null || HeadDonor))
            Motion.SampleFace(mouths,t);
#if KRS_MOBILE
        foreach(var m in mouths)m.FollowFace();
#endif
        if(FaceOverride>=0) foreach(var m in mouths) m.SetMouthTile(FaceOverride);
        if(dynamics) foreach(var strand in Strands) strand.Sample(reset);
        foreach(var follower in Followers) follower.Sample(reset);
#if KRS_MOBILE
        TuneRig();
#endif
        SampleActionEffects(t,dt,reset);
    }

    void Update()
    {
#if KRS_MOBILE
        UpdateMobile();
#else
        if (!Ready || Testing || !playing) return;
        accumulator+=Time.unscaledDeltaTime;
        int steps=Mathf.FloorToInt(accumulator*Fps);
        if(steps<1) return;
        accumulator-=steps/(float)Fps;
        float target=(frame+steps)/(float)Fps;
        if (target>=Duration)
        {
            if(Soundtrack) Soundtrack.Stop();
            target%=Duration;
            Rewind();
        }
        Seek(target);
#endif
    }
}
