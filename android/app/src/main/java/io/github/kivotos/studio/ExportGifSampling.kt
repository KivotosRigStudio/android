package io.github.kivotos.studio

import kotlin.math.roundToInt

private const val MAX_GIF_SAMPLES=250_000

internal val ExportOptions.gifCutoff:Int
    get()=if(background ushr 24==0)cutoff.coerceIn(1,255) else 0

internal fun gifKeyframes(count:Int):IntArray {
    val size=minOf(count,5)
    return IntArray(size){i->if(size==1)0 else (i.toDouble()*(count-1)/(size-1)).roundToInt()}
}

/** Stratify over visible pixels, not empty canvas area. Vary phase between keyframes. */
private fun sampleVisible(frame:IntArray,dest:IntArray,start:Int,limit:Int,cutoff:Int,phase:Double):Int {
    var visible=0
    if(cutoff==0)visible=frame.size else for(i in frame.indices){
        if(i and 0x3fff==0)exportCheckpoint()
        if(frame[i] ushr 24>=cutoff)visible++
    }
    if(visible==0)return start
    val count=minOf(visible,limit)
    val stride=visible.toDouble()/count
    var seen=0
    var used=0
    var next=(stride*phase).toInt()
    for(i in frame.indices){
        if(i and 0x3fff==0)exportCheckpoint()
        val color=frame[i]
        if(color ushr 24<cutoff)continue
        if(seen++==next){
            dest[start+used++]=color
            if(used==count)break
            next=(stride*(used+phase)).toInt()
        }
    }
    return start+used
}

internal fun balancedGifColors(grid:SampleGrid,capture:(Int)->IntArray):IntArray {
    val frames=gifKeyframes(grid.count)
    val options=grid.options
    val per=minOf(MAX_GIF_SAMPLES/frames.size,options.width*options.height)
    val colors=IntArray(per*frames.size)
    var used=0
    for((n,index) in frames.withIndex()){
        exportCheckpoint()
        val pixels=capture(index)
        used=sampleVisible(pixels,colors,used,per,options.gifCutoff,(n+.5)/frames.size)
    }
    return if(used==colors.size)colors else colors.copyOf(used)
}

internal fun fallbackGifColors(pixels:IntArray,cutoff:Int):IntArray=fallbackGifColors(pixels,cutoff,-1)

internal fun fallbackGifColors(pixels:IntArray,cutoff:Int,requiredPixel:Int):IntArray {
    val colors=IntArray(minOf(MAX_GIF_SAMPLES,pixels.size))
    // Keep a witness when the new colour would fall between spatial samples.
    val start=if(requiredPixel>=0 && pixels.size>MAX_GIF_SAMPLES){
        colors[0]=pixels[requiredPixel]
        1
    }else 0
    val used=sampleVisible(pixels,colors,start,colors.size-start,cutoff,.5)
    return if(used==colors.size)colors else colors.copyOf(used)
}
