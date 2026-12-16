package io.github.kivotos.studio

import android.graphics.Bitmap
import java.io.*
import java.util.zip.*
import kotlin.math.*

enum class OutputKind(val suffix: String, val mime: String) {
    GIF("gif","image/gif"), PNG("zip","application/zip"), MP4("mp4","video/mp4"), WEBM("webm","video/webm")
}
data class ExportOptions(val kind: OutputKind, val width: Int, val height: Int, val fps: Int, val start: Float,
                         val end: Float, val speed: Float, val background: Int, val cutoff: Int = 128,
                         val quality: String = "均衡", val loop: Boolean = true)

// The renderer checks style.background as well as RGB. A matte that happens
// to match the studio's default colour is still a matte, never a scene.
internal fun RigCamera.forExport(background:String,stageColor:Int):RigCamera {
    if(background=="舞台" && stageColor!=0)return this
    val mode=if(background=="舞台")style.background else background
    return copy(style=style.copy(background=mode,grid=false,shadow=false))
}

internal const val SCREEN_ASPECT = "屏幕"

internal fun android.content.Context.screenExportCrop(): ExportCrop {
    val bounds = requireNotNull(getSystemService(android.view.WindowManager::class.java)).currentWindowMetrics.bounds
    return ExportCrop(bounds.width(), bounds.height(), SCREEN_ASPECT)
}

class ExportCrop(val viewWidth: Int, val viewHeight: Int, aspect: String) {
    private val ratio = when (aspect) {
        "16:9" -> 16.0 / 9
        "4:3" -> 4.0 / 3
        "1:1" -> 1.0
        else -> viewWidth.toDouble() / viewHeight.coerceAtLeast(1)
    }
    val width = min(viewWidth.toDouble(), viewHeight * ratio)
    val height = width / ratio
    val left get() = (viewWidth - width) / 2
    val top get() = (viewHeight - height) / 2
    val zoom get() = (min(viewWidth, viewHeight) / min(width, height)).toFloat()

    fun pixels(longEdge: Int, kind: OutputKind): Pair<Int, Int> {
        val scale = if (longEdge == 0) 1.0 else longEdge / max(width, height)
        fun dimension(v: Double): Int {
            val n = (v * scale).roundToInt().coerceAtLeast(1)
            return if (kind.videoOutput) max(2, n and -2) else n
        }
        return dimension(width) to dimension(height)
    }
}

class SampleGrid(val options: ExportOptions) {
    val fps = if (options.kind == OutputKind.GIF) options.fps.coerceAtMost(50) else options.fps
    val duration = (options.end.toDouble()-options.start)/options.speed
    val centiseconds = max(2,(duration*100).roundToInt())
    private val exact = duration*fps
    // The Float endpoints are rounded before subtraction, even for a short trim late in a clip.
    private val tolerance = min(0.001, options.end.ulp.toDouble()*fps/options.speed)
    val count = if (options.kind == OutputKind.GIF) min(centiseconds/2,max(1,exact.roundToInt()))
        else max(1,ceil(exact - tolerance).toInt())
    val effectiveFps = if(options.kind==OutputKind.GIF) count*100.0/centiseconds else fps.toDouble()
    private fun sourceSeconds(i:Int):Double = options.start.toDouble() + if(options.kind==OutputKind.GIF)
        (options.end.toDouble()-options.start)*i/count else i.toDouble()*options.speed/fps

    fun seconds(i:Int):Float=sourceSeconds(i).toFloat()

    // Seek on the actual encoded grid, not 1 / requestedFps. The cursor is
    // source time and may be between samples after dragging or changing speed.
    internal fun adjacent(time:Float,forward:Boolean):Float {
        var lo=0
        var hi=count
        while(lo<hi){
            val mid=(lo+hi) ushr 1
            val at=seconds(mid)
            if(at<time || forward && at==time)lo=mid+1 else hi=mid
        }
        return seconds((if(forward)lo else lo-1).coerceIn(0,count-1))
    }

    /** Unity's existing CaptureFrame wire limit is integer microseconds.
     * Round the source sample once, before a Float render/preview conversion. */
    internal fun sourceMicros(i:Int):Int {
        val us=(sourceSeconds(i)*1_000_000).roundToLong()
        require(us in 0..Int.MAX_VALUE.toLong()){"时间范围无效"}
        return us.toInt()
    }
    fun delay(i: Int) = ((i+1)*centiseconds.toDouble()/count).roundToInt() - (i*centiseconds.toDouble()/count).roundToInt()
}

