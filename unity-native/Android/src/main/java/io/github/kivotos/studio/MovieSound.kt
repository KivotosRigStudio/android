package io.github.kivotos.studio

import android.media.*
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.roundToLong

internal data class StudioSound(val samples:FloatArray,val channels:Int,val rate:Int,val start:Float,
                                val gain:Float,val pitch:Float)
private const val rate=48000
private const val eos=MediaCodec.BUFFER_FLAG_END_OF_STREAM
private const val config=MediaCodec.BUFFER_FLAG_CODEC_CONFIG
internal data class SongMix(val path:String,val start:Float,val gain:Float,val loopFrom:Float,val end:Float)

// Keep just the current decoder output, even when the selected BGM lasts several minutes.
private class SongReader(val song:SongMix):Closeable {
    private val input=MediaExtractor()
    private lateinit var decoder:MediaCodec
    private var hz=0
    private var channels=0
    private val info=MediaCodec.BufferInfo()
    private var slot=-1
    private var first=0L
    private var cursor=-1.0
    private var pcm:ShortBuffer?=null
    private var sent=false
    private var done=false
    fun begin(fd:ParcelFileDescriptor) {
        input.setDataSource(fd.fileDescriptor)
        input.selectTrack(0)
        val fmt=input.getTrackFormat(0)
        hz=fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels=fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        decoder=MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(fmt,null,null,0)
        decoder.start()
    }
    private fun next():Boolean {
        if(slot>=0){decoder.releaseOutputBuffer(slot,false);slot=-1}
        if(done)return false
        val wait=EncoderWait()
        while(true){
            wait.poll()
            if(!sent) {
                val n=decoder.dequeueInputBuffer(1000)
                if(n>=0){
                    val size=input.readSampleData(decoder.getInputBuffer(n)!!,0)
                    sent=size<0
                    decoder.queueInputBuffer(n,0,maxOf(0,size),maxOf(0,input.sampleTime),if(sent)eos else 0)
                    if(!sent)input.advance()
                }
            }
            slot=decoder.dequeueOutputBuffer(info,2000)
            if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                val f=decoder.outputFormat
                check(!f.containsKey(MediaFormat.KEY_PCM_ENCODING)||f.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT){"BGM 解码器不支持 PCM16 输出"}
                hz=f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
            if(slot<0)continue
            done=info.flags and eos!=0
            if(info.size>0){
                first=(info.presentationTimeUs*hz+500000)/1000000
                pcm=decoder.getOutputBuffer(slot)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                return true
            }
            decoder.releaseOutputBuffer(slot,false)
            slot=-1
            if(done)return false
        }
    }
    fun mix(dest:FloatArray,count:Int,base:Long){
        var pos=song.start+base.toDouble()/rate
        for(i in 0 until count) {
            if(pos>=song.end){
                if(song.loopFrom<0 || song.end<=song.loopFrom)return
                pos=song.loopFrom+(pos-song.loopFrom)%(song.end-song.loopFrom)
            }
            if(pos<cursor || cursor<0 && pos>.5){
                if(slot>=0){decoder.releaseOutputBuffer(slot,false);slot=-1}
                input.seekTo(maxOf(0L,((pos-.25)*1000000).toLong()),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                decoder.flush()
                pcm=null
                sent=false
                done=false
            }
            cursor=pos
            val frame=(pos*hz).toLong()
            while(pcm==null || frame>=first+pcm!!.limit()/channels)if(!next())return
            if(frame>=first){
                val n=(frame-first).toInt()*channels
                dest[2*i]+=pcm!![n]*(song.gain/32768)
                dest[2*i+1]+=pcm!![n+minOf(1,channels-1)]*(song.gain/32768)
            }
            pos+=1.0/rate
        }
    }
    override fun close(){
        if(::decoder.isInitialized)decoder.release()
        input.release()
    }
}

internal fun mixMovie(source:File,destination:File,grid:SampleGrid,sounds:List<StudioSound>,song:SongMix?,s:PhoneStudio) {
    val video=MediaExtractor()
    val writer=MediaMuxer(destination.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val bgm=song?.let {SongReader(it)}
    try {
        if(song!=null)s.media(song.path).use {bgm!!.begin(it)}
        video.setDataSource(source.absolutePath)
        video.selectTrack(0)
        val imageTrack=writer.addTrack(video.getTrackFormat(0))
        val v=MediaCodec.BufferInfo()
        var scratch=ByteBuffer.allocateDirect(512*1024)
        fun images(to:Long){
            while(video.sampleTime in 0..to){
                exportCheckpoint()
                if(video.sampleSize>scratch.capacity())scratch=ByteBuffer.allocateDirect(video.sampleSize.toInt())
                scratch.clear()
                v.set(0,video.readSampleData(scratch,0),video.sampleTime,video.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC)
                writer.writeSampleData(imageTrack,scratch,v)
                video.advance()
            }
        }
        val o=grid.options
        val endUs=(grid.duration*1000000).roundToLong()
        val samples=(grid.duration*rate).roundToLong().coerceAtLeast(1)
        val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            val format=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,rate,2)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE,160000)
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val audio=MediaCodec.BufferInfo()
            var audioTrack=-1
            val block=FloatArray(2048)
            var pos=0L
            var sent=false
            val wait=EncoderWait()
            while(true){
                wait.poll()
                if(!sent){
                    val slot=codec.dequeueInputBuffer(3000)
                    if(slot>=0){
                        val buf=codec.getInputBuffer(slot)!!.order(ByteOrder.nativeOrder())
                        val n=minOf(samples-pos,1024L,buf.capacity()/4L).toInt()
                        block.fill(0f)
                        bgm?.mix(block,n,pos)
                        for(sound in sounds){
                            val step=o.speed.toDouble()*sound.rate*sound.pitch/rate
                            var frame=(o.start-sound.start)*sound.rate*sound.pitch+pos*step
                            for(i in 0 until n){
                                val k=frame.toInt()*sound.channels
                                if(k>=sound.samples.size)break
                                if(frame>=0) {
                                    block[i*2]+=sound.samples[k]*sound.gain
                                    block[i*2+1]+=sound.samples[k+minOf(1,sound.channels-1)]*sound.gain
                                }
                                frame+=step
                            }
                        }
                        for(i in 0 until n*2)buf.putShort((block[i].coerceIn(-1f,1f)*32767).toInt().toShort())
                        sent=n==0
                        codec.queueInputBuffer(slot,0,n*4,pos*1000000/rate,if(sent)eos else 0)
                        pos+=n
                        wait.progressed()
                    }
                }
                val out=codec.dequeueOutputBuffer(audio,3000)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    audioTrack=writer.addTrack(codec.outputFormat)
                    writer.start()
                }else if(out>=0){
                    if(audio.flags and config==0 && audio.size>0 && audio.presentationTimeUs in 0 until endUs){
                        images(audio.presentationTimeUs)
                        writer.writeSampleData(audioTrack,codec.getOutputBuffer(out)!!,audio)
                    }
                    codec.releaseOutputBuffer(out,false)
                    wait.progressed()
                    if(audio.flags and eos!=0)break
                }
            }
            images(Long.MAX_VALUE)
            v.set(0,0,endUs,eos)
            writer.writeSampleData(audioTrack,scratch,v)
            writer.writeSampleData(imageTrack,scratch,v)
            writer.stop()
        }finally{codec.release()}
    }finally{
        bgm?.close()
        video.release()
        writer.release()
    }
}
