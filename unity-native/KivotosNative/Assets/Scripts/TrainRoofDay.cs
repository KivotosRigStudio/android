using System;
using System.Linq;
using UnityEngine;

[Serializable] public class LightBinding
{
    public int id, go, index;
    public string path;
    public Vector4 st;
    public Vector3 position;
    public int[] sibling;
    public Renderer target;
}

public sealed class TrainRoofDay : MonoBehaviour
{
    public Texture2D[] maps;
    public LightBinding[] bindings;
    public Camera stageCamera;
    public int Applied { get; private set; }

    Animator[] backgrounds;

    void OnEnable() => Apply();

    public void Sample(float time)
    {
        if(backgrounds==null)
        {
            backgrounds=gameObject.scene.GetRootGameObjects().SelectMany(o=>o.GetComponentsInChildren<Animator>())
                .Where(a=>a.runtimeAnimatorController && a.runtimeAnimatorController.animationClips.Length==1).ToArray();
            foreach(var a in backgrounds)
            {
                a.cullingMode=AnimatorCullingMode.AlwaysAnimate;
                a.speed=0;
                a.Update(0);
            }
        }
        foreach(var a in backgrounds)
        {
            var state=a.GetCurrentAnimatorStateInfo(0);
            a.Play(state.fullPathHash,0,time/state.length);
            a.Update(0);
        }
    }

    public void Apply()
    {
        var data = new LightmapData[maps.Length];
        for (int i=0; i<maps.Length; i++) data[i] = new LightmapData {lightmapColor=maps[i]};
        LightmapSettings.lightmapsMode = LightmapsMode.NonDirectional;
        LightmapSettings.lightmaps = data;
        Applied=0;
        foreach (var item in bindings)
        {
            if (!item.target || item.index>=maps.Length) continue;
            item.target.lightmapIndex=item.index;
            item.target.lightmapScaleOffset=item.st;
            var properties = new MaterialPropertyBlock();
            item.target.GetPropertyBlock(properties);
            properties.SetTexture("_KLightmap",maps[item.index]);
            properties.SetVector("_KLightST",item.st);
            properties.SetFloat("_KHasLightmap",1);
            item.target.SetPropertyBlock(properties);
            Applied++;
        }
    }
}
