Shader "Kivotos/Character"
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
        _MainTex("Base", 2D) = "white" {}
        _MaskTex("Mask", 2D) = "gray" {}
        _HairSpecTex("Hair direction", 2D) = "black" {}
        _SourceTex("Weapon mask", 2D) = "gray" {}
        _MouthTileTex("Mouth", 2D) = "white" {}
        _MouthTileCols("Columns",Float) = 8
        _MouthTileRows("Rows",Float) = 8
        [HDR] _Tint("Tint", Color) = (1,1,1,1)
        [HDR] _TwoSideTint("Back tint", Color) = (1,1,1,1)
        [HDR] _EyeTint("Eyes", Color) = (1,1,1,1)
        [HDR] _MouthTint("Mouth tint", Color) = (1,1,1,1)
        _FakeLightDir("Weapon light", Vector)=(0.1,0.65,0,0)
        _Color("Weapon base", Color)=(1,1,1,1)
        _SpecColor("Weapon specular color", Color)=(1,1,1,1)
        _LightValue("Weapon specular threshold", Float)=0.5
        _LightStrong("Weapon contrast", Float)=40
        _ShadowLightDir("Face direction", Vector) = (-0.78,0.62,0,0)
        _MaskGSensitivity("Shadow mask", Float) = 1
        _AdjustiveFaceShadow("Face shadow", Float) = 0
        _AdjustiveHairShadow("Hair shadow", Float) = 0
        _ShadowThreshold("Shadow edge", Float) = 0.5
        [HDR] _ShadowTint("Shadow tint", Color) = (0.8,0.8,0.8,1)
        _ShadowThreshold4("Body shadow edge", Vector) = (0.4,0.4,0.4,0.4)
        _ShadowTintR4("Body red", Vector) = (0.7,0.7,0.7,0.7)
        _ShadowTintG4("Body green", Vector) = (0.7,0.7,0.7,0.7)
        _ShadowTintB4("Body blue", Vector) = (0.7,0.7,0.7,0.7)
        _BaseBrightness4("Base brightness", Vector) = (0,0,0,0)
        _ViewLightEdge4("View edge", Vector) = (0,0,0,0)
        _ViewOffset4("View offset", Vector) = (0,0,0,0)
        _ViewPower4("View power", Vector) = (1,1,1,1)
        _ViewStrength4("View strength", Vector) = (0,0,0,0)
        _InvViewPower4("Inverse view power", Vector) = (1,1,1,1)
        _InvViewStrength4("Inverse view strength", Vector) = (0,0,0,0)
        _RimAreaMultiplier4("Body rim scale", Vector) = (1,1,1,1)
        _RimStrength4("Body rim", Vector) = (0,0,0,0)
        _RimAreaMultiplier("Rim scale", Float) = 1
        _RimAreaLeveler("Rim level", Float) = 0
        _RimStrength("Rim", Float) = 0
        _SpecDirMultiplier("Specular direction", Vector) = (0,0,0,0)
        _SpecTopMultiplier("Top", Float) = 1
        _SpecTopLeveler("Top bias", Float) = 0
        _SpecBotMultiplier("Bottom", Float) = 1
        _SpecBotArea("Bottom area", Float) = 0
        _SpecStrength("Specular strength", Float) = 0
        _SpecStrong("Weapon specular", Float) = 0
        _ShadowStrong("Weapon shadow", Float) = 10
        [HDR] _GlowTint("Glow", Color) = (0,0,0,1)
        _GlowStrength("Glow strength", Float) = 0
        _CodeMultiplyColor("Multiply", Color) = (1,1,1,1)
        _CodeAddColor("Add", Color) = (0,0,0,0)
        _CodeAddRimColor("Rim color", Color) = (0,0,0,0)
        _Cutoff("Cutoff", Float) = 0.5
        _AdditionalLightStrength("Fill", Float) = 1
        _AdditionalLightSharpness("Fill edge", Float) = 5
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
            Blend [_KSrc] [_KDst], One OneMinusSrcAlpha
            Stencil { Ref [_KRef] Comp [_KComp] Pass [_KPass] ReadMask [_KReadMask] WriteMask [_KWriteMask] }
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex vert
            #pragma fragment frag
            #pragma multi_compile _ _ADDITIONAL_LIGHTS
            #pragma multi_compile _ _MAIN_LIGHT_SHADOWS _MAIN_LIGHT_SHADOWS_CASCADE
            #pragma multi_compile_fragment _ _SHADOWS_SOFT
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Lighting.hlsl"
            sampler2D _MainTex, _MaskTex, _SourceTex, _HairSpecTex, _MouthTileTex;
            CBUFFER_START(UnityPerMaterial)
            float4 _Color, _SpecColor, _FakeLightDir;
            float _LightValue, _LightStrong;
            float _StudioShadowStrength;
            float4 _Tint, _TwoSideTint, _EyeTint, _MouthTint, _MouthTileTex_ST;
            float4 _ShadowLightDir, _ShadowTint, _ShadowThreshold4, _ShadowTintR4, _ShadowTintG4, _ShadowTintB4;
            float4 _BaseBrightness4, _ViewLightEdge4, _ViewOffset4, _ViewPower4, _ViewStrength4;
            float4 _InvViewPower4, _InvViewStrength4, _RimAreaMultiplier4, _RimStrength4;
            float4 _SpecDirMultiplier, _GlowTint, _CodeMultiplyColor, _CodeAddColor, _CodeAddRimColor;
            float _KMode, _KClip, _KSrc, _Cutoff, _MaskGSensitivity, _AdjustiveFaceShadow, _AdjustiveHairShadow;
            float _ShadowThreshold, _RimAreaMultiplier, _RimAreaLeveler, _RimStrength;
            float _SpecTopMultiplier, _SpecTopLeveler, _SpecBotMultiplier, _SpecBotArea, _SpecStrength;
            float _SpecStrong, _ShadowStrong, _GlowStrength, _AdditionalLightStrength, _AdditionalLightSharpness;
            CBUFFER_END
            struct Input {float4 pos:POSITION; float3 normal:NORMAL; float4 color:COLOR; float2 uv:TEXCOORD0;};
            struct Vary {float4 pos:SV_POSITION; float2 uv:TEXCOORD0; float3 ws:TEXCOORD1;
                float4 normal:TEXCOORD2; float3 view:TEXCOORD3; float3 ambient:TEXCOORD4; float3 faceDir:TEXCOORD5; float3 halfDir:TEXCOORD6;};
            Vary vert(Input v)
            {
                Vary o;
                o.ws=TransformObjectToWorld(v.pos.xyz);
                o.pos=TransformWorldToHClip(o.ws);
                o.normal=float4(TransformObjectToWorldNormal(v.normal),v.color.a);
                o.uv=v.uv;
                o.view=GetWorldSpaceNormalizeViewDir(o.ws);
                float3 sh=SampleSH(o.normal.xyz);
                o.ambient=sh*(0.3/max(sh.x+sh.y+sh.z,0.3));
                o.faceDir=SafeNormalize(TransformObjectToWorldDir(_ShadowLightDir.xyz,false));
                o.halfDir=SafeNormalize(o.view+GetMainLight().direction);
                return o;
            }
            float4 frag(Vary i, FRONT_FACE_TYPE side:FRONT_FACE_SEMANTIC):SV_Target
            {
                int mode=(int)_KMode;
                float4 tex=tex2D(_MainTex,i.uv);
                if (_KClip>0.5) clip(tex.a-_Cutoff);
                float4 base=tex*_Tint;
                if (mode==6) return base;
                Light main=GetMainLight();
                float3 C=main.color;
                float hi=max(max(C.r,C.g),C.b), lo=min(min(C.r,C.g),C.b);
                float3 n=C/max(hi,0.0001);
                float3 T=lerp(n,1.0,0.25);
                float3 D=lerp(1.0,0.5*n,saturate((hi-lo)/max(hi,0.0001)*0.88));
                float I=hi*0.85+0.15,J=(hi+lo)*0.5;
                float3 L=main.direction;
                bool back=IS_FRONT_VFACE(side,false,true) && (mode==0 || mode==1);
                float3 N=back ? -i.normal.xyz : i.normal.xyz;
                float v=dot(N,i.view), d=dot(N,L), r=1-v;
                float4 M=tex2D(_MaskTex,i.uv);
                float m=1-2*M.g + M.r*(mode==1 ? _AdjustiveHairShadow : (mode==2 ? _AdjustiveFaceShadow : 0));
                float3 q=M.a-float3(0.25,0.5,0.75);
                float4 W=float4(-floor(q.x),-floor(q.y)*ceil(q.x),-floor(q.z)*ceil(q.y),ceil(q.z));
                float h=mode==0?dot(_ShadowThreshold4,W):_ShadowThreshold;
                float3 B=D*(mode==0?float3(dot(_ShadowTintR4,W),dot(_ShadowTintG4,W),dot(_ShadowTintB4,W)):_ShadowTint.rgb);
                float x=0.77*v+(mode==2?dot(N,i.faceDir):d)+m*_MaskGSensitivity-(0.15*(1-J)+h);
                float shadow=saturate(-x*(mode==1?20:(mode==2?2:10)));
                float3 fill=0;
                #if defined(_ADDITIONAL_LIGHTS)
                for (uint k=0;k<(uint)GetAdditionalLightsCount();++k)
                {
                    Light light=GetAdditionalLight(k,i.ws);
                    float u=dot(light.direction,N);
                    float bias=(mode==3||mode==4)?0:(mode==0?m*_MaskGSensitivity:m);
                    fill+=light.color*light.distanceAttenuation*saturate(u+(u+bias)*_AdditionalLightSharpness);
                }
                #endif
                fill*=_AdditionalLightStrength;
                float3 shade=lerp(T,B,shadow)*I+i.ambient+fill;
                float3 ramp=(0.3+0.4*saturate(4*d+0.25))*T;
                float rim=saturate(r*_RimAreaMultiplier-_RimAreaLeveler)*i.normal.w*_RimStrength;
                float3 result=base.rgb*(shade+rim*I*ramp);
                if (mode==0)
                {
                    float f=dot(_RimAreaMultiplier4,W), edge=dot(_ViewLightEdge4,W);
                    rim=saturate(r*f-max(f-1,0))*i.normal.w*dot(_RimStrength4,W);
                    float y=saturate(pow(saturate(dot(N,SafeNormalize(i.view+L*dot(_ViewOffset4,W)))),dot(_ViewPower4,W))+m*_MaskGSensitivity);
                    float z=saturate(pow(saturate(r),dot(_InvViewPower4,W))+m*_MaskGSensitivity);
                    float bright=dot(_BaseBrightness4,W)+lerp(y,saturate(10*(y-0.5)),edge)*dot(_ViewStrength4,W)
                                 +lerp(z,min(4000*z,1),edge)*dot(_InvViewStrength4,W);
                    result=base.rgb*(shade+rim*I*ramp+bright*T)+M.b*_GlowStrength*_GlowTint.rgb;
                }
                if (mode==1)
                {
                    float4 S=tex2D(_HairSpecTex,i.uv);
                    float3 Q=2*S.xyz-1;
                    float t=dot(SafeNormalize(TransformObjectToWorldDir(Q,false)),i.halfDir)+dot(Q,_SpecDirMultiplier.xyz);
                    float top=(1-t)*_SpecTopMultiplier-_SpecTopLeveler;
                    float b=max(t,-_SpecBotArea)+_SpecBotArea;
                    float spec=max((t>=0?top:b*b*_SpecBotMultiplier)-(1-S.a),0)*_SpecStrength*saturate(5*x-0.5);
                    result+=base.rgb*spec*I*ramp+M.b*_GlowStrength*_GlowTint.rgb;
                }
                if (back) result=base.rgb*_TwoSideTint.rgb*(0.5+0.33*d)*B;
                if (mode==3)
                {
                    float4 mouth=tex2D(_MouthTileTex,i.uv*_MouthTileTex_ST.xy+_MouthTileTex_ST.zw)*_MouthTint;
                    base=all(i.uv<=0.25)?mouth:tex*_EyeTint;
                    result=base.rgb*T*I+fill;
                    r=0;
                }
                if (mode==4) result=base.rgb*T*I;
                if (mode==5)
                {
                    float2 P=tex2D(_SourceTex,i.uv).rg;
                    float nd=dot(N,SafeNormalize(i.view+_FakeLightDir.xyz));
                    float mixValue=saturate((saturate(nd-h)-saturate(2*P.g-1-h))*_ShadowStrong);
                    float3 spec=saturate((P.r*v-_LightValue)*_LightStrong)*_SpecStrong*I*_SpecColor.rgb*T;
                    result=tex.rgb*_Color.rgb*(lerp(B,T,mixValue)*I+i.ambient+fill+spec);
                    base.a=1; r=0.70710678;
                }
                if (mode==7) result=base.rgb*T*I;
                #if defined(_MAIN_LIGHT_SHADOWS) || defined(_MAIN_LIGHT_SHADOWS_CASCADE)
                result*=lerp(1,MainLightRealtimeShadow(TransformWorldToShadowCoord(i.ws)),_StudioShadowStrength);
                #endif
                // Opaque outfits can store a material mask in the texture's alpha channel.
                return float4(result*_CodeMultiplyColor.rgb+_CodeAddColor.rgb+r*r*_CodeAddRimColor.rgb,_KSrc==1?1:base.a);
            }
            ENDHLSL
        }
        Pass
        {
            Name "KivotosInk"
            Tags { "LightMode"="KivotosInk" }
            Cull Front
            ZWrite Off
            ZTest LEqual
            HLSLPROGRAM
            #pragma vertex InkVertex
            #pragma fragment InkColor
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            float _KMode, _KClip, _Cutoff, _InkWidth;
            sampler2D _MainTex;
            struct Edge {float4 position:SV_POSITION;float2 uv:TEXCOORD0;};
            Edge InkVertex(float4 p:POSITION,float3 normal:NORMAL,float2 uv:TEXCOORD0)
            {
                Edge e;
                e.position=TransformObjectToHClip(p.xyz);
                float2 n=TransformWorldToViewDir(TransformObjectToWorldNormal(normal)).xy;
                e.position.xy+=n*rsqrt(max(dot(n,n),.01))*_InkWidth*e.position.w*2/_ScaledScreenParams.xy;
                e.uv=uv;
                return e;
            }
            half4 InkColor(Edge e):SV_Target
            {
                if(_KMode>2.5 && _KMode!=5) discard;
                half4 c=tex2D(_MainTex,e.uv);
                if(_KClip>.5)clip(c.a-_Cutoff);
                return half4(c.rgb*.08+half3(.022,.013,.032),1);
            }
            ENDHLSL
        }
        UsePass "Universal Render Pipeline/Lit/ShadowCaster"
    }
}
