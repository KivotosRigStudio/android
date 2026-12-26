using System;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

public sealed partial class StudioPlayer
{
    readonly Dictionary<Material,Material> skinMaterials=new();
    readonly List<Material> ownedMaterials=new();
    readonly Dictionary<Renderer,Material[]> levelMaterials=new();

    Material CharacterMaterial(Material src)
    {
        if(skinMaterials.TryGetValue(src,out var existing))return existing;
        string shader=src.shader?src.shader.name:"";
        if(shader=="MX/VertexColor")
        {
            var vertex=new Material(src){shader=Shader.Find("Kivotos/TrainRoof"),renderQueue=src.renderQueue};
            vertex.SetFloat("_KMode",2);
            skinMaterials[src]=vertex;
            ownedMaterials.Add(vertex);
            return vertex;
        }
        if(!shader.StartsWith("MX/C-",StringComparison.Ordinal))return src;
        int variant=shader.Contains("Hair")?1:shader.Contains("Face")?2:shader.Contains("EyesMouth")?3:
            shader.Contains("Eyebrow")?4:shader.Contains("Weapon")?5:shader.Contains("Halo")?6:
            shader.Contains("Layer4")?0:7;
        bool alpha=shader.Contains("Transparent") || shader.Contains("Halo/Unlit");
        bool opaque=!(alpha || variant==3);
        var mat=new Material(src){shader=Shader.Find("Kivotos/Character"),renderQueue=src.renderQueue};
        // The eye/mouth decals blend over the opaque face and also write depth.
        if(variant==3)mat.renderQueue=Math.Max(mat.renderQueue,(int)RenderQueue.Geometry+1);
        mat.SetFloat("_KMode",variant);
        mat.SetFloat("_KClip",src.IsKeywordEnabled("_ALPHATEST_ON")||src.IsKeywordEnabled("_CHAR_CUTOUT_MODE")?1:0);
        mat.SetFloat("_KSrc",opaque?1:5);
        mat.SetFloat("_KDst",opaque?0:10);
        mat.SetFloat("_KZWrite",alpha?0:1);
        mat.SetFloat("_KCull",alpha || variant==0 || variant==1 || shader.Contains("/Single")?0:2);
        skinMaterials[src]=mat;
        ownedMaterials.Add(mat);
        return mat;
    }
    void MapMaterials(GameObject instance)
    {
        foreach(var renderer in instance.GetComponentsInChildren<Renderer>(true))
        {
            var slots=renderer.sharedMaterials;
            bool changed=false;
            for(int i=0;i<slots.Length;i++)
            {
                var src=slots[i];
                if(!src)continue;
                slots[i]=CharacterMaterial(src);
                changed|=slots[i]!=src;
            }
            if(changed)
            {
                if(level.isLoaded && instance.scene==level)levelMaterials[renderer]=renderer.sharedMaterials;
                renderer.sharedMaterials=slots;
            }
        }
    }

    void ReleaseMaterials()
    {
        foreach(var item in levelMaterials)if(item.Key)item.Key.sharedMaterials=item.Value;
        levelMaterials.Clear();
        foreach(var mat in ownedMaterials) if(mat)Destroy(mat);
        ownedMaterials.Clear();
        skinMaterials.Clear();
    }
}
