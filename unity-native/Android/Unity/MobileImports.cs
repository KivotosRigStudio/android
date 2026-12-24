using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using UnityEngine;
using UnityEngine.Rendering;

[Serializable] public class ImportedModel
{
    public string name;
    public float duration,x,y,z,yaw;
    public int slot;
    public bool locked;
}

public sealed partial class StudioPlayer
{
    sealed class ImportedPose
    {
        public int index;
        public float duration;
        public Transform[] nodes;
        public int[] morphs;
        public readonly List<(SkinnedMeshRenderer mesh,int node)> animated=new();

        public void Sample(AndroidJavaObject android,float time)
        {
            if(duration<=0 && time>0)return;
            float[] p=android.Call<float[]>("readStudioPose",index,Mathf.Min(duration,time));
            int at=0;
            for(int i=0;i<nodes.Length;i++)
            {
                var tr=nodes[i];
                tr.SetLocalPositionAndRotation(new Vector3(p[at],p[at+1],p[at+2]),
                    new Quaternion(p[at+3],p[at+4],p[at+5],p[at+6]));
                tr.localScale=new Vector3(p[at+7],p[at+8],p[at+9]);
                at+=10;
                if(morphs[i]==0)continue;
                foreach(var part in animated)
                    if(part.node==i)
                        for(int j=0;j<morphs[i];j++)part.mesh.SetBlendShapeWeight(j,p[at+j]*100);
                at+=morphs[i];
            }
        }
    }

    readonly List<ImportedPose> localModels=new();
    readonly List<Texture2D> localTextures=new();

    void CloseModels()
    {
        foreach(var tex in localTextures)Destroy(tex);
        localModels.Clear();
        localTextures.Clear();
    }

    void OpenModels(DeviceTake take)
    {
        root=Subject=new GameObject("Local models");
        root.transform.SetParent(transform,false);
        Duration=0;
        for(int i=0;i<take.imports.Length;i++)
        {
            var model=take.imports[i];
            var container=new GameObject(model.name);
            container.transform.SetParent(root.transform,false);
            container.transform.SetLocalPositionAndRotation(new Vector3(model.x,model.y,model.z),Quaternion.Euler(0,model.yaw,0));
            ReadModel(container,i,model.duration);
            Duration=Mathf.Max(Duration,model.duration);
            if(model.slot<0)continue;
            var role=take.roles[model.slot];
            var actor=NewSeat(role,true);
            actor.root=new GameObject("Model");
            actor.root.transform.SetParent(actor.transform,false);
            container.transform.SetParent(actor.root.transform,false);
            actor.Subject=actor.Origin=container;
            actor.boundRest=BindPose(container,null);
            actor.localDriver=true;
            actor.lockPlacement=model.locked;
            actor.PrepareCast();
            if(actor.Retarget.Count==0)throw new InvalidOperationException("GLB 动作与演员 A 没有对应骨骼");
            actor.ApplyPlacement(role);
            actor.CollectRig();
        }
        if(Duration<=0)Duration=4;
        CollectRig();
        Rewind();
        FrameGroup(take.group);
        CameraView();
    }
    bool localDriver,lockPlacement;

