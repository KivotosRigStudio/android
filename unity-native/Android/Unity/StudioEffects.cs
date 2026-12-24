using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.RenderGraphModule;
using UnityEngine.Rendering.Universal;

public sealed class StudioEffects : ScriptableRendererFeature
{
    public Material passMaterial;
    [System.NonSerialized] public bool needsDepth;
    Grade pass;

    public override void Create()
    {
        pass=new Grade{renderPassEvent=RenderPassEvent.BeforeRenderingPostProcessing,requiresIntermediateTexture=true};
    }

    public override void AddRenderPasses(ScriptableRenderer renderer,ref RenderingData data)
    {
        if(data.cameraData.cameraType!=CameraType.Game || !passMaterial)return;
        pass.material=passMaterial;
        pass.ConfigureInput(needsDepth?ScriptableRenderPassInput.Depth:ScriptableRenderPassInput.None);
        renderer.EnqueuePass(pass);
    }

    sealed class Grade : ScriptableRenderPass
    {
        public Material material;
        sealed class Inputs
        {
            public TextureHandle frame;
            public Material material;
        }

        public override void RecordRenderGraph(RenderGraph graph,ContextContainer data)
        {
            var targets=data.Get<UniversalResourceData>();
            var source=targets.activeColorTexture;
            var desc=graph.GetTextureDesc(source);
            desc.name="Studio color";
            desc.clearBuffer=false;
            var output=graph.CreateTexture(desc);
            using(var pass=graph.AddRasterRenderPass<Inputs>("Studio effects",out var input))
            {
                input.frame=source;
                input.material=material;
                pass.UseTexture(source);
                if(targets.cameraDepthTexture.IsValid())pass.UseTexture(targets.cameraDepthTexture);
                pass.SetRenderAttachment(output,0);
                pass.SetRenderFunc(static (Inputs source,RasterGraphContext context)=>
                    Blitter.BlitTexture(context.cmd,source.frame,new Vector4(1,1,0,0),source.material,0));
            }
            targets.cameraColor=output;
        }
    }
}
