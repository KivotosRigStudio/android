Shader "Kivotos/TrainRoofSky"
{
    Properties
    {
        [HideInInspector] _KSourceID("Catalog material",Float)=0
        [HDR] _SkyColor ("Sky", Color)=(0,0.29,1.43,1)
        [HDR] _EquatorColor ("Horizon", Color)=(1,1,1,1)
        _EquatorOffset ("Offset", Float)=-0.328
        _SkyGradient ("Gradient", Float)=128
    }
    SubShader
    {
        Tags {"RenderPipeline"="UniversalPipeline" "Queue"="Background" "RenderType"="Background" "PreviewType"="Skybox"}
        Cull Off ZWrite Off
        Pass
        {
            HLSLPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            float4 _SkyColor,_EquatorColor;
            float _EquatorOffset,_SkyGradient;
            struct Vary {float4 pos:SV_POSITION; float3 d:TEXCOORD0;};
            Vary vert(float3 pos:POSITION)
            {
                Vary o; o.pos=TransformObjectToHClip(pos); o.d=pos; return o;
            }
            half4 frag(Vary i):SV_Target
            {
                float t=saturate(normalize(i.d).y-_EquatorOffset);
                return lerp(_EquatorColor,_SkyColor,1-pow(1-t,max(1,_SkyGradient*0.015625)));
            }
            ENDHLSL
        }
    }
}
