using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.Scripting;

[Serializable] public class VisualSettings
{
    public int fps=60,quality=1,background=-1;
    public float resolution=1,brightness,saturation,contrast,light=1,bloom=.12f,edge=.85f,lens=29,fade;
    public bool shadows=true,particles=true,post=true,shake=true,aa=true,depth=true,lights=true,scene=true;
    public bool grid;
}

[Serializable] public class VisualParameter
{
    public string name;
    public Vector4 vector;
    public float value;
    public float[] curve;

    public float At(float t)
    {
        if(curve==null || curve.Length<4)return value;
        if(t<=curve[0])return curve[1];
        for(int i=4;i<curve.Length;i+=4)
        {
            if(t>curve[i])continue;
            float dt=curve[i]-curve[i-4];
            if(dt<=0)return curve[i+1];
            float u=(t-curve[i-4])/dt,a=1-u;
            return (1+2*u)*a*a*curve[i-3]+u*a*a*dt*curve[i-1]
                +(1+2*a)*u*u*curve[i+1]-a*u*u*dt*curve[i+2];
        }
        return curve[^3];
    }
}

[Serializable] public class VisualCue
{
    public string kind;
    public float start,duration,offset,rate,weight,fadeIn,fadeOut;
    public float[] envelope;
    public VisualParameter[] parameters;
    public float Weight(float t)
    {
        if(t<start || t>=start+duration)return 0;
        float w=weight;
        if(envelope is {Length:>=2})
        {
            w=envelope[1];
            for(int i=2;i<envelope.Length;i+=2)
            {
                w=Mathf.Lerp(envelope[i-1],envelope[i+1],Mathf.InverseLerp(envelope[i-2],envelope[i],t));
                if(t<=envelope[i])break;
            }
        }
        if(fadeIn>0)w*=Mathf.Clamp01((t-start)/fadeIn);
        if(fadeOut>0)w*=Mathf.Clamp01((start+duration-t)/fadeOut);
        return Mathf.Clamp01(w);
    }
    public float Get(string key,float t,float fallback=0)
    {
        foreach(var param in parameters)if(param.name==key)return param.At(t);
        return fallback;
    }
    public Vector4 Vec(string key,Vector4 fallback)
    {
        foreach(var param in parameters)if(param.name==key)return param.vector;
        return fallback;
    }
}

[Serializable] public class StageShake
{
    public float start,length,period;
    public Vector3 position,rotation;
}

public sealed partial class StudioPlayer
{
    public StudioEffects screenEffects;
    public RenderObjects outline;
    public static readonly Color DefaultBackground=new Color32(0xe8,0xec,0xf2,255);
    VisualSettings look=new();
    UniversalRenderPipelineAsset pipeline;
    Camera offsetLens;
    Vector3 basePosition;
    Quaternion baseRotation;
    Transform tracker;
    Vector3 trackingPoint;
    readonly List<(ParticleSystemRenderer draw,bool hidden)> particleRenderers=new();
    readonly List<(ParticleSystem system,int count)> particleLimits=new();
    readonly List<(Renderer draw,bool hidden)> scenery=new();
    readonly List<(Light source,int mask)> lighting=new();
    static readonly Vector4 middle=new(.5f,.5f,0,0);

    void CreateLook()
    {
        pipeline=(UniversalRenderPipelineAsset)GraphicsSettings.currentRenderPipeline;
        ApplyLook();
    }

    void RemoveShake()
    {
        if(offsetLens)offsetLens.transform.SetPositionAndRotation(basePosition,baseRotation);
        offsetLens=null;
    }

    void ClearLook()
    {
        RemoveShake();
        tracker=null;
        foreach(var (draw,hidden) in particleRenderers)if(draw)draw.forceRenderingOff=hidden;
        foreach(var (system,count) in particleLimits)if(system){var main=system.main;main.maxParticles=count;}
        foreach(var (draw,hidden) in scenery)if(draw)draw.forceRenderingOff=hidden;
        foreach(var (source,mask) in lighting)if(source)source.cullingMask=mask;
        scenery.Clear();
        lighting.Clear();
        particleRenderers.Clear();
        particleLimits.Clear();
        if(screenEffects)screenEffects.SetActive(false);
    }

