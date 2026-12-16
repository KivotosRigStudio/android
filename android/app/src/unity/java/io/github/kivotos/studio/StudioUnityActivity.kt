package io.github.kivotos.studio

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.unity3d.player.UnityPlayer
import com.unity3d.player.UnityPlayerActivity

class StudioUnityActivity : UnityPlayerActivity() {
    private lateinit var actions:LinearLayout
    private lateinit var replay: Button
    private lateinit var status: TextView
    private lateinit var loading:LinearLayout
    private lateinit var loadingText:TextView
    private lateinit var transport:LinearLayout
    private lateinit var seek:android.widget.SeekBar
    private lateinit var clock:TextView
    private lateinit var exporter:UnityFrameExport
    private lateinit var preview:Button
    private lateinit var export:Button
    private var durationSeconds=0f
    private lateinit var transportIcon:android.widget.ImageButton
    private var isPlaying=false
    private var captureUi=false
    private lateinit var backdrop:View
    private var playerDialog:android.app.AlertDialog?=null
    private var playback:UnityPlaybackGate?=null
    private val playbackAllowed get()=!exiting && playback?.accepts(UnityBundleBridge.playbackGate)==true
    private val transportAllowed get()=playbackAllowed && !captureUi && !exporter.capturing && durationSeconds>0f
    private lateinit var words:StudioLabels
    private var detail=""
    private fun playing(value:Boolean){
        isPlaying=value
        transportIcon.setImageResource(if(value)R.drawable.studio_pause else R.drawable.studio_play)
        transportIcon.contentDescription=words.text(if(value)"暂停" else "播放")
    }
    private val scrub=UnityScrub()
    private val dragging get()=scrub.dragging
    private fun seekTo(milliseconds:Int){
        playing(false)
        UnityPlayer.UnitySendMessage("KivotosCutIn","Seek",milliseconds.toString())
    }
    private var exiting = false
    private var nextLink:android.net.Uri?=null

    private val sky=0xff38bdf8.toInt()
    private fun dp(value:Int)=(value*resources.displayMetrics.density+.5f).toInt()