internal fun SampleGrid.specLabel(labels:StudioLabels,background:String?=null):String {
    val rate=if(effectiveFps%1==0.0) effectiveFps.toInt().toString()
        else String.format(java.util.Locale.ROOT,"%.1f",effectiveFps)
    val seconds=String.format(java.util.Locale.ROOT,"%.2f",duration)
    return "${options.width} × ${options.height} · $rate FPS · $count ${labels.text("帧")} · $seconds s" +
        (background?.let {" · ${labels.text(it)}"} ?: "")
}

private class GifPalette(pixels: IntArray, cutoff: Int, quality:String) {
    private val limit=if(quality=="快速")128 else 256
    private val mask=if(quality=="快速" || quality!="均衡" && cutoff>0)0xf79e else 0xffff
    val rgb = ByteArray(768)
    private val first=if(cutoff==0)0 else 1
    private val nearest=IntArray(65536){-1}
    private val colors: List<Int>
    val populated get()=colors.isNotEmpty()
    private fun bin(p:Int)=(((p ushr 8) and 0xf800) or ((p ushr 5) and 0x7e0) or ((p ushr 3) and 31)) and mask
    init {
        val counts=IntArray(nearest.size)
        for(i in pixels.indices){
            if(i and 0x3fff==0)exportCheckpoint()
            val p=pixels[i]
            if(p ushr 24>=cutoff)counts[bin(p)]++
        }
        val occupied = counts.indices.filter { counts[it]>0 }
        fun channel(v:Int,shift:Int):Int {
            val mask=if(shift==5)63 else 31
            return ((v ushr shift) and mask)*255/mask
        }
        val shifts=intArrayOf(11,5,0)
        data class Box(val bins: List<Int>) {
            val ranges = shifts.map { shift ->
                bins.maxOf {channel(it,shift)}-bins.minOf {channel(it,shift)}
            }
            val width = ranges.max()
        }
        val boxes = java.util.PriorityQueue<Box>(compareByDescending { it.width })
        if (occupied.isNotEmpty()) boxes.add(Box(occupied))
        while (boxes.size < limit-first && (boxes.peek()?.width ?: 0) > 0) {
            exportCheckpoint()
            val box = boxes.remove()
            val shift = shifts[box.ranges.indexOf(box.width)]
            val sorted = box.bins.sortedBy {channel(it,shift)}
            val half = sorted.sumOf { counts[it].toLong() }/2
            var n = 0L
            var split = 0
            do { n += counts[sorted[split++]] } while (n < half && split < sorted.lastIndex)
            boxes.add(Box(sorted.subList(0,split)))
            boxes.add(Box(sorted.subList(split,sorted.size)))
        }
        // Quantize membership, not the output channels. A flat custom matte
        // must retain its exact RGB rather than snapping to the nearest 565 color.
        val sums=Array(boxes.size){LongArray(4)}
        boxes.forEachIndexed {i,box->for(key in box.bins)nearest[key]=i}
        for(i in pixels.indices){
            if(i and 0x3fff==0)exportCheckpoint()
            val p=pixels[i]
            if(p ushr 24<cutoff)continue
            val values=sums[nearest[bin(p)]]
            values[0]+=(p ushr 16) and 255
            values[1]+=(p ushr 8) and 255
            values[2]+=p and 255
            values[3]++
        }
        nearest.fill(-1)
        colors=sums.map { values ->
            fun average(c:Int)=((values[c]+values[3]/2)/values[3]).toInt()
            (average(0) shl 16) or (average(1) shl 8) or average(2)
        }
        colors.forEachIndexed { i,p -> val j=(i+first)*3; rgb[j]=(p ushr 16).toByte();rgb[j+1]=(p ushr 8).toByte();rgb[j+2]=p.toByte() }
    }
    // Do not retrain on ordinary quantization noise. A new, badly represented
    // colour (even a single pixel) must survive both frame and spatial sampling.
    fun firstMiss(pixels:IntArray,cutoff:Int):Int {
        for(i in pixels.indices){
            if(i and 0x3fff==0)exportCheckpoint()
            val p=pixels[i]
            if(p ushr 24<cutoff)continue
            val c=colors[index(p)-first]
            val dr=((p ushr 16) and 255)-(c ushr 16)
            val dg=((p ushr 8) and 255)-((c ushr 8) and 255)
            val db=(p and 255)-(c and 255)
            if(dr*dr+dg*dg+db*db>64*64)return i
        }
        return -1
    }

