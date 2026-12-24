Shader "Kivotos/Screen"
{
    SubShader
    {
        Tags { "RenderPipeline"="UniversalPipeline" }
        Pass
        {
            Cull Off ZWrite Off ZTest Always
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex Vert
            #pragma fragment Draw
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            #include "Packages/com.unity.render-pipelines.core/Runtime/Utilities/Blit.hlsl"
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/DeclareDepthTexture.hlsl"
            float4 _StudioFilter, _StudioGrade, _StudioFocus, _StudioGlow, _StudioGlowColor;
            float4 _StudioOptics, _StudioGlass, _StudioRing, _StudioRim;
            float4 _StudioShadows, _StudioHighlights, _StudioSoft;
            float4 _StudioBlur, _StudioSignal, _StudioLevels, _StudioLow, _StudioHigh;
            float _StudioTime, _StudioGrid;
            half4 ReadFrame(float2 uv)
            {
                return SAMPLE_TEXTURE2D_X(_BlitTexture,sampler_LinearClamp,uv);
            }
            half4 Draw(Varyings input):SV_Target
            {
                float2 uv=input.positionCS.xy/_ScaledScreenParams.xy;
                float2 lens=uv-_StudioGlass.xy;
                uv=_StudioGlass.xy+lens*(1+dot(lens,lens)*_StudioOptics.x*_StudioOptics.yz)/max(.1,_StudioOptics.w);
                float2 ray=uv-_StudioBlur.xy;
                float2 stepUV=rcp(_ScaledScreenParams.xy);
                if(_StudioSignal.x!=0)
                {
                    float band=floor(uv.y*92);
                    float flicker=frac(sin(dot(float2(band,floor(_StudioTime*max(1,_StudioSignal.z))),float2(8.39,17.31)))*439.17);
                    uv.x+=(flicker-.5)*_StudioSignal.x*step(1-_StudioSignal.y,flicker);
                }
                half4 c=ReadFrame(uv);
                if(_StudioSoft.x>0)
                {
                    half4 l=ReadFrame(uv-float2(stepUV.x,0));
                    half4 r=ReadFrame(uv+float2(stepUV.x,0));
                    half4 t=ReadFrame(uv-float2(0,stepUV.y));
                    half4 b=ReadFrame(uv+float2(0,stepUV.y));
                    float3 diff=abs(l.rgb-r.rgb)+abs(t.rgb-b.rgb);
                    float edge=saturate((max(diff.r,max(diff.g,diff.b))-.12)*3);
                    c=lerp(c,(l+r+t+b+4*c)*.125,edge);
                }
                if(_StudioFocus.z>0 || _StudioGlow.x>0)
                {
                    float power=0;
                    if(_StudioFocus.z>0)
                    {
                        float d=LinearEyeDepth(SampleSceneDepth(uv),_ZBufferParams);
                        power=(_StudioFocus.w>0)?saturate(abs(d-_StudioFocus.w)/max(d,.01)):
                            saturate((d-_StudioFocus.x)/max(.01,_StudioFocus.y-_StudioFocus.x));
                    }
                    float2 radius=stepUV*max(1.5+_StudioGlow.z*5,power*_StudioFocus.z);
                    half4 a=ReadFrame(uv+radius*float2(.87,.5));
                    half4 b=ReadFrame(uv+radius*float2(-.5,.87));
                    half4 d=ReadFrame(uv+radius*float2(-.87,-.5));
                    half4 e=ReadFrame(uv+radius*float2(.5,-.87));
                    c=lerp(c,(a+b+d+e+c)*.2,power);
                    half3 bright=max(a.rgb-_StudioGlow.y,0)+max(b.rgb-_StudioGlow.y,0)+
                        max(d.rgb-_StudioGlow.y,0)+max(e.rgb-_StudioGlow.y,0);
                    c.rgb+=bright*_StudioGlow.x*_StudioGlowColor.rgb*.55;
                }
                if(_StudioBlur.z>0 || _StudioSoft.y>0)
                {
                    float2 delta=ray*(_StudioBlur.z+min(_StudioSoft.y*.04,_StudioSoft.z))*saturate(length(ray)*2-_StudioBlur.w);
                    [unroll] for(int i=1;i<6;i++)c+=ReadFrame(uv-delta*(i*.2));
                    c/=6;
                }
                if(_StudioSignal.w>0)
                {
                    float2 delta=ray*_StudioSignal.w;
                    c.r=ReadFrame(uv+delta).r;
                    c.b=ReadFrame(uv-delta).b;
                }
                c.rgb*=_StudioFilter.rgb*_StudioGrade.x;
                float L=dot(c.rgb,float3(.2126,.7152,.0722));
                c.rgb=lerp(L.xxx,c.rgb,_StudioGrade.z);
                c.rgb=(c.rgb-.18)*_StudioGrade.y+.18;
                if(_StudioGrade.w!=0)
                {
                    float3 axis=float3(.57735,.57735,.57735);
                    float cosine=cos(_StudioGrade.w);
                    c.rgb=c.rgb*cosine+cross(axis,c.rgb)*sin(_StudioGrade.w)+axis*dot(axis,c.rgb)*(1-cosine);
                }
                c.rgb*=lerp(_StudioShadows.rgb,_StudioHighlights.rgb,saturate(L+_StudioSoft.w))*2;
                if(_StudioGlow.w!=0)
                    c.rgb+=_StudioGlow.w*.08*(frac(sin(dot(floor(uv*_ScaledScreenParams.xy),float2(5.23,13.79))+floor(_StudioTime*24))*19722.14)-.5);
                if(_StudioRing.z>0)
                {
                    float2 edge=(uv-_StudioRing.xy)*2;
                    float falloff=smoothstep(1-_StudioRing.w,.999+_StudioRing.w,dot(edge,edge));
                    c.rgb=lerp(c.rgb,_StudioRim.rgb,saturate(falloff*_StudioRing.z*2));
                }
                if(_StudioLevels.x>0)
                {
                    float luminance=dot(c.rgb,float3(.2126,.7152,.0722));
                    half3 mapped=lerp(_StudioLow.rgb,_StudioHigh.rgb,step(_StudioLevels.y,luminance));
                    c.rgb=lerp(c.rgb,mapped,_StudioLevels.x);
                }
                c.rgb=lerp(c.rgb,1-saturate(c.rgb),_StudioLevels.z);
                c.rgb=lerp(c.rgb,step(0,_StudioLevels.w),abs(_StudioLevels.w));
                if(_StudioGrid>0)
                {
                    float depth=SampleSceneDepth(uv);
                    #if !UNITY_REVERSED_Z
                        depth=lerp(UNITY_NEAR_CLIP_VALUE,1,depth);
                    #endif
                    float3 rayWS=ComputeWorldSpacePosition(uv,depth,UNITY_MATRIX_I_VP)-_WorldSpaceCameraPos;
                    float t=-_WorldSpaceCameraPos.y/(abs(rayWS.y)<1e-5?1e-5:rayWS.y);
                    float2 pos=_WorldSpaceCameraPos.xz+t*rayWS.xz;
                    float2 cell=pos*4;
                    float2 d=abs(frac(cell+.5)-.5)/max(fwidth(cell),1e-4);
                    float gridLine=1-saturate(min(d.x,d.y));
                    float visible=step(0,t)*step(t,1)*(1-smoothstep(1,4,length(pos)));
                    c.rgb=lerp(c.rgb,half3(.12,.34,.51),gridLine*visible*.47);
                }
                return c;
            }
            ENDHLSL
        }
    }
}
