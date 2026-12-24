using System;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Scripting;

[Serializable] public class PortraitRequest
{
    public int id,displayWidth;
    public long size;
    public string region,path,asset;
}

public sealed partial class StudioPlayer
{
    readonly List<PortraitRequest> portraits=new();
    DeviceStream faceStream;
    AssetBundle faceArchive;
    string facePath,faceRegion;
    bool readingPortrait;

    void ClosePortraits()
    {
        if(faceArchive)faceArchive.Unload(true);
        faceStream?.Dispose();
        faceStream=null;
        faceArchive=null;
    }

    void SendPortrait(PortraitRequest item,int width,int height,Unity.Collections.NativeArray<int> pixels)
    {
        var colors=new int[width*height];
        unsafe {fixed(int* dst=colors)CopyArgb(pixels,width,height,dst);}
        host.Call("onStudioPortrait",item.id,item.region,width,height,colors);
    }

    [Preserve] public async void Portrait(string request)
    {
        if(portraits.Count>=32)
        {
            var dropped=portraits[0];
            portraits.RemoveAt(0);
            host.Call("onStudioPortraitUnavailable",dropped.id,dropped.region);
        }
        portraits.Add(JsonUtility.FromJson<PortraitRequest>(request));
        if(readingPortrait)return;
        readingPortrait=true;
        try
        {
            while(portraits.Count>0)
            {
                var item=portraits[^1];
                portraits.RemoveAt(portraits.Count-1);
                try {await ReadPortrait(item);}
                catch(Exception e)
                {
                    ClosePortraits();
                    Debug.LogWarning("Portrait "+item.id+" "+e.Message);
                    host.Call("onStudioPortraitUnavailable",item.id,item.region);
                }
            }
        }
        finally {readingPortrait=false;}
    }

    async Awaitable ReadPortrait(PortraitRequest item)
    {
        if(!faceArchive || facePath!=item.path || faceRegion!=item.region)
        {
            ClosePortraits();
            facePath=item.path;
            faceRegion=item.region;
            faceStream=new DeviceStream(host.Call<int>("openStudioAsset",item.path),item.size);
            var open=AssetBundle.LoadFromStreamAsync(faceStream,0,65536);
            await open;
            faceArchive=open.assetBundle;
        }
        if(!faceArchive)throw new InvalidOperationException(item.path);
        var fetch=faceArchive.LoadAssetAsync<Texture2D>(item.asset);
        await fetch;
        if(fetch.asset is not Texture2D source)throw new InvalidOperationException(item.asset);
        // Prefilter once on the GPU when a small screen would skip source texels.
        int w=source.width>item.displayWidth*2?(source.width+1)/2:source.width;
        int h=Mathf.RoundToInt((float)source.height*w/source.width);
        source.filterMode=FilterMode.Bilinear;
        var frame=RenderTexture.GetTemporary(w,h,0,RenderTextureFormat.ARGB32,RenderTextureReadWrite.sRGB);
        try
        {
            var previous=RenderTexture.active;
            try {Graphics.Blit(source,frame);}
            finally {RenderTexture.active=previous;}
            if(SystemInfo.supportsAsyncGPUReadback)
            {
                var read=await AsyncGPUReadback.RequestAsync(frame,0,TextureFormat.RGBA32);
                if(!read.hasError){SendPortrait(item,w,h,read.GetData<int>());return;}
            }
            var before=RenderTexture.active;
            var image=new Texture2D(w,h,TextureFormat.RGBA32,false);
            try
            {
                RenderTexture.active=frame;
                image.ReadPixels(new Rect(0,0,w,h),0,0,false);
                SendPortrait(item,w,h,image.GetRawTextureData<int>());
            }
            finally {RenderTexture.active=before;Destroy(image);}
        }
        finally
        {
            RenderTexture.ReleaseTemporary(frame);
            Resources.UnloadAsset(source);
        }
    }
}
