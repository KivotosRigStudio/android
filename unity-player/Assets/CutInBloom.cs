using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.RenderGraphModule;
using UnityEngine.Rendering.Universal;

namespace Kivotos
{
    public sealed class CutInBloom : ScriptableRendererFeature
    {
        [System.Serializable]
        public class Settings
        {
            public bool enabled;
            public float intensity, threshold, softKnee, clamp, diffusion, anamorphicRatio;
            public float[] color;
        }
        public Shader shader;
        public Settings settings;
        Material material;
        BloomPass pass;
        public override void Create()
        {
            CoreUtils.Destroy(material);
            if (!shader || settings == null || !settings.enabled) return;
            material = CoreUtils.CreateEngineMaterial(shader);
            pass = new BloomPass(material, settings);
        }
        public override void AddRenderPasses(ScriptableRenderer renderer, ref RenderingData data)
        {
            // MXFinalBloom is a renderer feature, not covered by renderPostProcessing.
            if (data.cameraData.camera.TryGetComponent<ActorStickerCamera>(out var isolated))
            {
                isolated.sawIsolatedPass = true;
                return;
            }
            if (material) renderer.EnqueuePass(pass);
        }
        protected override void Dispose(bool disposing) => CoreUtils.Destroy(material);

        sealed class BloomPass : ScriptableRenderPass
        {
            readonly Material material;
            readonly Settings settings;
            public BloomPass(Material material, Settings settings)
            {
                this.material = material;
                this.settings = settings;
                renderPassEvent = RenderPassEvent.AfterRenderingPostProcessing;
                requiresIntermediateTexture = true;
            }

            sealed class Draw
            {
                public TextureHandle main, bloom;
                public Material material;
                public int program;
                public Vector4 mainTexel, bloomTexel, threshold, color;
                public float scale, strength, clamp;
            }

            public override void RecordRenderGraph(RenderGraph graph, ContextContainer frame)
            {
                var res = frame.Get<UniversalResourceData>();
                var input = res.activeColorTexture;
                var desc = graph.GetTextureDesc(input);
                int width = desc.width, height = desc.height;
                int w = Mathf.Max(1, (int)(width / (2 - Mathf.Max(0, -settings.anamorphicRatio))));
                int h = Mathf.Max(1, (int)(height / (2 - Mathf.Max(0, settings.anamorphicRatio))));
                float spread = Mathf.Log(Mathf.Max(w, h), 2) + Mathf.Min(10, settings.diffusion) - 10;
                int levels = Mathf.Clamp(Mathf.FloorToInt(spread), 1, 16);
                var down = new TextureHandle[levels];
                float threshold = Mathf.GammaToLinearSpace(settings.threshold);
                float knee = threshold * settings.softKnee + 1e-5f;

                TextureHandle Blit(int program, TextureHandle main, TextureHandle bloom, int tw, int th)
                {
                    var dst = desc;
                    dst.width = tw; dst.height = th;
                    dst.name = "MXFinalBloom " + program;
                    dst.depthBufferBits = DepthBits.None;
                    dst.msaaSamples = MSAASamples.None;
                    dst.clearBuffer = false;
                    var output = graph.CreateTexture(dst);
                    using var builder = graph.AddRasterRenderPass<Draw>(dst.name, out var d);
                    d.main = main; d.bloom = bloom; d.program = program - 1; d.material = material;
                    Vector4 Texel(TextureHandle texture)
                    {
                        var td = graph.GetTextureDesc(texture);
                        return new Vector4(1f / td.width, 1f / td.height, td.width, td.height);
                    }
                    d.mainTexel = Texel(main);
                    builder.UseTexture(main);
                    if (bloom.IsValid()) { d.bloomTexel = Texel(bloom); builder.UseTexture(bloom); }
                    d.threshold = new Vector4(threshold, threshold-knee, 2*knee, .25f/knee);
                    d.scale = .5f + spread - Mathf.Floor(spread);
                    d.strength = Mathf.Pow(2, settings.intensity / 10) - 1;
                    d.clamp = Mathf.GammaToLinearSpace(settings.clamp);
                    d.color = new Color(settings.color[0], settings.color[1], settings.color[2]).linear;
                    builder.SetRenderAttachment(output, 0);
                    builder.AllowGlobalStateModification(true);
                    builder.SetRenderFunc((Draw data, RasterGraphContext ctx) =>
                    {
                        var cmd = ctx.cmd;
                        cmd.SetGlobalVector("_KrsMainTexel", data.mainTexel);
                        if (data.bloom.IsValid())
                        {
                            cmd.SetGlobalTexture("_KrsBloomTex", data.bloom);
                            cmd.SetGlobalVector("_KrsBloomTexel", data.bloomTexel);
                        }
                        cmd.SetGlobalVector("_KrsThreshold", data.threshold);
                        cmd.SetGlobalVector("_KrsParams", new Vector4(data.clamp,0,0,0));
                        cmd.SetGlobalVector("_KrsScale", new Vector4(data.scale,0,0,0));
                        cmd.SetGlobalVector("_KrsBloomSettings", new Vector4(data.scale,data.strength,0,0));
                        cmd.SetGlobalVector("_KrsBloomColor", data.color);
                        Blitter.BlitTexture(cmd, data.main, new Vector4(1,1,0,0), data.material, data.program);
                    });
                    return output;
                }

                var prev = input;
                for (int i = 0; i < levels; i++)
                {
                    down[i] = prev = Blit(i == 0 ? 1 : 2, prev, default, w, h);
                    w = Mathf.Max(1, w / 2); h = Mathf.Max(1, h / 2);
                }
                for (int i = levels - 2; i >= 0; i--)
                {
                    var size = graph.GetTextureDesc(down[i]);
                    prev = Blit(3, prev, down[i], size.width, size.height);
                }
                res.cameraColor = Blit(4, input, prev, width, height);
            }
        }
    }
}
