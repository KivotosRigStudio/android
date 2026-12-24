using System;
using System.IO;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

public sealed class FrameOutput : IDisposable
{
    readonly RenderTexture target;
    Texture2D pixels;
    public FrameOutput(int width=1920, int height=1080)
    {
        target=new RenderTexture(width,height,24,RenderTextureFormat.ARGB32,RenderTextureReadWrite.sRGB);
        target.Create();
#if !KRS_MOBILE
        pixels=new Texture2D(width,height,TextureFormat.RGB24,false,false);
#endif
    }

#if KRS_MOBILE
    public RenderTexture Target => target;

    public Texture2D Read()
    {
        if(!pixels)pixels=new Texture2D(target.width,target.height,TextureFormat.RGBA32,false,false);
        RenderTexture saved=RenderTexture.active;
#else
    public Texture2D Render(Camera camera)
    {
        RenderTexture saved=RenderTexture.active;
        var request = new UniversalRenderPipeline.SingleCameraRequest {destination=target};
        Rect viewport=camera.rect;
        camera.rect=new Rect(0,0,1,1);
        try { RenderPipeline.SubmitRenderRequest(camera,request); }
        finally { camera.rect=viewport; }
#endif
        RenderTexture.active=target;
        pixels.ReadPixels(new Rect(0,0,target.width,target.height),0,0,false);
#if !KRS_MOBILE
        pixels.Apply(false);
#endif
        RenderTexture.active=saved;
        return pixels;
    }

#if !KRS_MOBILE
    public void Save(Camera cam,string file)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(file));
        File.WriteAllBytes(file,Render(cam).EncodeToPNG());
    }
#endif

    public void Dispose()
    {
        target.Release();
        UnityEngine.Object.Destroy(target);
        UnityEngine.Object.Destroy(pixels);
    }
}