    void ReadModel(GameObject container,int id,float duration)
    {
        var data=host.Call<sbyte[]>("readStudioModel",id);
        using var reader=new BinaryReader(new MemoryStream((byte[])(object)data));
        int N()=>reader.ReadInt32();
        float F()=>reader.ReadSingle();
        Vector3 XYZ()=>new Vector3(F(),F(),F());
        Color RGBA()=>new Color(F(),F(),F(),F());
        T[] Read<T>(int count,Func<T> next)
        {
            var values=new T[count];
            for(int k=0;k<count;k++)values[k]=next();
            return values;
        }
        void Expect(int count)
        {
            if(N()!=count)throw new InvalidDataException("GLB 的顶点或骨骼数据长度无效");
        }
        int count=N();
        var visibility=new bool[count];
        var pose=new ImportedPose{index=id,duration=duration,nodes=new Transform[count],morphs=new int[count]};
        localModels.Add(pose);
        for(int i=0;i<count;i++)
        {
            var tr=pose.nodes[i]=new GameObject(Encoding.UTF8.GetString(reader.ReadBytes(N()))).transform;
            int parent=N();
            tr.SetParent(parent<0?container.transform:pose.nodes[parent],false);
            tr.gameObject.SetActive(N()!=0);
            visibility[i]=N()!=0;
            pose.morphs[i]=N();
            Expect(3); tr.localPosition=XYZ();
            Expect(4); tr.localRotation=new Quaternion(F(),F(),F(),F());
            Expect(3); tr.localScale=XYZ();
        }
        var textures=new Texture2D[N()];
        for(int i=0;i<textures.Length;i++)
        {
            var texture=textures[i]=new Texture2D(2,2,TextureFormat.RGBA32,true);
            localTextures.Add(texture);
            if(!texture.LoadImage(reader.ReadBytes(N()),true))throw new InvalidDataException("无法读取模型贴图");
        }
        int meshes=N();
        for(int i=0;i<meshes;i++)
        {
            int node=N(),skin=N();
            var tr=pose.nodes[node];
            var obj=new GameObject(tr.name);
            obj.transform.SetParent(tr,false);
            var mesh=new Mesh{name=tr.name};
            parts.Add(mesh);
            var points=Read(N()/3,XYZ);
            if(points.Length>=65536)mesh.indexFormat=IndexFormat.UInt32;
            mesh.vertices=points;
            var normals=Read(N()/3,XYZ);
            if(normals.Length>0)mesh.normals=normals;
            mesh.uv=Read(N()/2,()=>new Vector2(F(),1-F()));
            var colors=Read(N()/4,RGBA);
            if(colors.Length>0)mesh.colors=colors;
            var triangles=Read(N(),N);
            for(int j=0;j<triangles.Length;j+=3)(triangles[j+1],triangles[j+2])=(triangles[j+2],triangles[j+1]);
            mesh.triangles=triangles;
            if(normals.Length==0)mesh.RecalculateNormals();
            var bones=Read(N(),()=>pose.nodes[N()]);
            if(bones.Length>0)
            {
                Expect(points.Length*4);
                var weights=Read(points.Length,()=>new BoneWeight{weight0=F(),weight1=F(),weight2=F(),weight3=F()});
                Expect(points.Length*4);
                for(int j=0;j<weights.Length;j++)
                {
                    weights[j].boneIndex0=N(); weights[j].boneIndex1=N();
                    weights[j].boneIndex2=N(); weights[j].boneIndex3=N();
                }
                mesh.bindposes=Read(bones.Length,()=>{
                    Expect(16);
                    var v=new Matrix4x4();
                    for(int j=0;j<16;j++)v[j]=F();
                    return v;
                });
                mesh.boneWeights=weights;
            }
            int shapes=N();
            for(int j=0;j<shapes;j++)
            {
                var dp=Read(N()/3,XYZ);
                var dn=Read(N()/3,XYZ);
                mesh.AddBlendShapeFrame("Shape"+j,100,dp.Length==0?new Vector3[points.Length]:dp,dn.Length==0?null:dn,null);
            }
            Renderer draw;
            if(bones.Length>0 || shapes>0)
            {
                var renderer=obj.AddComponent<SkinnedMeshRenderer>();
                renderer.sharedMesh=mesh;
                if(bones.Length>0)
                {
                    renderer.bones=bones;
                    renderer.rootBone=pose.nodes[skin];
                }
                renderer.localBounds=mesh.bounds;
                renderer.updateWhenOffscreen=true;
                if(shapes>0)pose.animated.Add((renderer,node));
                draw=renderer;
            }
            else
            {
                obj.AddComponent<MeshFilter>().sharedMesh=mesh;
                draw=obj.AddComponent<MeshRenderer>();
            }
            draw.enabled=visibility[node];
            var mat=new Material(Shader.Find("Kivotos/TrainRoof"));
            ownedMaterials.Add(mat);
            int tex=N();
            if(tex>=0)mat.SetTexture("_MainTex",textures[tex]);
            Expect(4);
            mat.SetColor("_Color",RGBA());
            mat.SetFloat("_KCull",0);
            mat.SetFloat("_KMode",2);
            bool opaque=N()!=0;
            float cutoff=F();
            if(cutoff>0)
            {
                mat.SetFloat("_KClip",1);
                mat.SetFloat("_Cutoff",cutoff);
            }
            else if(!opaque)
            {
                mat.SetFloat("_KSrc",(float)BlendMode.SrcAlpha);
                mat.SetFloat("_KDst",(float)BlendMode.OneMinusSrcAlpha);
                mat.SetFloat("_KZWrite",0);
                mat.renderQueue=(int)RenderQueue.Transparent;
            }
            draw.sharedMaterial=mat;
        }
    }
}
