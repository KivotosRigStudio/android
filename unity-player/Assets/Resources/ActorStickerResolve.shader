Shader "Hidden/Kivotos/ActorStickerArea"
{
    Properties { _MainTex ("Linear high-resolution sticker", 2D) = "black" {} }
    SubShader
    {
        Cull Off ZWrite Off ZTest Always
        Pass
        {
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex vert_img
            #pragma fragment Frag
            #include "UnityCG.cginc"
            #include "../ActorStickerArea.hlsl"
            sampler2D _MainTex, _StickerWhite;
            float4 _MainTex_TexelSize, _StickerCrop;
            float _StickerScale;
            float4 StickerTap(float2 uv)
            {
                float3 rgb = tex2D(_MainTex, uv).rgb;
                float3 transmission = tex2D(_StickerWhite, uv).rgb - rgb;
                return float4(rgb, saturate(1.0 - dot(transmission, float3(1.0, 1.0, 1.0)) / 3.0));
            }
            float4 Frag(v2f_img input) : SV_Target
            {
                float2 p = input.uv * _StickerCrop.xy + _StickerCrop.zw;
                #if UNITY_UV_STARTS_AT_TOP
                    if (_MainTex_TexelSize.y < 0.0f) p.y = 1.0f - p.y;
                #endif
                if (_StickerScale < 1.5f) return KrsStraightSticker(StickerTap(p));
                float2 d = abs(_MainTex_TexelSize.xy) * 0.5f;
                float4 pixel = (StickerTap(p + float2(-d.x, -d.y)) + StickerTap(p + float2(d.x, -d.y)) +
                    StickerTap(p + float2(-d.x, d.y)) + StickerTap(p + float2(d.x, d.y))) * 0.25f;
                return KrsStraightSticker(pixel);
            }
            ENDHLSL
        }
    }
    Fallback Off
}