    fun index(p: Int): Int {
        val key=bin(p)
        if (nearest[key]<0) {
            val r=(p ushr 16) and 255; val g=(p ushr 8) and 255; val b=p and 255
            var best=Int.MAX_VALUE
            for ((i,c) in colors.withIndex()) {
                val dr=r-(c ushr 16); val dg=g-((c ushr 8) and 255); val db=b-(c and 255)
                val e=dr*dr+dg*dg+db*db
                if (e<best) { best=e; nearest[key]=i+first }
            }
        }
        return nearest[key]
    }
}

private class GifWriter(val out: OutputStream,val o: ExportOptions, samples: IntArray?) {
    private val cutoff=o.gifCutoff
    private val global=samples?.takeIf {it.isNotEmpty()}?.let {GifPalette(it,cutoff,o.quality)}?.takeIf {it.populated}
    private var previousLocal:GifPalette?=null
    private fun palette(pixels:IntArray):GifPalette {
        val shared=global ?: return GifPalette(
            if(o.quality=="均衡")fallbackGifColors(pixels,cutoff) else pixels,cutoff,o.quality)
        val missing=shared.firstMiss(pixels,cutoff)
        if(missing<0)return shared
        previousLocal?.let { if(it.firstMiss(pixels,cutoff)<0)return it }
        // Reuse this capture, never seek Unity again or buffer additional frames.
        return GifPalette(fallbackGifColors(pixels,cutoff,missing),cutoff,o.quality)
            .also {previousLocal=it}
    }
    private fun le(v:Int) { out.write(v);out.write(v ushr 8) }
    init {
        out.write("GIF89a".toByteArray());le(o.width);le(o.height)
        if(global==null)out.write(byteArrayOf(0xf0.toByte(),0,0,0,0,0,0,0,0))
        else {out.write(byteArrayOf(0xf7.toByte(),0,0));out.write(global.rgb)}
        if (o.loop) {
            out.write(byteArrayOf(0x21,0xff.toByte(),11));out.write("NETSCAPE2.0".toByteArray())
            out.write(byteArrayOf(3,1,0,0,0))
        }
    }
    fun frame(pixels:IntArray, delay:Int) {
        val pal=palette(pixels)
        val transparent=cutoff>0
        out.write(byteArrayOf(0x21,0xf9.toByte(),4,if(transparent) 9 else 4));le(delay);le(0)
        out.write(0x2c);le(0);le(0);le(o.width);le(o.height)
        if(pal===global)out.write(0) else {out.write(0x87);out.write(pal.rgb)}
        out.write(8)
        val dictionary = HashMap<Int,Int>(4096)
        var bits=9;var next=258;var pending=0;var used=0
        val block=ByteArray(255);var size=0
        fun flush() { if(size>0) {out.write(size);out.write(block,0,size);size=0} }
        fun byte(v:Int) { block[size++]=v.toByte();if(size==255)flush() }
        fun code(v:Int) { pending=pending or (v shl used);used+=bits;while(used>=8){byte(pending);pending=pending ushr 8;used-=8} }
        fun index(p:Int)=if(transparent && p ushr 24 < cutoff) 0 else pal.index(p)
        code(256)
        var prefix=index(pixels[0])
        for(i in 1 until pixels.size) {
            if(i and 0x1fff==0)exportCheckpoint()
            val ch=index(pixels[i]);val key=(prefix shl 8) or ch;val found=dictionary[key]
            if(found!=null) prefix=found else {
                code(prefix)
                if(next==(1 shl bits) && bits<12)bits++
                if(next<4096)dictionary[key]=next++ else {code(256);dictionary.clear();bits=9;next=258}
                prefix=ch
            }
        }
        code(prefix);if(next==(1 shl bits) && bits<12)bits++
        code(257);if(used>0)byte(pending);flush();out.write(0)
    }
}

