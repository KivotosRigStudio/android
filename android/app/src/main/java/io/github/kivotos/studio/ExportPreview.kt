package io.github.kivotos.studio

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.net.Uri
import android.text.format.Formatter
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView
import java.io.File
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread
import kotlin.math.roundToInt

internal fun SampleGrid.resultLabel(context:Context,labels:StudioLabels,file:File):String {
    val format=if(options.kind==OutputKind.PNG)"PNG ZIP" else options.kind.name
    return "$format · ${specLabel(labels)} · ${Formatter.formatShortFileSize(context,file.length())}"
}

internal class ExportPreview(context:Context,private val uri:Uri,private val kind:OutputKind,
                             private val labels:StudioLabels,bookmark:PreviewBookmark=PreviewBookmark()):FrameLayout(context) {
    private var generation=0
    private var decoder:Thread?=null
    private val main=Handler(Looper.getMainLooper())

    private val playback=PreviewPlayback(bookmark)
    private var blocked=false
    private var controller:MediaController?=null
    private fun canPlay()=!blocked && isAttachedToWindow && isShown && windowVisibility==VISIBLE

    // The document chooser may be translucent and leave the preview window visible.
    fun blockMedia(value:Boolean) {
        if(blocked==value)return
        blocked=value
        updateVisibility(canPlay())
    }

    override fun onVisibilityAggregated(isVisible:Boolean) {
        super.onVisibilityAggregated(isVisible)
        if(isAttachedToWindow)updateVisibility(isVisible && canPlay())
    }

    private fun updateVisibility(visible:Boolean) {
        val media=getChildAt(0) ?: return
        val video=media as? VideoView
        val active=video?.takeIf{!visible && it.duration>0}
        playback.visibility(visible,active?.isPlaying,active?.currentPosition ?: 0)?.let {
            play(media,it,visible)
        }
    }

    private fun play(media:android.view.View,step:PreviewStep,visible:Boolean) {
        when(media) {
            is ImageView -> (media.drawable as? Animatable)?.let {if(step.play)it.start() else it.stop()}
            is VideoView -> {
                controller?.setEnabled(visible)
                if(!visible)controller?.hide()
                if(step.seekMs>0)media.seekTo(step.seekMs)
                if(step.play)media.start() else media.pause()
            }
        }
    }

    private fun releaseMedia(){
        updateVisibility(false)
        playback.release()
        controller=null
        decoder?.interrupt()
        decoder=null
        when(val media=getChildAt(0)) {
            is ImageView -> {
                (media.drawable as? Animatable)?.stop()
                media.setImageDrawable(null)
            }
            is VideoView -> {
                media.setOnPreparedListener(null)
                media.setOnErrorListener(null)
                runCatching {media.stopPlayback()}
            }
        }
        removeAllViews()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val id=++generation
        fun live()=generation==id && isAttachedToWindow
        fun unavailable(){
            if(!live())return
            releaseMedia()
            addView(TextView(context).apply {text=labels.text("无法预览成品");gravity=Gravity.CENTER})
        }
        val file=previewCacheFile(context.cacheDir,uri.scheme,uri.authority,uri.path)
        if(file==null){unavailable();return}
        if(kind==OutputKind.GIF) {
            // A large GIF must not block the preview's save/cancel buttons.
            val limit=resources.displayMetrics.let{maxOf(it.widthPixels,it.heightPixels).coerceAtLeast(1)}
            decoder=thread(name="GIF preview") {
                val image=try {
                    val source=ImageDecoder.createSource(file)
                    ImageDecoder.decodeDrawable(source){decoder,info,_->
                        val w=info.size.width
                        val h=info.size.height
                        val ratio=limit.toDouble()/maxOf(w,h)
                        if(ratio<1.0)decoder.setTargetSize(maxOf(1,(w*ratio).roundToInt()),maxOf(1,(h*ratio).roundToInt()))
                    }
                }catch(_:Exception){null}
                main.post {
                    if(!live())return@post
                    decoder=null
                    if(image==null){unavailable();return@post}
                    val view=ImageView(context).apply {setImageDrawable(image)}
                    addView(view,LayoutParams(-1,-1,Gravity.CENTER))
                    val visible=canPlay()
                    play(view,playback.prepared(visible),visible)
                }
            }
        }else{
            val video=VideoView(context)
            video.setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE)
            addView(video,LayoutParams(-1,-1,Gravity.CENTER))
            controller=MediaController(context)
            video.setMediaController(controller)
            video.setOnPreparedListener {
                if(live() && video.parent===this){
                    it.isLooping=true
                    it.setVolume(0f,0f)
                    val visible=canPlay()
                    play(video,playback.prepared(visible),visible)
                }
            }
            video.setOnErrorListener {_,_,_->
                main.post {if(video.parent===this)unavailable()}
                true
            }
            try{video.setVideoURI(Uri.fromFile(file))}catch(_:Exception){unavailable()}
        }
    }

    override fun onDetachedFromWindow() {
        generation++
        releaseMedia()
        super.onDetachedFromWindow()
    }
}
