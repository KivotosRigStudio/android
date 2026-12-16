using System;

namespace Kivotos
{
    // A 2x render is bounded before multiplying. This covers 1280x720
    // (4× samples), at most 28.125 MiB RGBAHalf + 14.063 MiB 4-byte depth
    // for the larger destination itself. URP can additionally allocate intermediates.
    internal static class ActorStickerArea
    {
        internal const int Scale = 2;
        const long MaxBasePixels = 1280L * 720L;
        internal static bool Fits(int width, int height, int maxTextureSize) =>
            width > 0 && height > 0 && maxTextureSize >= Scale &&
            width <= maxTextureSize / Scale && height <= maxTextureSize / Scale &&
            (long)width * height <= MaxBasePixels;

        // Base center crop expressed in 2x source texels. Odd differences
        // are intentional: a half base pixel is an exact high-res texel.
        internal static int CropOrigin(int baseLength, int outputLength)
        {
            if (outputLength < 1 || baseLength < outputLength) throw new ArgumentOutOfRangeException(nameof(outputLength));
            return baseLength - outputLength;
        }
    }
}
