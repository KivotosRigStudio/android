using UnityEngine;
using UnityEngine.Rendering.RenderGraphModule;
using UnityEngine.Rendering.Universal;

namespace Kivotos
{
    public sealed class CutInClock : ScriptableRendererFeature
    {
        internal static float Seconds;
        ClockPass pass;

        public override void Create() => pass = new ClockPass { renderPassEvent = RenderPassEvent.BeforeRenderingPrePasses };
        public override void AddRenderPasses(ScriptableRenderer renderer, ref RenderingData data) => renderer.EnqueuePass(pass);

        sealed class ClockPass : ScriptableRenderPass
        {
            sealed class Values { public float time; }
            public override void RecordRenderGraph(RenderGraph graph, UnityEngine.Rendering.ContextContainer frameData)
            {
                using var builder = graph.AddRasterRenderPass<Values>("EX timeline clock", out var values);
                values.time = Seconds;
                builder.AllowGlobalStateModification(true);
                builder.AllowPassCulling(false);
                builder.SetRenderFunc((Values data, RasterGraphContext context) =>
                {
                    float t = data.time;
                    context.cmd.SetGlobalVector("_Time", new Vector4(t / 20, t, 2 * t, 3 * t));
                    context.cmd.SetGlobalVector("_TimeParameters", new Vector4(t, Mathf.Sin(t), Mathf.Cos(t), 0));
                });
            }
        }
    }
}
