package io.github.kivotos.studio

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.widget.FrameLayout
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.unity3d.player.UnityPlayer
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.roundToInt

internal class UnityFrameExport(private val activity:Activity,private val labels:StudioLabels,
                                private val saved:(Uri,OutputKind)->Unit,
                                private val status:(String,Boolean)->Unit) {
    companion object {
        // CaptureFrame results may arrive after a cancel or an Activity replacement.
        private val serial=AtomicInteger()
    }
    private val gate=UnityCaptureGate()
    private var inForeground=true
    private var warning:VideoNotice?=null

    /** UI thread only. One callback per second, never one pending timer per submitted frame. */
    private inner class VideoNotice(private val owner:Thread,private val source:Long):Runnable {
        private val handler=android.os.Handler(android.os.Looper.getMainLooper())
        private var monitor:VideoDelay?=null
        private var previous:String?=null

        fun foreground(active:Boolean){
            handler.removeCallbacks(this)
            monitor=if(active)VideoDelay(captureProgress?.first ?: 0) else null
            previous=null
            if(active)run()
        }

        override fun run(){
            val timer=monitor ?: return
            if(closed || warning!==this || worker!==owner || source!=session)return
            val attempt=activeRun ?: return
            val message=timer.notice(captureProgress?.first ?: 0,attempt.stop.cancelled,attempt.media.encoded)
            if(timer.timedOut()){detach(attempt.timeoutMessage());return}
            if(message!=null && message!=previous)status(labels.text(message),true)
            previous=message
            if(!attempt.stop.cancelled && monitor===timer)handler.postDelayed(this,1_000L)
        }
    }

    private fun clearWarning(){
        warning?.foreground(false)
        warning=null
    }

    fun foreground(active:Boolean){
        inForeground=active
        gate.foreground(active)
        warning?.foreground(active)
    }

    private var worker:Thread?=null
    val capturing:Boolean get()=worker!=null
    var captureProgress:Pair<Int,Int>?=null
        private set
    private var activeRun:ExportRun?=null
    private var endCapture:(()->Unit)?=null
    private val requests=UnitySaveRequests()
    private val delivery=ExportDelivery()
    private var session=0L
    private var preview:AlertDialog?=null
    private var previewMedia:ExportPreview?=null
    private var chooseLocation:android.widget.Button?=null
    private var previewMessage:TextView?=null
    private var previewScroll:ScrollView?=null
    private var settings:Dialog?=null
    private val selections=mutableMapOf<String,Int>()
    private var matte="ffffff"
    private var threshold=128
    private var trim:Pair<Float,Float>?=null
    private var closed=false
    fun resetRange(){
        clearWarning()
        session++
        trim=null
        selections.remove("背景")
        selections.remove("画幅")
        if(capturing){
            cancel()
            if(!closed)status("",false)
        }
        requests.clear()
        delivery.discard()
        delivery.clearSavedPreview()
        settings?.dismiss();settings=null
        preview?.dismiss();preview=null;previewMedia=null;chooseLocation=null;previewMessage=null;previewScroll=null
    }
    private fun View.renderSurface():SurfaceView? {
        if(this is SurfaceView)return this
        if(this is ViewGroup)for(i in 0 until childCount)getChildAt(i).renderSurface()?.let {return it}
        return null
    }

    fun choose(duration:Float) {
        if(closed || requests.pending || delivery.saving || settings?.isShowing==true)return
        if(capturing){cancel();return}
        val playback=UnityBundleBridge.playbackGate ?: return
        val stickerGate=UnityBundleBridge.stickerGate ?: return
        fun verified()=playback.accepts(UnityBundleBridge.playbackGate) && stickerGate.available(playback)
        val surface=activity.findViewById<View>(android.R.id.content).renderSurface()
            ?: run {status(labels.text("渲染视口未就绪"),false);return}
        val dark=activity.getSharedPreferences("workbench",Activity.MODE_PRIVATE).getBoolean("dark",
            activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES)
        val theme=if(dark)R.style.StudioPlayerDialogDark else R.style.StudioPlayerDialogLight
        val ui=android.view.ContextThemeWrapper(activity,theme)
        val density=ui.resources.displayMetrics.density
        fun dp(value:Int)=(value*density+.5f).toInt()
        val ink=if(dark)0xfff1f6ff.toInt() else 0xff0f1b2d.toInt()
        val control=if(dark)0xff1d2b40.toInt() else 0xffedf2f8.toInt()
        val accent=if(dark)0xff68d1ff.toInt() else 0xff007abd.toInt()
        val active=if(dark)0xff19364a.toInt() else 0xffe3f5ff.toInt()
        val line=if(dark)0x3094c3ff else 0x220f264a
        fun shape(color:Int,stroke:Int=line,radius:Int=14)=android.graphics.drawable.GradientDrawable().apply{
            cornerRadius=dp(radius).toFloat();setColor(color);setStroke(dp(1),stroke)
        }
        val card=LinearLayout(ui).apply {orientation=1;setPadding(dp(14),dp(8),dp(14),dp(8))
            background=shape(if(dark)0xff141e30.toInt() else -1,radius=20);isFocusableInTouchMode=true}
        val dialog=Dialog(activity,theme)
        fun caption(value:String)=TextView(ui).apply{text=labels.text(value);setTextColor(ink);textSize=14f;fontFeatureSettings="tnum"}
        fun pill(value:String)=caption(value).apply{gravity=Gravity.CENTER;minimumHeight=dp(36);setPadding(dp(12),0,dp(12),0);background=shape(control)}
        val header=LinearLayout(ui).apply {gravity=Gravity.CENTER_VERTICAL;card.addView(this)}
        header.addView(caption("导出").apply{textSize=20f;setTypeface(typeface,1)},LinearLayout.LayoutParams(0,dp(44),1f))
        header.addView(pill("关闭").apply{setOnClickListener{dialog.dismiss()}})
        val spec=caption("").apply {textSize=12f;setPadding(0,0,0,dp(6));card.addView(this)}
        val form=LinearLayout(ui).apply {orientation=1}
        card.addView(ScrollView(ui).apply{addView(form)},LinearLayout.LayoutParams(-1,0,1f))
        class Selection(var index:Int,val choices:LinearLayout,var changed:(Int)->Unit={}){
            lateinit var select:(Int)->Unit
        }
        fun field(name:String,values:List<String>,initial:Int,parent:LinearLayout=form):Selection {
            if(name.isNotEmpty())parent.addView(caption(name).apply{setPadding(0,dp(8),0,dp(3))})
            val choices=LinearLayout(ui)
            parent.addView(HorizontalScrollView(ui).apply{isHorizontalScrollBarEnabled=false;addView(choices)})
            val selection=Selection(selections[name] ?: initial,choices)
            fun select(index:Int){
                selection.index=index
                selections[name]=index
                for(i in values.indices){
                    val view=choices.getChildAt(i) as TextView
                    view.isSelected=i==index
                    view.background=if(i==index)shape(active,accent) else shape(control)
                    view.setTextColor(if(i==index)accent else ink)
                }
                // Silent when restoring the saved value or normalizing the format.
            }
            values.forEachIndexed {i,value->
                choices.addView(pill(value).apply{setOnClickListener{select(i);selection.changed(i)}},
                    LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(5)})
            }
            selection.select=::select;select(selection.index);return selection
        }
        val kinds=OutputKind.entries
        val format=field("格式",kinds.map {if(it==OutputKind.PNG)"PNG ZIP" else it.name},0)
        // Opt in for this dialog only. Never restore it from a previous cast or saved background.
        val sticker=android.widget.CheckBox(ui).apply {
            text=labels.text(UnityExportBackground.STICKER.label);setTextColor(ink);textSize=14f
            buttonTintList=android.content.res.ColorStateList.valueOf(accent)
            minimumHeight=dp(44);visibility=View.GONE;form.addView(this)
        }
        val stickerNote=caption("仅导出所选角色和已确认属于该角色的光环，不含舞台、配角和额外道具。").apply {
            textSize=12f;setPadding(0,0,0,dp(6));visibility=View.GONE;form.addView(this)
        }
        val sizes=listOf(256,360,480,512,720,0)
        val size=field("长边",sizes.map {if(it==0)labels.text("原始像素") else it.toString()},sizes.indexOf(0))
        val rates=listOf(15,24,30,60)
        val rate=field("帧率",rates.map {"$it FPS"},1)
        val aspects=listOf(SCREEN_ASPECT,"16:9","4:3","1:1","自由")
        val aspect=field("画幅",aspects.map(labels::text),0)
        val showCrop=field("",listOf("显示取景框","隐藏取景框"),0)
        val backdrops=LinearLayout(ui).apply {orientation=LinearLayout.VERTICAL;form.addView(this)}
        val background=field("背景",listOf("舞台",UnityExportBackground.CLEAR.label,"纯色"),0,backdrops)
        fun mode()=UnityExportBackground.resolve(kinds[format.index],background.index,sticker.isChecked,verified())
        val rgb=android.widget.EditText(ui).apply {
            hint=labels.text("底色 RGB");setText(matte);setSingleLine();form.addView(this)
            doAfterTextChanged {matte=it.toString().trim()}
        }
        val gifOptions=LinearLayout(ui).apply {orientation=LinearLayout.VERTICAL;form.addView(this)}
        val qualities=listOf("快速","均衡","精细")
        val quality=field("调色",qualities.map(labels::text),1,gifOptions)
        val loop=field("循环",listOf("∞","1×"),0,gifOptions)
        val cutoffTitle=TextView(ui).apply {text=labels.text("透明阈值")+" "+threshold;gifOptions.addView(this)}
        val cutoff=android.widget.SeekBar(ui).apply {
            contentDescription=labels.text("透明阈值");max=255;progress=threshold;gifOptions.addView(this)
            setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar:android.widget.SeekBar,value:Int,fromUser:Boolean){threshold=value;cutoffTitle.text=labels.text("透明阈值")+" "+value}
                override fun onStartTrackingTouch(bar:android.widget.SeekBar){}
                override fun onStopTrackingTouch(bar:android.widget.SeekBar){}
            })
        }
        val speeds=listOf(.25f,.5f,.75f,1f,1.25f,1.5f,2f)
        val speed=field("倍速",speeds.map {"${it}×"},speeds.indexOf(1f))
        val range=LinearLayout(ui).apply{form.addView(this)}
        fun secondsField(label:String,value:String)=android.widget.EditText(ui).apply {
            hint=labels.text(label);setText(value);setSingleLine()
            inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            val cell=LinearLayout(ui).apply{orientation=1;setPadding(dp(3),dp(6),dp(3),dp(4))}
            range.addView(cell,LinearLayout.LayoutParams(0,-2,1f));cell.addView(caption(label));cell.addView(this)
            setTextColor(ink);this.background=shape(control);setPadding(dp(8),dp(6),dp(8),dp(6));fontFeatureSettings="tnum"
        }
        val startTime=secondsField("开始时间",(trim?.first ?: 0f).toString())
        val endTime=secondsField("结束时间",(trim?.second ?: duration).toString())
        val trimButtons=LinearLayout(ui).apply {form.addView(this)}
        trimButtons.addView(pill("裁成 3 秒").apply {
            setOnClickListener {
                val from=startTime.text.toString().toFloatOrNull()
                if(from==null || from<0 || from>=duration)startTime.error=labels.text("时间范围无效")
                else endTime.setText(minOf(duration,from+3f*speeds[speed.index]).toString())
            }
        })
        trimButtons.addView(pill("重置范围").apply {
            setOnClickListener {startTime.setText("0");endTime.setText(duration.toString())}
        },LinearLayout.LayoutParams(-2,-2).apply {marginStart=dp(8)})
        val footer=LinearLayout(ui).apply{gravity=Gravity.END;setPadding(0,dp(6),0,0);card.addView(this)}
        footer.addView(pill("取消").apply{setOnClickListener{dialog.dismiss()}})
        val submit=pill("导出").apply{this.background=shape(0xff0089db.toInt());setTextColor(-1)}
        footer.addView(submit,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(8)})
        fun crop():ExportCrop? {
            val frame=surface.holder.surfaceFrame
            if(frame.width()<=0 || frame.height()<=0)return null
            val ratio=aspects[aspect.index]
            return if(ratio==SCREEN_ASPECT)activity.screenExportCrop() else ExportCrop(frame.width(),frame.height(),ratio)
        }
        fun range():Pair<Float,Float>? {
            val from=startTime.text.toString().toFloatOrNull() ?: return null
            val to=endTime.text.toString().toFloatOrNull() ?: return null
            return (from to to).takeIf {from>=0 && to>from && to<=duration}
        }
        fun options(crop:ExportCrop,range:Pair<Float,Float>,mode:UnityExportBackground):ExportOptions {
            val kind=kinds[format.index]
            val (width,height)=crop.pixels(sizes[size.index],kind)
            val bg=if(mode.alpha)0 else android.graphics.Color.BLACK
            return ExportOptions(kind,width,height,rates[rate.index],range.first,range.second,speeds[speed.index],
                bg,cutoff.progress,qualities[quality.index],loop.index==0)
        }
        val guide=object:View(activity) {
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            private val origin=IntArray(2)
            private val position=IntArray(2)
            override fun onDraw(canvas:Canvas) {
                val crop=crop() ?: return
                if(showCrop.index!=0)return
                getLocationInWindow(origin)
                surface.getLocationInWindow(position)
                val x=(position[0]-origin[0]).toFloat()
                val y=(position[1]-origin[1]).toFloat()
                val dx=surface.width.toFloat()/crop.viewWidth
                val dy=surface.height.toFloat()/crop.viewHeight
                val left=x+crop.left.toFloat()*dx
                val top=y+crop.top.toFloat()*dy
                val w=crop.width.toFloat()*dx
                val h=crop.height.toFloat()*dy
                val right=left+w
                val bottom=top+h
                paint.style=Paint.Style.FILL
                paint.color=0x4d000000
                canvas.drawRect(x,y,x+surface.width,top,paint)
                canvas.drawRect(x,bottom,x+surface.width,y+surface.height,paint)
                canvas.drawRect(x,top,left,bottom,paint)
                canvas.drawRect(right,top,x+surface.width,bottom,paint)
                paint.strokeWidth=density
                paint.color=0xff9ee3ff.toInt()
                paint.style=Paint.Style.STROKE
                canvas.drawRect(left,top,right,bottom,paint)
                paint.color=0xa69ee3ff.toInt()
                for(i in 1..2){
                    val lineX=left+w*i/3
                    val lineY=top+h*i/3
                    canvas.drawLine(lineX,top,lineX,bottom,paint)
                    canvas.drawLine(left,lineY,right,lineY,paint)
                }
            }
        }
        val codecs=DialogVideoSupport()
        fun refresh(){
            guide.invalidate()
            val crop=crop()
            val range=range()
            val kind=kinds[format.index]
            background.choices.getChildAt(1).visibility=if(kind==OutputKind.MP4)View.GONE else View.VISIBLE
            if(kind==OutputKind.MP4 && background.index==1)background.select(2)
            val mode=mode()
            sticker.visibility=if(kind==OutputKind.PNG && verified())View.VISIBLE else View.GONE
            stickerNote.visibility=if(mode==UnityExportBackground.STICKER)View.VISIBLE else View.GONE
            backdrops.visibility=if(sticker.isChecked)View.GONE else View.VISIBLE
            rgb.visibility=if(mode==UnityExportBackground.SOLID)View.VISIBLE else View.GONE
            gifOptions.visibility=if(kind==OutputKind.GIF)View.VISIBLE else View.GONE
            cutoffTitle.visibility=if(mode==UnityExportBackground.CLEAR)View.VISIBLE else View.GONE
            cutoff.visibility=cutoffTitle.visibility
            if(range!=null)trim=range
            val options=if(crop!=null && range!=null && mode!=null)options(crop,range,mode) else null
            val support=codecs.update(options,::refresh)
            val supported=support==VideoSupport.READY
            val matteValid=mode?.wire(matte)!=null
            submit.isEnabled=supported && matteValid
            submit.alpha=if(submit.isEnabled)1f else .5f
            spec.text=when {
                mode==null -> labels.text(UnityExportBackground.unavailable)
                crop==null -> labels.text("渲染视口未就绪")
                options==null -> labels.text("时间范围无效")
                !matteValid -> labels.text("底色 RGB")+" · RRGGBB"
                !supported -> "${options.width} × ${options.height} · ${options.fps} FPS · "+labels.text(support.message)
                else -> SampleGrid(options).specLabel(labels,mode.label)
            }
        }
        fun positionDialog(){
            val screen=activity.window.decorView
            val wide=screen.width>screen.height
            dialog.window?.apply{
                setGravity(if(wide)Gravity.END or Gravity.CENTER_VERTICAL else Gravity.BOTTOM)
                setLayout(minOf(dp(600),if(wide)screen.width*45/100 else screen.width-dp(24)),
                    if(wide)screen.height-dp(20) else screen.height/2)
            }
        }
        val viewportChanged=View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> positionDialog();refresh() }
        val bufferChanged=object:SurfaceHolder.Callback {
            override fun surfaceCreated(holder:SurfaceHolder)=refresh()
            override fun surfaceChanged(holder:SurfaceHolder,format:Int,width:Int,height:Int)=refresh()
            override fun surfaceDestroyed(holder:SurfaceHolder)=Unit
        }
        surface.addOnLayoutChangeListener(viewportChanged)
        surface.holder.addCallback(bufferChanged)
        activity.addContentView(guide,FrameLayout.LayoutParams(-1,-1))
        for(selection in listOf(size,rate,background,showCrop,speed))selection.changed={refresh()}
        aspect.changed={index->
            if(aspects[index]==SCREEN_ASPECT)size.select(sizes.indexOf(0))
            refresh()
        }
        sticker.setOnCheckedChangeListener {_,_->refresh()}
        format.changed={index->
            if(kinds[index]!=OutputKind.PNG && sticker.isChecked)sticker.isChecked=false else refresh()
        }
        startTime.doAfterTextChanged {refresh()}
        endTime.doAfterTextChanged {refresh()}
        rgb.doAfterTextChanged {refresh()}
        dialog.setOnDismissListener {
            codecs.close()
            if(settings===dialog)settings=null
            surface.removeOnLayoutChangeListener(viewportChanged)
            surface.holder.removeCallback(bufferChanged)
            (guide.parent as? ViewGroup)?.removeView(guide)
        }
        refresh()
        submit.setOnClickListener {
                if(settings!==dialog)return@setOnClickListener
                val range=range() ?: run {endTime.error=labels.text("时间范围无效");return@setOnClickListener}
                val crop=crop() ?: return@setOnClickListener
                val mode=mode() ?: run {refresh();return@setOnClickListener}
                val fill=mode.wire(rgb.text.toString()) ?: run {rgb.error=labels.text("底色 RGB");return@setOnClickListener}
                // The surface may have resized since the button was last drawn.
                val output=options(crop,range,mode)
                if(codecs.update(output,::refresh)!=VideoSupport.READY){refresh();return@setOnClickListener}
                dialog.dismiss()
                start(output,fill,duration,playback,stickerGate)
        }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0f)
        }
        settings=dialog
        dialog.show()
        positionDialog()
    }

    private fun start(options:ExportOptions,fill:String,duration:Float,playback:UnityPlaybackGate,stickerGate:UnityStickerGate) {
        if(closed || capturing || requests.pending || delivery.saving || delivery.draft!=null)return
        if(!playback.accepts(UnityBundleBridge.playbackGate))return
        val sticker=fill=="sticker"
        fun permitted()=!sticker || (options.kind==OutputKind.PNG && stickerGate.available(playback))
        if(!permitted()){status(labels.text(UnityExportBackground.unavailable),false);return}
        val current=session
        val grid=SampleGrid(options)
        val title=UnityBundleBridge.timelineName()+(if(sticker)"-sticker." else ".")+options.kind.suffix
        val file=try {
            File.createTempFile("studio-ex-","."+options.kind.suffix,activity.cacheDir)
        }catch(e:Exception){
            status(labels.text(e.localizedMessage ?: "保存失败"),false)
            return
        }
        val attempt=ExportRun.claim() ?: run {
            file.delete();status(labels.text(ExportRun.busy),false);return
        }
        // The UI serializes CaptureFrame/EndCapture dispatch. Cancellation
        // returns Unity without waiting on a blocked codec, and even a queued
        // old request cannot steal a later listener.
        var listener:((Int,IntArray?,String?)->Unit)?=null
        var endError:Exception?=null
        fun releaseFrame(){
            val active=listener ?: return
            listener=null
            if(UnityBundleBridge.onFrame===active){
                UnityBundleBridge.onFrame=null
                try{UnityPlayer.UnitySendMessage("KivotosCutIn","EndCapture","")}
                catch(e:Exception){endError=e}
            }
        }
        val task=thread(start=false,name="Unity EX export") {
            val owner=Thread.currentThread()
            val capture=CaptureReturn(grid){ activity.runOnUiThread {releaseFrame()} }
            var complete=false
            var error:Exception?=null
            fun encode(){
                writePixelFrames(file,grid,{n->
                    exportCheckpoint()
                    activity.runOnUiThread {
                        if(!closed && !attempt.stop.cancelled && current==session && worker===owner){
                            captureProgress=n to grid.count
                            status(if(n==grid.count)labels.text("正在生成文件") else "$n / ${grid.count}",true)
                        }
                    }
                }){i->
                    exportCheckpoint()
                    gate.beforeFrame()
                    if(!playback.accepts(UnityBundleBridge.playbackGate))throw InterruptedException()
                    check(permitted()){UnityExportBackground.unavailable}
                    val id=serial.incrementAndGet()
                    val response=CompletableFuture<IntArray>()
                    val us=grid.sourceMicros(i)
                    activity.runOnUiThread {
                        try{
                            if(worker!==owner || closed || current!=session || attempt.stop.cancelled ||
                                !playback.accepts(UnityBundleBridge.playbackGate))throw InterruptedException()
                            check(UnityBundleBridge.onFrame===listener){ExportRun.busy}
                            listener={returned,pixels,failure->
                                if(returned==id && !attempt.stop.cancelled){
                                    if(pixels!=null)response.complete(pixels)
                                    else {
                                        if(sticker)stickerGate.revoke()
                                        response.completeExceptionally(IllegalStateException(failure))
                                    }
                                }
                            }
                            UnityBundleBridge.onFrame=listener
                            UnityPlayer.UnitySendMessage("KivotosCutIn","CaptureFrame","$id,${options.width},${options.height},$us,$fill")
                        }catch(e:Exception){response.completeExceptionally(e)}
                    }
                    gate.frame(response).also {
                        // The JVM now owns the independent pixels. Release Unity before video EOS;
                        // its player must not wait for a slow or blocked system muxer.
                        capture.copied(i)
                        exportCheckpoint()
                    }
                }
                exportCheckpoint()
            }
            try {
                attempt.stop.run(::encode)
                complete=true
            }catch(e:Exception){
                error=e
            }finally{
                try {
                    capture.finish()
                }catch(e:Exception){
                    complete=false
                    if(error==null)error=e
                }finally{
                    attempt.close()
                    fun publish(){
                        if(worker!==owner){file.delete();return}
                        clearWarning()
                        worker=null
                        activeRun=null
                        endCapture=null
                        if(endError!=null){complete=false;if(error==null)error=endError}
                        captureProgress=null
                        // Cancel can arrive after the encoder returned but before this UI callback.
                        val valid=playback.accepts(UnityBundleBridge.playbackGate) && !closed && current==session
                        if(attempt.stop.cancelled || !complete || !valid || !permitted()){
                            file.delete()
                            if(valid)status(if(attempt.stop.cancelled || error is InterruptedException)labels.text("已取消")
                                else if(!permitted())labels.text(UnityExportBackground.unavailable)
                                else if(error is VideoServiceMissing)labels.text("设备编码器不可用")
                                else labels.text(error?.cause?.localizedMessage ?: error?.localizedMessage ?: "保存失败"),false)
                        }else showResult(file,title,grid,duration,playback)
                    }
                    activity.runOnUiThread {
                        // A finished encoder can race onPause(), or a late cancel/reset.
                        if(complete && !attempt.stop.cancelled && !closed && current==session && worker===owner &&
                            playback.accepts(UnityBundleBridge.playbackGate))gate.publish(::publish)
                        else publish()
                    }
                }
            }
        }
        activeRun=attempt
        endCapture=::releaseFrame
        worker=task
        captureProgress=0 to grid.count
        status(if(options.kind==OutputKind.GIF && options.quality=="均衡")labels.text("正在提取调色板") else "0 / ${grid.count}",true)
        try{
            if(options.kind.videoOutput){
                warning=VideoNotice(task,current)
                warning?.foreground(inForeground)
            }
            task.start()
        }catch(e:Exception){
            clearWarning()
            worker=null
            activeRun=null
            endCapture=null
            attempt.close()
            captureProgress=null
            file.delete()
            status(labels.text(e.localizedMessage ?: "保存失败"),false)
        }
    }

    private fun showResult(file:File,title:String,grid:SampleGrid,duration:Float,playback:UnityPlaybackGate) {
        val kind=grid.options.kind
        val summary=grid.resultLabel(activity,labels,file)
        val draft=ExportDraft(file,kind,title,summary)
        delivery.present(draft)
        status(summary,false)
        val dialog=AlertDialog.Builder(activity)
            .setTitle(labels.text("预览成品"))
            .setPositiveButton(labels.text(delivery.downloadsButtonLabel),null)
            .setNegativeButton(labels.text("关闭"),null)
            .setNeutralButton(labels.text("重新导出")){_,_->
                if(delivery.draft===draft && playback.accepts(UnityBundleBridge.playbackGate)){
                    delivery.discard()
                    choose(duration)
                }
            }
            .setOnDismissListener {
                if(preview===it){
                    requests.clear()
                    if(delivery.draft===draft)delivery.discard()
                    preview=null
                    previewMedia=null
                    chooseLocation=null
                    previewMessage=null
                    previewScroll=null
                }
            }
        val ui=dialog.context
        val inset=(18f*ui.resources.displayMetrics.density).roundToInt()
        val content=LinearLayout(ui).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(inset,inset/2,inset,inset/2)
        }
        previewMessage=TextView(ui).apply{
            text=summary
            textSize=14f
            content.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        val location=android.widget.Button(ui).apply {
            text=labels.text("选择保存位置")
            content.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        chooseLocation=location
        if(kind!=OutputKind.PNG) {
            val media=ExportPreview(ui,Uri.fromFile(file),kind,labels,draft.bookmark)
            media.minimumHeight=(ui.resources.displayMetrics.heightPixels*.42f).roundToInt()
            previewMedia=media
            content.addView(media,LinearLayout.LayoutParams(-1,-2))
        }
        // A compact landscape dialog must scroll the explanation, location picker and movie together.
        val scroll=ScrollView(ui).apply{
            addView(content,android.widget.FrameLayout.LayoutParams(-1,-2))
        }
        previewScroll=scroll
        dialog.setView(scroll)
        preview=dialog.show().apply {
            val shown=this
            getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if(!playback.accepts(UnityBundleBridge.playbackGate))return@setOnClickListener
                if(closed || requests.pending || preview!==shown || delivery.draft!==draft)return@setOnClickListener
                val write=ExportDownloads.accept(delivery,delivery.key)
                if(write==null){
                    if(delivery.draft==null){dismiss();status(labels.text("导出失败"),false)}
                    return@setOnClickListener
                }
                startSave(shown,write)
            }
            location.setOnClickListener {
                if(!playback.accepts(UnityBundleBridge.playbackGate))return@setOnClickListener
                if(closed || requests.pending || preview!==shown || delivery.draft!==draft)return@setOnClickListener
                val token=delivery.key
                if(delivery.begin(token)==null){
                    if(delivery.draft==null){dismiss();status(labels.text("导出失败"),false)}
                    return@setOnClickListener
                }
                val code=requests.begin()
                saving(true)
                try{
                    activity.startActivityForResult(draft.createDocumentIntent(),code)
                }catch(e:Exception){
                    requests.consume(code)
                    delivery.rejectPicker(token,SAVE_FAILED)
                    previewStatus(labels.text(delivery.message))
                    saving(false)
                }
            }
        }
    }

    private fun previewStatus(message:String){
        previewMessage?.text=message
        previewScroll?.scrollTo(0,0)
    }

    private fun AlertDialog.saving(value:Boolean) {
        if(preview===this){
            previewMedia?.blockMedia(value)
            chooseLocation?.isEnabled=!value
        }
        setCancelable(!value)
        getButton(AlertDialog.BUTTON_POSITIVE).apply {
            text=labels.text(delivery.downloadsButtonLabel)
            isEnabled=!value
        }
        getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=!value
        getButton(AlertDialog.BUTTON_NEGATIVE).apply {
            isEnabled=!value || !requests.pending
            text=labels.text(if(value)"停止等待" else "关闭")
            setOnClickListener {if(delivery.saving)delivery.cancelWrite() else dismiss()}
        }
    }

    fun save(requestCode:Int,reply:DocumentReply) {
        if(closed || !requests.consume(requestCode))return
        val dialog=preview ?: return
        val write=ExportDocument.accept(delivery,delivery.key,reply)
        if(write==null){
            if(delivery.draft==null){dialog.dismiss();status(labels.text("导出失败"),false)}
            else {
                previewStatus(labels.text(delivery.message).ifBlank{delivery.draft?.summary.orEmpty()})
                dialog.saving(false)
            }
            return
        }
        startSave(dialog,write)
    }

    private fun startSave(dialog:AlertDialog,write:ExportWrite){
        val source=write.source
        previewStatus(labels.text("正在保存"))
        dialog.saving(true)
        fun finish(message:String,success:Boolean){
            if(closed || preview!==dialog || delivery.draft!==source)return
            if(success && message!=SAVE_UNVERIFIED){
                delivery.keepSavedPreview(source)
                dialog.dismiss()
                status(labels.text(message),false)
                saved(Uri.fromFile(source.file),source.kind)
            }else{
                previewStatus(labels.text(message))
                dialog.saving(false)
            }
        }
        delivery.save(activity,write,::finish)
    }
    fun cancel()=detach("已取消")

    private fun detach(reason:String){
        val owner=worker ?: return
        activeRun?.stop?.cancel()
        clearWarning()
        worker=null
        activeRun=null
        captureProgress=null
        owner.interrupt()
        endCapture?.invoke()
        endCapture=null
        gate.flush()
        // Do not close the codec or delete its file here. The old worker is
        // still counted against the shared admission limit until it returns.
        if(!closed)status(labels.text(reason),false)
    }
    fun close(){closed=true;resetRange()}
}