fun exportFrames(file: File, playback: RigPlayback, camera: RigCamera, options: ExportOptions, members: List<StageMember> = emptyList(), crop:ExportCrop?=null, progress:(Int,Int)->Unit) {
    require(options.end>options.start && options.speed>0 && options.fps>0)
    val grid=SampleGrid(options)
    if(options.kind==OutputKind.MP4) {
        writeMp4(file,grid,{progress(it,grid.count)}){ i -> StageFrame(playback,grid.seconds(i),camera,options.background,members,crop) }
        return
    }
    OffscreenStage(options.width,options.height).use { stage ->
        fun frame(i:Int)=StageFrame(playback,grid.seconds(i),camera,options.background,members,crop)
        val report:(Int)->Unit={progress(it,grid.count)}
        if(options.kind==OutputKind.PNG) {
            writeWorkbenchPngZip(file,grid,report) {i,target->stage.captureInto(frame(i),target)}
        } else {
            writePixelFrames(file,grid,report) {i->
                exportCheckpoint()
                stage.capture(frame(i))
            }
        }
    }
}

/** ZIP STORED needs byte count and CRC before writing its header. Reuse one
 * PNG buffer for the whole export and write it directly without toByteArray. */
internal class PngEntryBuffer:ByteArrayOutputStream(){
    fun append(zip:ZipOutputStream,number:Int){
        val length=count.toLong()
        val checksum=CRC32().apply {update(buf,0,count)}.value
        zip.putNextEntry(ZipEntry("frame_"+number.toString().padStart(4,'0')+".png").apply {
            method=ZipEntry.STORED;size=length;compressedSize=length;time=315532800000L
            crc=checksum
        })
        writeTo(zip)
        zip.closeEntry()
        reset()
    }
}

internal fun writePixelFrames(file:File, grid:SampleGrid, progress:(Int)->Unit={}, capture:(Int)->IntArray) {
    val options=grid.options
    exportCheckpoint()
    fun read(i:Int):IntArray {
        exportCheckpoint()
        val pixels=capture(i)
        exportCheckpoint()
        check(pixels.size.toLong()==options.width.toLong()*options.height){"捕获帧尺寸与导出设置不匹配"}
        return pixels
    }
    when(options.kind) {
        OutputKind.GIF -> file.outputStream().buffered().use { out ->
            // Fast mode reuses the first palette only if the first frame is visible.
            var first=if(options.quality=="快速")read(0) else null
            val gif=GifWriter(out,options,if(options.quality=="均衡")balancedGifColors(grid,::read) else first)
            for(i in 0 until grid.count) {
                gif.frame(first ?: read(i),grid.delay(i))
                first=null
                exportCheckpoint()
                progress(i+1)
            }
            out.write(0x3b)
        }
        OutputKind.PNG -> writePngZip(file,grid,progress) {bitmap,i->
            bitmap.setPixels(read(i),0,options.width,0,0,options.width,options.height)
        }
        OutputKind.MP4 -> writePixelMp4(file,grid,progress,::read)
        OutputKind.WEBM -> writeWebm(file,options,grid,progress,::read)
    }
    exportCheckpoint()
}

/** Only the workbench PNG path shares a capture buffer. setPixels copies into
 * the bitmap before compression/append, and the next capture cannot run early. */
internal fun writeWorkbenchPngZip(file:File,grid:SampleGrid,progress:(Int)->Unit={},captureInto:(Int,IntArray)->Unit) {
    val options=grid.options
    require(options.kind==OutputKind.PNG)
    exportCheckpoint()
    val target=IntArray(Math.multiplyExact(options.width,options.height))
    writePngZip(file,grid,progress) {bitmap,i->
        exportCheckpoint()
        captureInto(i,target)
        exportCheckpoint()
        bitmap.setPixels(target,0,options.width,0,0,options.width,options.height)
    }
    exportCheckpoint()
}

private fun writePngZip(file:File,grid:SampleGrid,progress:(Int)->Unit,fill:(Bitmap,Int)->Unit) {
    val options=grid.options
    ZipOutputStream(file.outputStream().buffered()).use {zip->
        val data=PngEntryBuffer()
        val bitmap=Bitmap.createBitmap(options.width,options.height,Bitmap.Config.ARGB_8888)
        try {
            for(i in 0 until grid.count){
                fill(bitmap,i)
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,data))
                exportCheckpoint()
                data.append(zip,i+1)
                exportCheckpoint()
                progress(i+1)
            }
        } finally {bitmap.recycle()}
    }
}
