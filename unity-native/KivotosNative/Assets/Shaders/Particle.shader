Shader "Kivotos/Particle"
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
        _Texture("Texture",2D)="white"{}
        _Tex_MainRGB("Fire map",2D)="white"{}
        _Tex_DistortRG("Two-channel distortion",2D)="black"{}
        _Step_Value("Color threshold",Float)=0
        _Multiply_G("G gain",Float)=1
        _Dis_Power_X("Displace X",Float)=0
        _Dis_Power_Y("Displace Y",Float)=0
        _R_Tilingxy_Offsetzw("R ST",Vector)=(1,1,0,0)
        _G_Tilingxy_Offsetzw("G ST",Vector)=(1,1,0,0)
        _RDistort_Speed_X("R speed X",Float)=0
        _RDistort_Speed_Y("R speed Y",Float)=0
        _RDistort_Power_X("R power X",Float)=0
        _RDistort_Power_Y("R power Y",Float)=0
        _GDistort_Speed_X("G speed X",Float)=0
        _GDistort_Speed_Y("G speed Y",Float)=0
        _GDistort_Power_X("G power X",Float)=0
        _GDistort_Power_Y("G power Y",Float)=0
        _GDistort_invert("Invert G",Float)=0
        _Custom_Data_RDistort_Power_Use("R power data",Float)=0
        _Custom_Data_GDistort_Power_Use("G power data",Float)=0
        _Mask_RDistort_Use("Distort mask R",Float)=0
        _Mask_GDistort_Use("Distort mask G",Float)=0
        _Main_Distort_Use("Distort main R",Float)=0
        _MainTex("Main",2D)="white"{}
        _Tex_Main("Main texture",2D)="white"{}
        _Tex_Mask("Mask",2D)="white"{}
        _Tex_Distort("Distortion",2D)="black"{}
        _Main_TexRGBA("Smoke",2D)="white"{}
        [HDR] _Color("Color",Color)=(1,1,1,1)
        [HDR] _MainColor("Smoke color",Color)=(1,1,1,1)
        [HDR] _GColor("Gradient",Color)=(1,1,1,1)
        _GColor_Sharpness("Gradient contrast",Float)=1
        _GDisappear_Offset("Gradient offset",Float)=0
        [HDR] _RColor("Smoke tint",Color)=(1,1,1,1)
        _FlowTexRGB("Flow",2D)="gray"{}
        _MainTexRGBA("Smoke flow atlas",2D)="white"{}
        _FlowSpeed("Flow speed",Float)=0
        _Flowspeed_Data_Use("Flow data",Float)=0
        _Shadow_Value_Data_Use("Shadow data",Float)=0
        _Shadow_Value("Shadow value",Float)=0
        _Shadow_Color_Multiply("Shadow color",Float)=0
        _Shadow_Glow_Value("Shadow falloff",Float)=1
        _BStep_Glow_Value("B falloff",Float)=1
        _GColor_Glow_Value("G falloff",Float)=1
        _BDisappear_Offset("B offset",Float)=0
        _BCustom_Data_Use("B data",Float)=0
        _GCustom_Data_Use("G data",Float)=0
        _Color_Custom_Data_Use("Color data",Float)=0
        _Custom_Data_Mask_Offset_Use("Mask data",Float)=0
        _Custom_Data_Distort_Power_Use("Distortion data",Float)=0
        _Mutiply("Smoke gain",Float)=1
        _Multiply("Multiplier",Float)=1
        _RGBRGBA("Alpha channel",Float)=1
        _Main_Texture_No("Ignore RGB",Float)=0
        _Custom_Data_Offset_Use("UV custom data",Float)=0
        _Custom_Data_MainMask_Offset_Use("Mask custom data",Float)=0
        _Custom_Data_Main_Offset_Use("Custom offset",Float)=0
        _Main_Speed_X("Pan X",Float)=0
        _Main_Speed_Y("Pan Y",Float)=0
        _Mask_Speed_X("Mask X",Float)=0
        _Mask_Speed_Y("Mask Y",Float)=0
        _Dis_Speed_X("Distortion X",Float)=0
        _Dis_Speed_Y("Distortion Y",Float)=0
        _Distortion_Power_X("Power X",Float)=0
        _Distortion_Power_Y("Power Y",Float)=0
        _Main_Distortion_Use("Distort main",Float)=0
        _Mask_Distortion_Use("Distort mask",Float)=0
        _SoftParticlesN("Soft near",Float)=0
        _SoftParticlesInvFN("Soft range",Float)=0
        _Step_Scroll_Use("Scroll",Float)=0
        _Step_Custom_DataVertex_color_Use("Alpha step",Float)=0
        _Step_Power("Step",Float)=0
        _Vertex_Alpha_Use("Vertex alpha",Float)=0
    }
    SubShader
    {
        Tags { "RenderPipeline"="UniversalPipeline" "RenderType"="Transparent" "Queue"="Transparent" }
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

            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/DeclareDepthTexture.hlsl"
            sampler2D _FlowTexRGB, _MainTexRGBA, _Tex_MainRGB, _Tex_DistortRG;
            sampler2D _Texture,_MainTex,_Tex_Main,_Tex_Mask,_Tex_Distort,_Main_TexRGBA;
            float _StudioTime;
            CBUFFER_START(UnityPerMaterial)
            float4 _Tex_MainRGB_ST,_R_Tilingxy_Offsetzw,_G_Tilingxy_Offsetzw;
            float _Step_Value,_Multiply_G,_Dis_Power_X,_Dis_Power_Y;
            float _RDistort_Speed_X,_RDistort_Speed_Y,_RDistort_Power_X,_RDistort_Power_Y;
            float _GDistort_Speed_X,_GDistort_Speed_Y,_GDistort_Power_X,_GDistort_Power_Y;
            float _GDistort_invert,_Custom_Data_RDistort_Power_Use,_Custom_Data_GDistort_Power_Use;
            float _Mask_RDistort_Use,_Mask_GDistort_Use,_Main_Distort_Use;
            float4 _Color, _Texture_ST, _Tex_Main_ST, _Tex_Mask_ST, _Tex_Distort_ST, _Main_TexRGBA_ST;
            float4 _MainColor, _GColor, _RColor, _FlowTexRGB_ST;
            float _FlowSpeed, _Flowspeed_Data_Use, _Shadow_Value_Data_Use, _Shadow_Value, _Shadow_Color_Multiply;
            float _Shadow_Glow_Value, _BStep_Glow_Value, _GColor_Glow_Value, _BDisappear_Offset;
            float _BCustom_Data_Use, _GCustom_Data_Use, _Color_Custom_Data_Use, _Mutiply;
            float _Custom_Data_Mask_Offset_Use, _Custom_Data_Distort_Power_Use;
            float _KMode, _KSrc, _Multiply, _RGBRGBA, _Main_Texture_No, _GColor_Sharpness, _GDisappear_Offset;
            float _Custom_Data_Offset_Use, _Custom_Data_MainMask_Offset_Use, _Custom_Data_Main_Offset_Use;
            float _Main_Speed_X,_Main_Speed_Y,_Mask_Speed_X,_Mask_Speed_Y,_Dis_Speed_X,_Dis_Speed_Y;
            float _Distortion_Power_X,_Distortion_Power_Y,_Main_Distortion_Use,_Mask_Distortion_Use;
            float _SoftParticlesN,_SoftParticlesInvFN, _Step_Scroll_Use, _Step_Custom_DataVertex_color_Use, _Step_Power, _Vertex_Alpha_Use;
            CBUFFER_END
            struct Input {float4 pos:POSITION; float4 color:COLOR; float4 uv:TEXCOORD0; float4 data:TEXCOORD1; float4 second:TEXCOORD2;};
            struct Vary { float4 pos:SV_POSITION; float4 color:COLOR; float4 uv:TEXCOORD0; float4 data:TEXCOORD1; float4 second:TEXCOORD2; };
            Vary vert(Input v)
            {
                Vary o;
                o.pos=TransformObjectToHClip(v.pos.xyz); o.color=v.color; o.uv=v.uv; o.data=v.data; o.second=v.second; return o;
            }
            float4 frag(Vary i):SV_Target
            {
                int mode=(int)_KMode;
                float2 uv=i.uv.xy;
                float4 V=i.color;
                if (mode==12)
                {
                    float2 duv=TRANSFORM_TEX(uv,_Tex_Distort)+_StudioTime*float2(_Dis_Speed_X,_Dis_Speed_Y);
                    float2 power=_Custom_Data_Distort_Power_Use!=0?i.second.xy:float2(_Dis_Power_X,_Dis_Power_Y);
                    float2 fireUV=TRANSFORM_TEX(uv,_Tex_MainRGB)+tex2D(_Tex_Distort,duv).r*power;
                    fireUV+=_StudioTime*float2(_Main_Speed_X,_Main_Speed_Y)+i.data.zw*_Custom_Data_Main_Offset_Use;
                    float3 fire=tex2D(_Tex_MainRGB,fireUV).rgb;
                    float cut=_Step_Scroll_Use!=0?i.data.x:_Step_Value;
                    float opacity=saturate(fire.b*float(fire.r>cut)*V.a*_Multiply);
                    clip(opacity-.09);
                    return float4(_Color.rgb*V.rgb*_Multiply*(fire.g>cut?_Multiply_G*i.data.y:1),opacity);
                }
                if (mode==11 || mode==13)
                {
                    float4 custom=i.data*_Custom_Data_MainMask_Offset_Use;
                    float2 mainUV=TRANSFORM_TEX(uv,_Tex_Main)+_StudioTime*float2(_Main_Speed_X,_Main_Speed_Y)+custom.xy;
                    float2 maskUV=TRANSFORM_TEX(uv,_Tex_Mask)+_StudioTime*float2(_Mask_Speed_X,_Mask_Speed_Y)+custom.zw;
                    if (mode==13)
                    {
                        float2 rg=uv*_R_Tilingxy_Offsetzw.xy+_R_Tilingxy_Offsetzw.zw+_StudioTime*float2(_RDistort_Speed_X,_RDistort_Speed_Y);
                        float2 gg=uv*_G_Tilingxy_Offsetzw.xy+_G_Tilingxy_Offsetzw.zw+_StudioTime*float2(_GDistort_Speed_X,_GDistort_Speed_Y);
                        float g=tex2D(_Tex_DistortRG,gg).g;
                        float2 dg=(_GDistort_invert!=0?1-g:g)*(float2(_GDistort_Power_X,_GDistort_Power_Y)+i.second.zw*_Custom_Data_GDistort_Power_Use);
                        float2 dr=tex2D(_Tex_DistortRG,rg+dg).r*(float2(_RDistort_Power_X,_RDistort_Power_Y)+i.second.xy*_Custom_Data_RDistort_Power_Use);
                        mainUV+=dr*_Main_Distort_Use;
                        maskUV+=dg*_Mask_GDistort_Use+dr*_Mask_RDistort_Use;
                    }
                    float4 tex=tex2D(_Tex_Main,mainUV);
                    float3 stencil=tex2D(_Tex_Mask,maskUV).rgb;
                    float3 intensity=_RGBRGBA!=0?tex.aaa:tex.rgb;
                    float3 factor=mode==11?intensity*stencil.r:tex.a*stencil;
                    float alpha=stencil.r*intensity.r*V.a*V.a*_Color.a*_Multiply;
                    return float4(tex.rgb*factor*V.rgb*_Color.rgb*_Multiply,saturate(alpha));
                }
                float2 added=i.data.xy*_Custom_Data_Offset_Use;
                float4 main=tex2D(_Texture, TRANSFORM_TEX(uv,_Texture)+added);
                if (mode==1) return float4(main.rgb*V.rgb*_Color.rgb*V.a*main.a,1);
                if (mode==5)
                {
                    float2 offset=_Custom_Data_MainMask_Offset_Use!=0 ? i.data.xy : 0;
                    float4 t=tex2D(_Tex_Main,TRANSFORM_TEX(uv,_Tex_Main)+offset);
                    float3 tint=_Color.rgb*_Multiply*V.rgb*(_Main_Texture_No!=0?1:t.rgb);
                    return float4(lerp(1,tint,V.a*(_RGBRGBA!=0?t.a:t.r)),1);
                }
                if (mode==6) main=tex2D(_MainTex,uv);
                if (mode>=7)
                {
                    float4 smoke;
                    float2 pan=_StudioTime*float2(_Main_Speed_X,_Main_Speed_Y);
                    if (mode>=9)
                    {
                        float2 flow=tex2D(_FlowTexRGB,TRANSFORM_TEX(uv,_FlowTexRGB)).rg*2-1;
                        flow*=(_Flowspeed_Data_Use!=0 ? i.data.y : _FlowSpeed);
                        float p=frac(_StudioTime*0.5), q=frac(_StudioTime*0.5+0.5);
                        smoke=lerp(tex2D(_MainTexRGBA,uv-flow*q),tex2D(_MainTexRGBA,uv-flow*p),abs(1-2*q));
                    }
                    else if (mode==8) smoke=tex2D(_Tex_Main,TRANSFORM_TEX(uv,_Tex_Main)+pan+i.data.xy*_Custom_Data_Main_Offset_Use);
                    else smoke=tex2D(_Main_TexRGBA,TRANSFORM_TEX(uv,_Main_TexRGBA)+(_Custom_Data_MainMask_Offset_Use!=0?i.data.xy:pan));
                    bool blur=mode==8||mode==10;
                    float b=_BCustom_Data_Use!=0 ? (mode==8 && _Step_Custom_DataVertex_color_Use!=0 ? 1-V.a : i.data.w) : _BDisappear_Offset;
                    float g=_GCustom_Data_Use!=0 ? i.data.z : _GDisappear_Offset;
                    float delta=b-smoke.b-(_Shadow_Value_Data_Use!=0?i.data.x:_Shadow_Value);
                    float shade=lerp(smoke.r,_Shadow_Color_Multiply,blur?saturate(delta*_Shadow_Glow_Value):float(delta>0));
                    float4 color=mode==7?_MainColor:_RColor;
                    float3 grad=_Color_Custom_Data_Use!=0?i.second.xyz:_GColor.rgb;
                    float3 rgb=lerp(shade*V.rgb*color.rgb,grad,saturate((smoke.g-g)*(mode==8?_GColor_Glow_Value:_GColor_Sharpness)));
                    float a=(blur?saturate((smoke.b-b)*_BStep_Glow_Value):float(smoke.b>b))*smoke.a*color.a;
                    a*=(_Vertex_Alpha_Use!=0 && mode==8)?1:V.a;
                    return float4(rgb,a)*(mode==7?_Multiply:_Mutiply);
                }
                float mask=1;
                if (mode>=2 && mode<=4)
                {
                    float2 duv=TRANSFORM_TEX(uv,_Tex_Distort)+_StudioTime*float2(_Dis_Speed_X,_Dis_Speed_Y);
                    float2 dis=tex2D(_Tex_Distort,duv).rg*(float2(_Distortion_Power_X,_Distortion_Power_Y)+_Custom_Data_Distort_Power_Use*i.second.xy);
                    float4 custom=i.data*_Custom_Data_MainMask_Offset_Use;
                    float2 mainUV=TRANSFORM_TEX(uv,_Tex_Main)+_StudioTime*float2(_Main_Speed_X,_Main_Speed_Y)+custom.xy+dis*_Main_Distortion_Use;
                    float2 maskUV=TRANSFORM_TEX(uv,_Tex_Mask)+_StudioTime*float2(_Mask_Speed_X,_Mask_Speed_Y)+custom.zw+dis*_Mask_Distortion_Use;
                    main=tex2D(_Tex_Main,mainUV+i.data.zw*_Custom_Data_Main_Offset_Use);
                    if(mode==3) maskUV+=i.second.xy*_Custom_Data_Mask_Offset_Use;
                    mask=tex2D(_Tex_Mask,maskUV).r;
                    if (mode==3)
                    {
                        float threshold=_Step_Scroll_Use!=0 ? (_Step_Custom_DataVertex_color_Use!=0 ? 1-V.a : i.data.x) : _Step_Power;
                        mask=step(threshold,mask);
                        if (_Vertex_Alpha_Use!=0) V.a=1;
                    }
                }
                float a=(_RGBRGBA!=0 ? main.a : main.r)*mask;
                float3 rgb=(mode==0 && _Main_Texture_No!=0 ? 1 : main.rgb)*_Color.rgb*V.rgb*_Multiply;
                if (_KSrc==1) rgb*=(mode==2||mode==4) ? main.a*mask : a;
                float opacity=a*V.a*_Multiply;
                if (mode==2||mode==4) opacity*=V.a;
                if (_KSrc==1) opacity*=_Color.a;
                float4 outputColor=float4(rgb,saturate(opacity));
                if (_SoftParticlesN>0 || _SoftParticlesInvFN>0)
                {
                    float sceneZ=LinearEyeDepth(SampleSceneDepth(GetNormalizedScreenSpaceUV(i.pos)),_ZBufferParams);
                    float eyeZ=LinearEyeDepth(i.pos.z,_ZBufferParams);
                    outputColor*=saturate((sceneZ-eyeZ-_SoftParticlesN)*_SoftParticlesInvFN);
                }
                return outputColor;
            }
            ENDHLSL
        }

    }
}
