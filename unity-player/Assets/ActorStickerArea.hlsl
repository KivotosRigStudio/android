#ifndef KIVOTOS_ACTOR_STICKER_AREA_INCLUDED
#define KIVOTOS_ACTOR_STICKER_AREA_INCLUDED

// Average premultiplied linear samples before returning straight RGBA to PNG.
float4 KrsStraightSticker(float4 pixel)
{
    return pixel.a > 0.0001f ? float4(pixel.rgb / pixel.a, pixel.a) : 0.0f;
}

#endif
