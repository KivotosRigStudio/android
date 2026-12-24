using System;
using UnityEngine;
using UnityEngine.Scripting;

[Serializable] public class PictureRequest
{
    public int width,height,color;
    public float time,widthFraction,heightFraction,offsetX,offsetY;
    public bool matte,audio,direct;
}

public sealed partial class StudioPlayer
{
    FrameOutput output;
    AndroidJavaObject frameBuffer;
    int exportTexture;
    float previewScale;
    bool resumePreview;
    float returnTime;

    bool recording,finishCapture;

    [Preserve] public async void CaptureFrame(string request)
    {
        recording=true;
        try
        {
            if(!Ready) throw new InvalidOperationException("请先打开演出");
            var shot=JsonUtility.FromJson<PictureRequest>(request);
            if(output==null)
            {
                resumePreview=playing;
                returnTime=Now;
                Play(false);
                previewScale=pipeline.renderScale;
                pipeline.renderScale=1;
                output=new FrameOutput(shot.width,shot.height);
                if(shot.direct)exportTexture=output.Target.GetNativeTexturePtr().ToInt32();
                else frameBuffer=host.Call<AndroidJavaObject>("studioBuffer");
                if(shot.audio)CollectSounds();
            }
            else if(shot.direct) GL.IssuePluginEvent(renderCallback,-1);
            Seek(shot.time);
            Camera cam=ActiveCamera;
            Color background=cam.backgroundColor;
            var clear=cam.clearFlags;
            var target=cam.targetTexture;
            try
            {
                cam.targetTexture=output.Target;
                cam.rect=new Rect(0,0,1,1);
                // The editor's stage can be smaller than the window. Frame the uncut output first.
                cam.aspect=(float)shot.width/shot.height;
                cam.ResetProjectionMatrix();
                var projection=cam.projectionMatrix;
                var crop=Matrix4x4.identity;
                crop.m00=1/shot.widthFraction;
                crop.m11=1/shot.heightFraction;
                crop.m03=-2*shot.offsetX*crop.m00;
                crop.m13=2*shot.offsetY*crop.m11;
                cam.projectionMatrix=crop*projection;
                if(shot.matte)
                {
                    int rgb=shot.color;
                    cam.clearFlags=CameraClearFlags.SolidColor;
                    cam.backgroundColor=new Color32((byte)(rgb>>16),(byte)(rgb>>8),(byte)rgb,(byte)(rgb>>24));
                }
                // Let Timeline activation and skinned meshes finish before reading the camera.
                await Awaitable.EndOfFrameAsync();
                if(!finishCapture)
                {
                    if(shot.direct)
                    {
                        if(exportTexture==0) throw new InvalidOperationException("无法获取渲染纹理");
                        GL.IssuePluginEvent(renderCallback,exportTexture);
                    }
                    else CopyFrame(shot);
                }
            }
            finally
            {
                cam.targetTexture=target;
                cam.ResetProjectionMatrix();
                ApplyViewport(cam);
                cam.backgroundColor=background;
                cam.clearFlags=clear;
            }
            if(!shot.direct && !finishCapture)host.Call("onStudioFrame","");
        }
        catch(Exception e)
        {
            Debug.LogException(e);
            host.Call("onStudioFrame",e.Message);
        }
        finally
        {
            recording=false;
            if(finishCapture)EndCapture("");
        }
    }

    unsafe void CopyFrame(PictureRequest shot)
    {
        var data=output.Read().GetRawTextureData<int>();
        int* dst=(int*)AndroidJNI.GetDirectBufferAddress(frameBuffer.GetRawObject());
        CopyArgb(data,shot.width,shot.height,dst);
    }

    // Unity pixels are bottom-up RGBA. Android Bitmap consumes top-down ARGB.
    static unsafe void CopyArgb(Unity.Collections.NativeArray<int> data,int width,int height,int* dst)
    {
        for(int y=height-1;y>=0;y--)
        for(int i=y*width,end=i+width;i<end;i++)
        {
            int c=data[i];
            *dst++=(c&unchecked((int)0xff00ff00)) | ((c>>16)&255) | ((c&255)<<16);
        }
    }

    void CollectSounds()
    {
        foreach(var entry in actionSounds)
        {
            var audio=entry.player.clip;
            if(!audio || entry.player.volume<=0)continue;
            var samples=new float[audio.samples*audio.channels];
            if(!audio.GetData(samples,0))throw new InvalidOperationException("音频无法离线读取 · "+audio.name);
            var cue=entry.cue;
            host.Call("onStudioSound",samples,audio.channels,audio.frequency,
                entry.offset+cue.start+cue.delay,entry.player.volume,cue.pitch);
        }
    }

    [Preserve] public void EndCapture(string message)
    {
        finishCapture=recording;
        if(recording)return;
        if(output==null)return;
        if(exportTexture!=0)GL.IssuePluginEvent(renderCallback,-1);
        exportTexture=0;
        pipeline.renderScale=previewScale;
        output.Dispose();
        output=null;
        frameBuffer?.Dispose();
        frameBuffer=null;
        Seek(returnTime);
        if(ActiveCamera)ApplyViewport(ActiveCamera);
        Play(resumePreview);
        Progress();
    }
}
