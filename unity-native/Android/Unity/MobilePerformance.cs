using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using UnityEngine;
using UnityEngine.Rendering;

public sealed partial class StudioPlayer
{
    delegate void RenderEvent(int texture);
    static readonly RenderEvent renderEvent=OnRenderEvent;
    static readonly IntPtr renderCallback=Marshal.GetFunctionPointerForDelegate(renderEvent);
    static AndroidJavaObject renderHost;
    int workFps;
    long workStart;
    bool reporting;

    // EGL's current context belongs to the graphics thread, not UnityMain.
    [AOT.MonoPInvokeCallback(typeof(RenderEvent))]
    static void OnRenderEvent(int texture)
    {
        var target=renderHost;
        if(target==null)return;
        if(texture==0)
        {
            AndroidJNI.AttachCurrentThread();
            target.Call("studioRenderThread");
        }
        else target.Call("studioTexture",texture);
    }

    void StartScheduling()
    {
        renderHost=host;
        GL.IssuePluginEvent(renderCallback,0);
        RenderPipelineManager.endContextRendering+=EndWork;
    }

    void StopScheduling()
    {
        RenderPipelineManager.endContextRendering-=EndWork;
        Schedule(0);
        renderHost=null;
    }

    void OnApplicationPause(bool paused)
    {
        if(secondary || host==null)return;
        if(paused)Schedule(0);
        else GL.IssuePluginEvent(renderCallback,0);
    }

    void Schedule(int fps)
    {
        if(workFps==fps)return;
        workFps=fps;
        workStart=0;
        reporting=host.Call<bool>("studioSchedule",fps);
    }

    void BeginWork()
    {
        int fps=output!=null?60:Ready && playing && !loading?look.fps:0;
        int limit=loading?60:Math.Max(30,fps);
        if(Application.targetFrameRate!=limit)Application.targetFrameRate=limit;
        Schedule(fps);
        if(reporting)workStart=Stopwatch.GetTimestamp();
    }

    void EndWork(ScriptableRenderContext context,List<Camera> cameras)
    {
        if(workStart==0)return;
        long elapsed=Stopwatch.GetTimestamp()-workStart;
        workStart=0;
        if(elapsed>0)host.Call("studioWork",elapsed*1000000000L/Stopwatch.Frequency);
    }
}
