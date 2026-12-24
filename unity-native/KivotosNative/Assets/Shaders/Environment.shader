Shader "Kivotos/TrainRoof"
{
    Properties
    {
        [HideInInspector] _KSourceID("Catalog material",Float)=0
        [HideInInspector] _KMode("Material type", Float) = 0
        [HideInInspector] _KClip("Cutout", Float) = 0
        [HideInInspector] _KSrc("Source", Float) = 1
        [HideInInspector] _KDst("Destination", Float) = 0
        [HideInInspector] _KZWrite("Depth write", Float) = 1
        [HideInInspector] _KZTest("Depth test", Float) = 4
        [HideInInspector] _KCull("Culling", Float) = 2
        [HideInInspector] _KRef("Stencil", Float) = 0
        [HideInInspector] _KComp("Comparison", Float) = 8
        [HideInInspector] _KPass("Pass", Float) = 0
        [HideInInspector] _KWriteMask("Write mask", Float) = 255
        [HideInInspector] _KReadMask("Read mask", Float) = 255
        _MainTex("Albedo",2D)="white"{}
        [HDR] _Color("Color",Color)=(1,1,1,1)
        _PrefabLightmapTex("Prefab lightmap",2D)="white"{}
        _KLightmap("Baked scene lightmap",2D)="white"{}
        _KLightST("Lightmap ST", Vector)=(1,1,0,0)
        _KHasLightmap("Bound lightmap",Float)=0
        _ReflectTex("Reflection",2D)="black"{}
        _KReflection("Use reflection",Float)=0
        _ReflectBaseAmount("Reflection base",Float)=1
        _ReflectAnglePower("Fresnel",Float)=8
        _ReflectStrength("Reflection strength",Float)=1
        _ShadowAttenRefl("Reflection attenuation",Float)=1
        _LightmapStrength("Strength",Float)=1
        _SubtractiveShadowColor("Shadow",Color)=(0.42,0.48,0.63,1)
        _Cutoff("Cutoff",Float)=0.5
        _CodeMultiplyColor("Multiply",Color)=(1,1,1,1)
        _CodeAddColor("Add",Color)=(0,0,0,0)
    }
    SubShader
    {
        Tags { "RenderPipeline"="UniversalPipeline" "RenderType"="Opaque" "Queue"="Geometry" }
        Pass
        {
            Name "Forward"
            Tags { "LightMode"="UniversalForward" }
            Cull [_KCull]
            ZWrite [_KZWrite]
            ZTest [_KZTest]
            Blend [_KSrc] [_KDst]
            Stencil { Ref [_KRef] Comp [_KComp] Pass [_KPass] ReadMask [_KReadMask] WriteMask [_KWriteMask] }
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex vert
            #pragma fragment frag
            #pragma multi_compile _ _MAIN_LIGHT_SHADOWS _MAIN_LIGHT_SHADOWS_CASCADE
            #pragma multi_compile_fragment _ _SHADOWS_SOFT
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Lighting.hlsl"
            sampler2D _ReflectTex, _MainTex, _PrefabLightmapTex, _KLightmap;
            CBUFFER_START(UnityPerMaterial)
            float4 _Color, _MainTex_ST, _PrefabLightmapTex_ST, _KLightST;
            float4 _CodeMultiplyColor, _CodeAddColor;
            float4 _ReflectTex_ST;
            float _KReflection, _ReflectBaseAmount, _ReflectAnglePower, _ReflectStrength, _ShadowAttenRefl;
            float _LightmapStrength, _Cutoff, _KMode, _KHasLightmap, _KClip;
            CBUFFER_END
            struct Input {float3 p:POSITION; float3 n:NORMAL; float2 uv:TEXCOORD0; float2 uv1:TEXCOORD1; float4 color:COLOR;};
            struct Vary {float4 p:SV_POSITION; float2 uv:TEXCOORD0; float2 uv1:TEXCOORD1; float3 ws:TEXCOORD2; float3 sh:TEXCOORD3; float3 refl:TEXCOORD4; float4 color:COLOR;};
            Vary vert(Input i)
            {
                Vary o;
                o.ws=TransformObjectToWorld(i.p); o.p=TransformWorldToHClip(o.ws);
                o.uv=TRANSFORM_TEX(i.uv,_MainTex); o.uv1=i.uv1;
                float3 n=TransformObjectToWorldNormal(i.n);
                float3 V=GetWorldSpaceNormalizeViewDir(o.ws);
                o.refl=float3(-V.zy*_ReflectTex_ST.xy+_ReflectTex_ST.zw,pow(1-saturate(dot(n,V)),_ReflectAnglePower));
                o.sh=SampleSH(n); o.color=i.color;
                return o;
            }
            float4 frag(Vary i):SV_Target
            {
                float4 t=tex2D(_MainTex,i.uv);
                if (_KClip>0.5) clip(t.a-_Cutoff);
                if (_KMode==2) return t*_Color*i.color;
                float3 L=i.sh;
                if (_KMode==1) L=lerp(1,4.59000015*tex2D(_PrefabLightmapTex,TRANSFORM_TEX(i.uv1,_PrefabLightmapTex)).rgb,_LightmapStrength);
                else if (_KHasLightmap>0.5) L=lerp(1,4.59000015*tex2D(_KLightmap,i.uv1*_KLightST.xy+_KLightST.zw).rgb,_LightmapStrength);
                float a=GetMainLight(TransformWorldToShadowCoord(i.ws)).shadowAttenuation;
                L=min(L,lerp(_SubtractiveShadowColor.rgb,L,a));
                float3 rgb=_Color.rgb*t.rgb*L;
                if (_KReflection>0.5)
                    rgb+=tex2D(_ReflectTex,i.refl.xy).rgb*saturate(L.r+L.g+L.b-_ShadowAttenRefl)*t.a*_ReflectStrength*(i.refl.z+_ReflectBaseAmount);
                return float4(rgb*_CodeMultiplyColor.rgb+_CodeAddColor.rgb,_Color.a*t.a);
            }
            ENDHLSL
        }
        UsePass "Universal Render Pipeline/Lit/ShadowCaster"
    }
}
