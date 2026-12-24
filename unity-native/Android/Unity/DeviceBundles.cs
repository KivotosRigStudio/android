using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using UnityEngine;
using Object=UnityEngine.Object;

[Serializable] public class DeviceFile { public string path; public long size; }
[Serializable] public class DeviceEntry { public int id; public string path, owner; }

// Shizuku returns a seekable descriptor. Unity can read it on a worker thread
// long after the first request has completed, up to AssetBundle.Unload.
sealed class DeviceStream : Stream
{
    [DllImport("libc", SetLastError=true)] static extern long pread64(int fd, IntPtr buf, UIntPtr count, long offset);
    [DllImport("libc")] static extern int close(int fd);
    int fd;
    public DeviceStream(int descriptor,long size) { fd=descriptor; Length=size; }
    public override bool CanRead=>true;
    public override bool CanSeek=>true;
    public override bool CanWrite=>false;
    public override long Length { get; }
    public override long Position { get; set; }
    public override int Read(byte[] data,int offset,int count)
    {
        if(Position>=Length || count==0) return 0;
        var pin=GCHandle.Alloc(data,GCHandleType.Pinned);
        try
        {
            long result=pread64(fd,IntPtr.Add(pin.AddrOfPinnedObject(),offset),(UIntPtr)(uint)count,Position);
            if(result<0) throw new IOException("读取资源失败 (errno "+Marshal.GetLastWin32Error()+")");
            Position+=result;
            return (int)result;
        }
        finally { pin.Free(); }
    }
    public override long Seek(long offset,SeekOrigin origin)
    {
        Position=offset+(origin==SeekOrigin.Current?Position:origin==SeekOrigin.End?Length:0);
        return Position;
    }
    protected override void Dispose(bool disposing)
    {
        if(fd>=0) { close(fd); fd=-1; }
        base.Dispose(disposing);
    }
    public override void Flush() {}
    public override void SetLength(long value)=>throw new NotSupportedException();
    public override void Write(byte[] buffer,int offset,int count)=>throw new NotSupportedException();
}

sealed class DeviceBundles
{
    readonly Dictionary<string,(AssetBundle bundle,DeviceStream stream)> open=new();
    readonly Dictionary<int,Object[]> assets=new();
    readonly Dictionary<int,DeviceEntry> entries=new();
    string region;
    public int Count=>open.Count;
    public T Get<T>(int key,string name=null) where T:Object
    {
        if(!assets.TryGetValue(key,out var list)) return null;
        return list.OfType<T>().FirstOrDefault(x=>x && (name==null || string.Equals(x.name,name,StringComparison.OrdinalIgnoreCase)))
            ?? list.OfType<T>().FirstOrDefault();
    }
    public DeviceEntry Entry(int id)=>entries.GetValueOrDefault(id);
    public AssetBundle Owner(int id)=>open[entries[id].owner].bundle;
    public void Release(HashSet<string> keep=null)
    {
        assets.Clear();
        entries.Clear();
        foreach(string path in open.Keys.ToArray())
        {
            if(keep!=null && keep.Contains(path)) continue;
            var item=open[path];
            if(item.bundle) item.bundle.Unload(true);
            item.stream.Dispose();
            open.Remove(path);
        }
    }

    public async Awaitable Load(AndroidJavaObject host,string game,DeviceFile[] files,DeviceEntry[] wanted,bool refresh)
    {
        Release(!refresh && region==game?new HashSet<string>(files.Select(f=>f.path)):null);
        region=game;
        var pending=new List<(string path,DeviceStream stream,AssetBundleCreateRequest load)>();
        var needed=files.Where(f=>!open.ContainsKey(f.path)).ToArray();
        const int batch=8;
        for(int i=0;i<needed.Length;i+=batch)
        {
            pending.Clear();
            string error=null;
            for(int j=i;j<Math.Min(i+batch,needed.Length);j++)
            {
                var f=needed[j];
                DeviceStream stream=null;
                try
                {
                    stream=new DeviceStream(host.Call<int>("openStudioAsset",f.path),f.size);
                    pending.Add((f.path,stream,AssetBundle.LoadFromStreamAsync(stream,0,65536)));
                }
                catch(Exception e) { stream?.Dispose(); error=e.Message; break; }
            }
            foreach(var job in pending)
            {
                await job.load;
                var bundle=job.load.assetBundle;
                if(bundle) open.Add(job.path,(bundle,job.stream));
                else { job.stream.Dispose(); error??="无法打开资源 · "+job.path; }
            }
            if(error!=null) throw new IOException(error);
            host.Call("onStudioLoad",open.Count,files.Length);
        }
        var requests=new List<(int id,AssetBundleRequest request)>();
        foreach(var item in wanted)
        {
            entries.Add(item.id,item);
            var bundle=Owner(item.id);
            if(bundle.isStreamedSceneAssetBundle) continue;
            string path=item.path;
            if(path.StartsWith("/")) path=bundle.GetAllAssetNames().FirstOrDefault(x=>x.EndsWith(path,StringComparison.OrdinalIgnoreCase))??path;
            requests.Add((item.id,bundle.LoadAssetWithSubAssetsAsync<Object>(path)));
        }
        foreach(var pair in requests)
        {
            await pair.request;
            assets.Add(pair.id,pair.request.allAssets);
        }
    }
}