    void CollectLook()
    {
        var roots=StageRoots(gameObject);
        if(level.isLoaded)roots=roots.Concat(level.GetRootGameObjects());
        foreach(var obj in roots)
        {
            foreach(var lamp in obj.GetComponentsInChildren<Light>(true))
                if(lamp!=keyLight)lighting.Add((lamp,lamp.cullingMask));
            if(mode==StudioMode.Timeline)
            {
                foreach(var draw in obj.GetComponentsInChildren<MeshRenderer>(true))
                {
                    var animator=draw.GetComponentInParent<Animator>(true);
                    if(RigCast.IsActorPart(draw) || animator && animator.transform.Find("bone_root"))continue;
                    scenery.Add((draw,draw.forceRenderingOff));
                }
            }
            foreach(var draw in obj.GetComponentsInChildren<ParticleSystemRenderer>(true))
                particleRenderers.Add((draw,draw.forceRenderingOff));
            foreach(var system in obj.GetComponentsInChildren<ParticleSystem>(true))
                if(system.main.maxParticles>240)particleLimits.Add((system,system.main.maxParticles));
        }
    }

    [Preserve] public void SetLook(string json)
    {
        if(output!=null)return;
        look=JsonUtility.FromJson<VisualSettings>(json);
        ApplyLook();
        if(Ready && !loading)UpdateLook(Now);
    }

    void ApplyLook()
    {
        pipeline.renderScale=look.quality==0 ? Mathf.Min(look.resolution,1280f/Mathf.Max(Screen.width,Screen.height)) : look.resolution;
        pipeline.shadowDistance=look.shadows?(look.quality==0?15:look.quality==1?48:75):0;
        keyLight.shadows=look.shadows?(look.quality==0?LightShadows.Hard:LightShadows.Soft):LightShadows.None;
        keyLight.intensity=look.lights?look.light:0;
        foreach(var (source,mask) in lighting)if(source)source.cullingMask=look.lights?mask:0;
        foreach(var (draw,hidden) in scenery)if(draw)draw.forceRenderingOff=hidden || !look.scene;
        Shader.SetGlobalFloat("_StudioShadowStrength",look.shadows?.24f:0);
        Shader.SetGlobalFloat("_InkWidth",look.edge);
        outline.SetActive(look.edge>0);
        foreach(var (draw,hidden) in particleRenderers)if(draw)draw.forceRenderingOff=hidden || !look.particles;
        foreach(var (system,count) in particleLimits)
            if(system)
            {
                var main=system.main;
                main.maxParticles=look.quality==0?Mathf.Max(240,count/2):count;
            }
        if(ActiveCamera)ConfigureCamera();
    }

    Rect previewRect=new(0,0,1,1);

    [Preserve] public void SetViewport(string json)
    {
        var v=JsonUtility.FromJson<Vector4>(json);
        previewRect=new Rect(v.x,v.y,v.z,v.w);
        if(ActiveCamera && !recording)ApplyViewport(ActiveCamera);
    }

    void ApplyViewport(Camera cam)
    {
        cam.rect=previewRect;
        cam.aspect=cam.pixelWidth/(float)Mathf.Max(1,cam.pixelHeight);
    }

    void ConfigureCamera()
    {
        ApplyViewport(ActiveCamera);
        var data=ActiveCamera.GetUniversalAdditionalCameraData();
        data.renderType=CameraRenderType.Base;
        data.renderShadows=look.shadows;
        data.renderPostProcessing=false;
        // Game effects can sample the opaque scene and depth. Plain actors only use depth testing.
        bool sceneFx=mode==StudioMode.EX || mode==StudioMode.Timeline || mode==StudioMode.Stage ||
            currentTake?.group?.kind=="cafe" || look.particles && (particleRenderers.Count>0 || actionEffects.Count>0);
        data.requiresColorTexture=sceneFx;
        data.requiresDepthTexture=sceneFx;
        data.antialiasing=AntialiasingMode.None;
        ActiveCamera.cullingMask|=1<<24;
        if(ActiveCamera==overview)
        {
            if(!freeCamera)overview.fieldOfView=look.lens;
            int rgb=look.background;
            overview.backgroundColor=rgb<0?DefaultBackground:
                ((Color)new Color32((byte)(rgb>>16),(byte)(rgb>>8),(byte)rgb,255)).linear;
        }
    }

    void DetachCamera()
    {
        if(ActiveCamera!=overview)
        {
            var source=ActiveCamera;
            source.enabled=false;
            ActiveCamera=overview;
            overview.enabled=true;
            overview.transform.SetPositionAndRotation(source.transform.position,source.transform.rotation);
            overview.fieldOfView=source.fieldOfView;
            overview.nearClipPlane=.01f;
            overview.farClipPlane=Mathf.Max(source.farClipPlane,500);
            overview.cullingMask=source.cullingMask;
            overview.clearFlags=source.clearFlags;
            distance=3.82f;
            var target=CameraTarget();
            if(target)distance=Mathf.Clamp(Vector3.Distance(source.transform.position,target.position),.3f,100);
        }
        freeCamera=true;
        view=3;
        ConfigureCamera();
    }

