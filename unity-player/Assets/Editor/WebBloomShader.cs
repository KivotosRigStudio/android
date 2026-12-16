using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using UnityEditor;
using UnityEngine;

namespace Kivotos.Editor
{
    static class WebBloomShader
    {
        [System.Serializable] class Programs { public string[] passes; }

        public static Shader Import(string generated)
        {
            var json = File.ReadAllText("../src/data/jpExFinalBloomPrograms.json");
            var programs = JsonUtility.FromJson<Programs>("{\"passes\":" + json + "}").passes;
            var shader = new StringBuilder("Shader \"Hidden/Kivotos/MXFinalBloom\" { SubShader { Cull Off ZWrite Off ZTest Always\n");
            for (int i = 1; i <= 4; i++)
            {
                string source = programs[i];
                int start = source.IndexOf('{', source.IndexOf("void main()")) + 1;
                source = source.Substring(start, source.LastIndexOf('}') - start);
                source = source.Replace("highp ", "").Replace("mix(", "lerp(");
                source = Regex.Replace(source, @"vec([234])\(([\d.]+)\)", "(float$1)$2");
                source = Regex.Replace(source, @"\bvec([234])\b", "float$1");
                source = Regex.Replace(source, @"texture\(_MainTex, ([^,]+), _GlobalMipBias.x\)", "SAMPLE_TEXTURE2D_X_LOD(_BlitTexture, sampler_LinearClamp, $1, 0)");
                source = Regex.Replace(source, @"texture\(_BloomTex, ([^,]+), _GlobalMipBias.x\)", "SAMPLE_TEXTURE2D_X_LOD(_KrsBloomTex, sampler_LinearClamp, $1, 0)");
                shader.Append(@"Pass { HLSLPROGRAM
#pragma target 3.5
#pragma vertex Vert
#pragma fragment Frag
#include ""Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl""
#include ""Packages/com.unity.render-pipelines.core/Runtime/Utilities/Blit.hlsl""
TEXTURE2D_X(_KrsBloomTex);
float4 _KrsMainTexel, _KrsBloomTexel, _KrsThreshold, _KrsParams, _KrsScale, _KrsBloomSettings, _KrsBloomColor;
float4 Frag(Varyings input) : SV_Target {
float4 v1=input.texcoord.xyxy, o0=0, r0=0, r1=0, r2=0;
");
                shader.Append(source.Replace("_MainTex_TexelSize", "_KrsMainTexel").Replace("_BloomTex_TexelSize", "_KrsBloomTexel")
                    .Replace("_Threshold","_KrsThreshold").Replace("_Params","_KrsParams").Replace("_SampleScale","_KrsScale")
                    .Replace("_Bloom_Settings","_KrsBloomSettings").Replace("_Bloom_Color","_KrsBloomColor"));
                shader.Append("return o0;\n}\nENDHLSL\n}\n");
            }
            shader.Append("} }\n");
            string path = generated + "/MXFinalBloom.shader";
            if (!File.Exists(path) || File.ReadAllText(path) != shader.ToString()) File.WriteAllText(path, shader.ToString());
            AssetDatabase.ImportAsset(path);
            var result = AssetDatabase.LoadAssetAtPath<Shader>(path);
            if (ShaderUtil.ShaderHasError(result)) throw new InvalidDataException("Could not compile the Web MXFinalBloom passes.");
            return result;
        }
    }
}