    private fun panelBar()=LinearLayout(this).apply {
        gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(8),dp(2),dp(8),dp(2))
        background=android.graphics.drawable.GradientDrawable().apply {
            setColor(0xd80e1523.toInt());cornerRadius=dp(14).toFloat()
            setStroke(dp(1),0x3094c3ff)
        }
    }

    private fun playerAction(emphasized:Boolean=false)=Button(this,null,android.R.attr.borderlessButtonStyle).apply {
        isAllCaps=false;textSize=14f;minWidth=0;minimumWidth=0
        setPadding(dp(12),0,dp(12),0)
        typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
        setTextColor(if(emphasized)sky else Color.WHITE)
    }

    private fun barPosition(edge:Int)=FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.WRAP_CONTENT,edge
    ).apply {setMargins(dp(14),dp(8),dp(14),dp(8))}

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val language=getSharedPreferences("workbench",MODE_PRIVATE).getString("language","auto")
        val locale=if(language=="auto")resources.configuration.locales[0].language else language
        val labels=StudioLabels(this,locale?.takeIf {it in listOf("zh","ja","ko","en")} ?: "en")
        words=labels
        actions=panelBar()
        val back=playerAction().apply {
            text=labels.text("返回工作台")
            setTextColor(Color.WHITE)
            setOnClickListener {leavePlayer()}
        }
        replay=playerAction().apply {
            text=labels.text("重播")
            setTextColor(Color.WHITE)
            setOnClickListener {if(transportAllowed){UnityPlayer.UnitySendMessage("KivotosCutIn","Replay","");playing(true)}}
        }
        status=TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize=12f;setTextColor(0xfff1f6ff.toInt());setPadding(dp(8),0,dp(4),0)
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            setOnClickListener {
                if(detail.isNotEmpty())playerDialog=android.app.AlertDialog.Builder(this@StudioUnityActivity)
                    .setMessage(detail).setPositiveButton(android.R.string.ok,null)
                    .setOnDismissListener {if(playerDialog===it)playerDialog=null}.show()
            }
        }
        actions.addView(android.widget.ImageView(this).apply {setImageResource(R.drawable.studio_mark)},LinearLayout.LayoutParams(dp(29),dp(29)))
        actions.addView(back)
        actions.addView(status,LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(replay)
        preview=playerAction().apply {
            text=labels.text("预览成品")
            setTextColor(Color.WHITE)
            visibility=View.GONE
        }
        exporter=UnityFrameExport(this,labels,saved@{uri,kind->
            if(!playbackAllowed)return@saved
            preview.visibility=if(kind==OutputKind.PNG)View.GONE else View.VISIBLE
            preview.setOnClickListener {if(playbackAllowed)previewResult(uri,kind,labels)}
        }) progress@{message,working->
            if(!playbackAllowed)return@progress
            captureUi=working
            if(working)scrub.cancel()
            seek.isEnabled=!working
            transportIcon.isEnabled=!working
            preview.isEnabled=!working
            detail=message;status.text=message
            export.text=labels.text(if(working)"取消导出" else "导出")
            replay.isEnabled=!working
            transport.animate().cancel()
            transport.alpha=1f
            transport.visibility=if(working || exiting || actions.visibility!=View.VISIBLE)View.GONE else View.VISIBLE
        }
        export=playerAction(emphasized=true).apply {
            text=labels.text("导出")
            setOnClickListener {
                when {
                    captureUi || exporter.capturing -> exporter.cancel()
                    transportAllowed -> exporter.choose(durationSeconds)
                }
            }
        }
        actions.addView(export)
        actions.addView(preview)
        actions.addView(playerAction().apply{text="ⓘ";contentDescription=labels.text("详情");setOnClickListener {status.performClick()}})
        backdrop=View(this).apply {
            contentDescription=labels.text("显示或隐藏播放控件")
            setOnClickListener {
                if(replay.isEnabled && transportAllowed){
                    val visibility=if(actions.visibility==View.VISIBLE)View.GONE else View.VISIBLE
                    listOf(actions,transport).forEach {bar->
                        bar.animate().cancel()
                        if(visibility==View.VISIBLE){bar.alpha=0f;bar.visibility=View.VISIBLE}
                        bar.animate().alpha(if(visibility==View.VISIBLE)1f else 0f).setDuration(180).withEndAction{if(playbackAllowed)bar.visibility=visibility}.start()
                    }
                }
            }
        }
        addContentView(backdrop,FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT))
        loadingText=TextView(this).apply {
            setTextColor(Color.WHITE);textSize=14f
            fontFeatureSettings="tnum"
            setPadding(dp(12),0,dp(4),0)
        }
        loading=panelBar().apply {
            setPadding(dp(14),dp(12),dp(14),dp(12))
            addView(android.widget.ProgressBar(context).apply {
                indeterminateTintList=android.content.res.ColorStateList.valueOf(sky)
            },LinearLayout.LayoutParams(dp(22),dp(22)))
            addView(loadingText)
        }
        addContentView(loading,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        addContentView(actions,barPosition(Gravity.TOP))
        transport=panelBar()
        transportIcon=android.widget.ImageButton(this).apply {
            setBackgroundColor(Color.TRANSPARENT);setColorFilter(sky)
            setOnClickListener {if(transportAllowed){UnityPlayer.UnitySendMessage("KivotosCutIn","Toggle","");playing(!isPlaying)}}
        }
        playing(false)
        clock=TextView(this).apply {fontFeatureSettings="tnum";setTextColor(Color.WHITE);textSize=12f;typeface=android.graphics.Typeface.MONOSPACE}
        seek=android.widget.SeekBar(this).apply {
            progressTintList=android.content.res.ColorStateList.valueOf(sky)
            thumbTintList=progressTintList
            contentDescription=labels.text("时间轴")
            setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar:android.widget.SeekBar){scrub.start(transportAllowed)}
                override fun onStopTrackingTouch(bar:android.widget.SeekBar){
                    scrub.stop(transportAllowed)?.let(::seekTo)
                }
                override fun onProgressChanged(bar:android.widget.SeekBar,value:Int,fromUser:Boolean){
                    clock.text=transportClock(value,bar.max)
                    if(fromUser && transportAllowed)scrub.change(value)?.let(::seekTo)
                }
            })
        }
        transport.addView(transportIcon,LinearLayout.LayoutParams(dp(44),dp(44)));transport.addView(seek,LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
        transport.addView(clock)
        addContentView(transport,barPosition(Gravity.BOTTOM))
        if(android.os.Build.VERSION.SDK_INT>=33)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::leavePlayer)
        bindSession()
    }

    override fun onPause() {
        // Unity cannot deliver EndOfFrame while the player is suspended.
        if(::exporter.isInitialized)exporter.foreground(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if(::exporter.isInitialized)exporter.foreground(true)
    }

    override fun onNewIntent(intent: Intent) {
        val playerIntent=Intent(intent).setData(null).also {it.removeExtra(STUDIO_RETURN_LINK)}
        super.onNewIntent(playerIntent)
        setIntent(playerIntent)
        if(intent.action==STUDIO_RETURN_LINK) {
            nextLink=intent.getStringExtra(STUDIO_RETURN_LINK)?.let(android.net.Uri::parse)
            leavePlayer()
        } else bindSession()
    }

    // Called only on the UI thread, including UnityBundleBridge's posted callbacks.
    private fun resetPlayerUi(failed:Boolean) {
        playerDialog?.dismiss();playerDialog=null
        exporter.resetRange() // invalidates pending publication, cancels the worker and closes its dialogs
        captureUi=false;scrub.cancel();durationSeconds=0f
        playing(false)
        actions.animate().cancel();actions.alpha=1f;actions.visibility=View.VISIBLE
        transport.animate().cancel();transport.alpha=1f;transport.visibility=View.GONE
        for(control in listOf(replay,export,preview,seek,transportIcon))control.isEnabled=!failed
        replay.visibility=View.GONE;export.visibility=View.GONE;preview.visibility=View.GONE
        export.text=words.text("导出")
        backdrop.isEnabled=!failed
        backdrop.setBackgroundColor(if(failed)0xff0e1523.toInt() else Color.TRANSPARENT)
        status.maxLines=if(failed)3 else 1
        loading.visibility=if(failed)View.GONE else View.VISIBLE
        loadingText.text=words.text("正在读取本机演出依赖")
        status.text=if(UnityBundleBridge.active)UnityBundleBridge.timelineName() else ""
        detail=""
    }

    private fun bindSession() {
        exiting=false
        playback=null // ignore resetRange's synchronous status during a rebind
        resetPlayerUi(false)
        val current=UnityBundleBridge.playbackGate ?: return leavePlayer()
        playback=current
        var shown=false
        fun showFailure(message:String) {
            if(shown || exiting || current!==UnityBundleBridge.playbackGate)return
            shown=true
            resetPlayerUi(true)
            detail=words.text(message)
            status.text=detail
            // Detail remains tappable; no modal over Back or while the Activity is paused.
        }
        fun previewNotice()=if(current===UnityBundleBridge.playbackGate)
            UnityBundleBridge.currentHaloPreviewNotice?.let {words.text(it)} else null
        UnityBundleBridge.onStatus=statusUpdate@{message->
            current.failure?.let {showFailure(it);return@statusUpdate}
            if(!playbackAllowed || captureUi)return@statusUpdate
            detail=words.text(message)
            if(durationSeconds==0f)loadingText.text=detail
            val restricted=previewNotice()
            status.text=restricted ?: UnityBundleBridge.timelineName()
            if(restricted!=null){
                detail=restricted
                status.maxLines=2
                export.visibility=View.GONE
            }
        }
        UnityBundleBridge.onReady=ready@{duration->
            // A late first-frame callback must never replace progress, restart
            // playback or re-enable the transport during capture/unload.
            // resetRange() retires the previous capture UI before its worker finishes.
            // A new session's only ready event must survive that brief overlap.
            if(!playbackAllowed || captureUi)return@ready
            loading.visibility=View.GONE
            durationSeconds=duration
            seek.max=Math.round(duration*1000)
            seek.progress=0
            // A new clock needs a width even when the old position was also zero.
            clock.text=transportClock(0,seek.max)
            transport.visibility=View.VISIBLE;replay.visibility=View.VISIBLE
            val restricted=previewNotice()
            export.visibility=if(restricted==null)View.VISIBLE else View.GONE
            playing(true)
            status.text=restricted ?: UnityBundleBridge.timelineName()
            if(restricted!=null){detail=restricted;status.maxLines=2}
        }
        UnityBundleBridge.onPosition={value->
            // Player positions exclude capture samples. Keep tracking a resumed
            // preview even while the controls are hidden during muxing.
            if(playbackAllowed && durationSeconds>0f && !dragging){
                seek.progress=value
                if(seek.max>0 && value>=seek.max)playing(false)
            }
        }
        previewNotice()?.let {detail=it;status.text=it;status.maxLines=2}
        current.failure?.let(::showFailure) // also covers failure before bind or Activity recreation
    }

    private fun previewResult(uri:android.net.Uri,kind:OutputKind,labels:StudioLabels) {
        val media=ExportPreview(this,uri,kind,labels).apply {minimumHeight=(resources.displayMetrics.heightPixels*.52f).toInt()}
        playerDialog=android.app.AlertDialog.Builder(this).setTitle(labels.text("预览成品")).setView(media)
            .setPositiveButton(android.R.string.ok,null)
            .setOnDismissListener {if(playerDialog===it)playerDialog=null}.show()
    }

    @Deprecated("Unity uses the classic Activity input path")
    override fun onBackPressed() = leavePlayer()

    private fun leavePlayer() {
        if(exiting)return
        exiting=true
        exporter.resetRange()
        replay.isEnabled=false
        // The native unload path also works before the C# scene has finished booting.
        mUnityPlayer.unload()
    }

    override fun onUnityPlayerUnloaded() {
        runOnUiThread {
            UnityBundleBridge.finished()
            val workbench=Intent(this,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            nextLink?.let {workbench.action=Intent.ACTION_VIEW;workbench.data=it}
            nextLink=null
            startActivity(workbench)
        }
    }

    @Deprecated("Unity uses Activity result callbacks")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(playbackAllowed)exporter.save(requestCode,data.singleExportReply(resultCode))
    }

    override fun onDestroy() {
        exiting=true
        playerDialog?.dismiss();playerDialog=null
        exporter.close()
        UnityBundleBridge.onStatus=null
        UnityBundleBridge.onPosition=null
        UnityBundleBridge.onReady=null
        UnityBundleBridge.finished()
        super.onDestroy()
    }
}