    Transform CameraTarget(int seat=0)
    {
        var actor=ensemble.FirstOrDefault(a=>a.currentRole?.seat==seat && a.Cast && a.Cast.activeInHierarchy)?.Cast;
        if(!actor && currentTake?.slots!=null && seat<currentTake.slots.Length && currentTake.slots[seat].targets is {Length:>0} names)
        {
            var original=StageRoots(Subject).SelectMany(g=>g.GetComponentsInChildren<Transform>())
                .FirstOrDefault(t=>names.Contains(t.name.Replace(" [Timeline]","")) && t.Find("bone_root"));
            if(original)actor=original.gameObject;
        }
        if(!actor)actor=Cast;
        if(!actor)actor=ensemble.FirstOrDefault(a=>a.Cast && a.Cast.activeInHierarchy)?.Cast;
        if(!actor && Subject)actor=Subject;
        if(!actor)return null;
        return RigCast.Find(actor,"Bip001 Pelvis")??RigCast.Find(actor,"Bip001")??actor.transform;
    }

    void ChangeCamera(int choice,int seat)
    {
        RemoveShake();
        tracker=null;
        if(choice==3 || choice==4)
        {
            DetachCamera();
            if(choice==4)
            {
                tracker=CameraTarget(seat);
                if(tracker)
                {
                    trackingPoint=tracker.position;
                    overview.transform.position=trackingPoint-overview.transform.forward*distance;
                }
            }
        }
        else
        {
            freeCamera=false;
            view=choice;
            CameraView();
        }
        UpdateLook(Now);
    }

