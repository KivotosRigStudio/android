package io.github.kivotos.studio

internal fun vp8ColorLuma(pixel:Int,ignoreInvisible:Boolean):Int {
    if(ignoreInvisible && pixel ushr 24==0)return 16
    val r=pixel ushr 16 and 255
    val g=pixel ushr 8 and 255
    val b=pixel and 255
    return ((66*r+129*g+25*b+128) shr 8)+16
}

/** A 4:2:0 sample represents a 2×2 neighborhood. In the straight-ARGB
 * transparent export, invisible neighbors contribute no color; partially
 * covered neighbors contribute in proportion to their coverage.
 * This does not change the independently encoded alpha plane. */
internal fun vp8TransparentChroma(pixels:IntArray,width:Int,height:Int,x:Int,y:Int,cb:Boolean):Int {
    var r=0;var g=0;var b=0;var weight=0
    for(row in y until minOf(height,y+2))for(col in x until minOf(width,x+2)){
        val p=pixels[row*width+col]
        val alpha=p ushr 24
        if(alpha==0)continue
        r+=(p ushr 16 and 255)*alpha
        g+=(p ushr 8 and 255)*alpha
        b+=(p and 255)*alpha
        weight+=alpha
    }
    if(weight==0)return 128
    // Keep the BT.601 limited-range coefficients and round one time.
    val numerator=if(cb)-38*r-74*g+112*b else 112*r-94*g-18*b
    return (128+Math.floorDiv(numerator+128*weight,256*weight)).coerceIn(16,240)
}
