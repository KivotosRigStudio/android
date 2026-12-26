using System;
using System.IO;
using System.Linq;
using UnityEngine;
using UnityEngine.Rendering;

public sealed partial class StudioPlayer
{
    void ReadSkins(GameObject actor,Performer person)
    {
        var bone=RigCast.Find(actor,"Bip001 Head");
        if(!bone) throw new InvalidOperationException("没有可分离的头骨 · "+person.code);
        foreach(var skin in actor.GetComponentsInChildren<SkinnedMeshRenderer>(true))
        {
            var original=skin.sharedMesh;
            if(!original || original.isReadable || RigCast.IsWeapon(skin) || RigCast.IsHalo(skin)) continue;
            var isHead=skin.bones.Select(b=>b && b.IsChildOf(bone)).ToArray();
            if(!isHead.Any(x=>x) || isHead.All(x=>x)) continue;
            var path=RigCast.Path(skin.transform,actor.transform);
            var part=rules[person.id].parts?.FirstOrDefault(p=>p.path==path && p.mesh!=0);
            var entry=part==null?null:bundles.Entry(part.mesh);
            if(entry==null) throw new InvalidOperationException("缺少头部划分参数 · "+path);
            // Effect and model meshes can share a name. An FBX, in turn, has several named submeshes.
            var key=entry.path.EndsWith(".mesh",StringComparison.OrdinalIgnoreCase)?entry.path:original.name;
            var data=host.Call<sbyte[]>("readStudioSkin",entry.owner,key);
            using var reader=new BinaryReader(new MemoryStream((byte[])(object)data));
            T[] Read<T>(int count,Func<T> read)
            {
                var a=new T[count];
                for(int i=0;i<count;i++)a[i]=read();
                return a;
            }
            float F()=>reader.ReadSingle();
            Vector3 XYZ()=>new Vector3(F(),F(),F());
            Vector2 UV()=>new Vector2(F(),F());
            int N()=>reader.ReadInt32();
            var mesh=new Mesh{name=original.name,indexFormat=original.indexFormat};
            parts.Add(mesh);
            mesh.vertices=Read(N()/3,XYZ);
            mesh.normals=Read(N()/3,XYZ);
            mesh.tangents=Read(N()/4,()=>new Vector4(F(),F(),F(),F()));
            mesh.colors=Read(N()/4,()=>new Color(F(),F(),F(),F()));
            mesh.uv=Read(N()/2,UV);
            mesh.uv2=Read(N()/2,UV);
            var weights=Read(N()/4,()=>new BoneWeight{weight0=F(),weight1=F(),weight2=F(),weight3=F()});
            for(int i=0;i<weights.Length;i++)
            {
                weights[i].boneIndex0=N(); weights[i].boneIndex1=N();
                weights[i].boneIndex2=N(); weights[i].boneIndex3=N();
            }
            mesh.bindposes=Read(N(),()=>{
                Matrix4x4 m=new();
                for(int i=0;i<16;i++)m[i]=F();
                return m;
            });
            mesh.boneWeights=weights;
            mesh.subMeshCount=N();
            for(int i=0;i<mesh.subMeshCount;i++)mesh.SetTriangles(Read(N(),N),i,false);
            mesh.bounds=original.bounds;
            if(!mesh.HasVertexAttribute(VertexAttribute.Normal))mesh.RecalculateNormals();
            skin.sharedMesh=mesh;
        }
    }
}