    void UpdateLook(float time)
    {
        if(!ActiveCamera)return;
        RemoveShake();
        if(tracker && ActiveCamera==overview)
        {
            overview.transform.position+=tracker.position-trackingPoint;
            trackingPoint=tracker.position;
        }
        var mainCam=ActiveCamera==performanceCamera;
        var ex=currentTake!=null && mode==StudioMode.EX && (!battle || !battle.root.activeSelf);
        if(ex && mainCam && look.shake && currentTake.shake!=null)
        {
            foreach(var cue in currentTake.shake)
            {
                float t=time-cue.start;
                if(t<0 || t>cue.length || cue.length<=0)continue;
                offsetLens=ActiveCamera;
                var tr=offsetLens.transform;
                basePosition=tr.position;
                baseRotation=tr.rotation;
                float u=t/(cue.period>0?cue.period:.05f);
                Vector3 pulse=new Vector3(Mathf.Sin(u*4.1f),Mathf.Sin(u*5.3f),Mathf.Sin(u*6.1f))*(1-t/cue.length);
                tr.Translate(Vector3.Scale(pulse,cue.position));
                tr.Rotate(Vector3.Scale(pulse,cue.rotation));
            }
        }
        float glow=look.bloom,sat=look.saturation,exp=look.brightness,contrast=look.contrast;
        float aberration=0,hue=0;
        Color filter=Color.white;
        Vector4 blur=middle,signal=Vector4.zero,threshold=new Vector4(0,.5f,0,look.fade);
        Color low=Color.black,high=Color.white;
        Vector4 optics=new(0,0,0,1),focus=Vector4.zero,soft=Vector4.zero;
        Vector4 glass=middle,ring=middle;
        Color rim=Color.black,glowColor=Color.white,shade=Color.gray,light=Color.gray;
        float glowThreshold=.96f,spread=.55f,noise=0,balance=0;
        float shadows=look.quality==0?15:look.quality==1?48:75;
        Shader.SetGlobalFloat("_StudioTime",time+stageOffset);
        if((ex || mode==StudioMode.Timeline) && look.post && currentTake.post!=null)
        foreach(var cue in currentTake.post)
        {
            float w=cue.Weight(time+stageOffset);
            if(w<=0)continue;
            float u=((time+stageOffset-cue.start)*cue.rate+cue.offset)/cue.duration;
            float intensity=cue.Get("intensity",u);
            switch(cue.kind)
            {
                case "bloom":
                    glow+=intensity*w;
                    glowThreshold=cue.Get("threshold",u,.96f);
                    spread=cue.Get("scatter",u,.55f);
                    glowColor=cue.Vec("tint",Color.white);
                    break;
                case "color":
                    exp+=cue.Get("postExposure",u)*w;
                    sat+=cue.Get("saturation",u)*w;
                    contrast+=cue.Get("contrast",u)*w;
                    hue+=cue.Get("hueShift",u)*w;
                    filter*=Color.Lerp(Color.white,cue.Vec("colorFilter",Color.white),w);
                    break;
                case "dof":
                    if(!look.depth || !mainCam || look.quality==0)break;
                    float focal=cue.Get("focusDistance",u,3);
                    focus.x=cue.Get("gaussianStart",u,focal);
                    focus.y=cue.Get("gaussianEnd",u,focal+3);
                    focus.z=cue.Get("gaussianMaxRadius",u,1)*w*(look.quality==2?7:4);
                    if(cue.Get("mode",u)==2)
                    {
                        focus.w=focal;
                        focus.z*=Mathf.Clamp(cue.Get("focalLength",u,50)/Mathf.Max(10,10*cue.Get("aperture",u,5.6f)),.4f,2);
                    }
                    break;
                case "chromatic":aberration+=intensity*w;break;
                case "distortion":
                    optics.x=intensity*w;
                    optics.y=cue.Get("xMultiplier",u,1);
                    optics.z=cue.Get("yMultiplier",u,1);
                    optics.w=cue.Get("scale",u,1);
                    glass=cue.Vec("center",middle);
                    break;
                case "mxVignette":
                case "vignette":
                    ring=cue.Vec("center",middle);
                    rim=cue.Vec("color",Color.black);
                    ring.z=intensity*w;
                    ring.w=cue.Get("smoothness",u,.35f);
                    break;
                case "motion":
                    if(!mainCam || look.quality==0)break;
                    soft.y=intensity*w;
                    soft.z=cue.Get("clamp",u,.05f);
                    break;
                case "grain":noise=intensity*w;break;
                case "panini":
                    optics.x+=cue.Get("distance",u)*w*.24f;
                    optics.y=1;
                    break;
                case "shadow":shadows=Mathf.Lerp(shadows,cue.Get("ShadowDistance",u,shadows),w);break;
                case "split":
                    shade=Color.Lerp(Color.gray,cue.Vec("shadows",Color.gray),w);
                    light=Color.Lerp(Color.gray,cue.Vec("highlights",Color.gray),w);
                    balance=cue.Get("balance",u)*.01f;
                    break;
                case "ranges":
                    exp+=cue.Vec("shadows",new Vector4(1,1,1,0)).w*w;
                    break;
                case "curves":
                    exp+=(cue.Get("master",.5f,.5f)-.5f)*w*2;
                    break;
                case "mxBlur":
                    blur=cue.Vec("center",middle);
                    blur.z=Mathf.Clamp(cue.Get("blurPower",u),0,200)*w*.0014f;
                    blur.w=cue.Get("startline",u);
                    break;
                case "mxChromatic":signal.w=intensity*w;break;
                case "mxGlitch":
                    signal.x=cue.Get("displacement",u,1)*cue.Get("amount",u,.1f)*w;
                    signal.y=cue.Get("activeRatio",u,1);
                    signal.z=cue.Get("noiseSpeed",u,12);
                    break;
                case "mxThreshold":
                    threshold.x=w;
                    threshold.y=intensity;
                    low=cue.Vec("colorB",Color.black);
                    high=cue.Vec("colorA",Color.white);
                    break;
                case "mxInverse":threshold.z=cue.Get("use",u)*w;break;
            }
        }
        glow=look.post?glow:0;
        signal.w+=aberration*.014f;
        bool grid=look.grid && output==null && ActiveCamera==overview;
        bool extra=grid || look.aa || look.post || exp!=0 || contrast!=0 || sat!=0 || threshold.w!=0;
        screenEffects.SetActive(extra);
        if(extra)
        {
            screenEffects.needsDepth=grid || focus.z>0;
            var material=screenEffects.passMaterial;
            material.SetFloat("_StudioGrid",grid?1:0);
            material.SetVector("_StudioBlur",blur);
            material.SetVector("_StudioSignal",signal);
            material.SetVector("_StudioLevels",threshold);
            material.SetColor("_StudioLow",low);
            material.SetColor("_StudioHigh",high);
            material.SetColor("_StudioFilter",filter);
            material.SetVector("_StudioGrade",new Vector4(Mathf.Pow(2,exp),1+contrast*.01f,1+sat*.01f,hue*Mathf.Deg2Rad));
            material.SetVector("_StudioGlow",new Vector4(glow,glowThreshold,spread,noise));
            material.SetColor("_StudioGlowColor",glowColor);
            material.SetVector("_StudioFocus",focus);
            material.SetVector("_StudioOptics",optics);
            material.SetVector("_StudioGlass",glass);
            material.SetVector("_StudioRing",ring);
            material.SetColor("_StudioRim",rim);
            material.SetColor("_StudioShadows",shade);
            material.SetColor("_StudioHighlights",light);
            soft.x=look.aa?1:0;
            soft.w=balance;
            material.SetVector("_StudioSoft",soft);
        }
        pipeline.shadowDistance=look.shadows?shadows:0;
    }
}
