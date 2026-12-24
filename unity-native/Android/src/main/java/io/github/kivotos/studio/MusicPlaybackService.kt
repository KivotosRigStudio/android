package io.github.kivotos.studio

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.*
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.roundToLong

class MusicPlaybackService:Service() {
    companion object {
        const val OPEN="io.github.kivotos.studio.OPEN_MUSIC"
        private const val CHANNEL="studio_music"
        private const val ID=304
    }
    private val music by lazy {PhoneMusic.get(this)}
    private val manager by lazy {getSystemService(NotificationManager::class.java)}
    private val audio by lazy {getSystemService(AudioManager::class.java)}
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener {change->
            when(change){
                AudioManager.AUDIOFOCUS_GAIN->{
                    duck=false
                    volume()
                    if(interrupted && music.canPlay)play(true)
                    interrupted=false
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK->{duck=true;volume()}
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT->{
                    interrupted=wantsPlay
                    pause(keepFocus=true)
                }
                AudioManager.AUDIOFOCUS_LOSS->{interrupted=false;pause()}
            }
        }.build()
    private val noisy=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){
            if(intent.action==AudioManager.ACTION_AUDIO_BECOMING_NOISY){interrupted=false;pause()}
        }
    }
    private var duck=false
    private var interrupted=false
    private var focused=false
    private var promoted=false
    private var wantsPlay=false
    private var player:MediaPlayer?=null
    private var prepare:Job?=null
    private var timer:Job?=null
    private var loopFrom=0L
    private var loopEnd=0L
    private val failed=mutableSetOf<String>()
    private lateinit var session:MediaSession
    private lateinit var open:PendingIntent

    override fun onCreate(){
        super.onCreate()
        music.service=this
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"音乐播放",NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            setSound(null,null)
            enableVibration(false)
        })
        open=PendingIntent.getActivity(this,0,Intent(this,StudioActivity::class.java).setAction(OPEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session=MediaSession(this,"Kivotos Music").apply {
            setSessionActivity(open)
            setCallback(object:MediaSession.Callback(){
                override fun onPlay()=play(true)
                override fun onPause()=play(false)
                override fun onSkipToNext()=skip(1)
                override fun onSkipToPrevious()=skip(-1)
                override fun onSeekTo(pos:Long)=seek(pos)
                override fun onStop()=stopSmoothly()
                override fun onCustomAction(action:String,extras:Bundle?){
                    if(action=="stop")stopSmoothly()
                }
                override fun onSkipToQueueItem(id:Long){
                    order?.let {if(id in 0L until it.queue.size.toLong())select(it.jump(id.toInt()))}
                }
            })
        }
        val filter=IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if(Build.VERSION.SDK_INT>=33)registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(noisy,filter)
    }
    override fun onBind(intent:Intent):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val song=music.track
        if(song==null)finishPlayback()
        else when(intent?.action){
            "previous"->skip(-1)
            "next"->skip(1)
            "play"->play(true)
            "pause"->play(false)
            "stop"->stopSmoothly()
            "dismiss"->if(!wantsPlay)finishPlayback()
            else->music.initialQueue?.let {
                music.initialQueue=null
                load(it,music.canPlay,position=music.seconds)
            }
        }
        return START_NOT_STICKY
    }

    internal var order by mutableStateOf<MusicQueue?>(null)
        private set
    internal var sleepMinutes by mutableIntStateOf(0)
        private set
    internal var remaining by mutableIntStateOf(0)
        private set
    private var sleepJob:Job?=null
    private var ending=false
    private var fadeJob:Job?=null
    private var envelope=1f
    private var nextPlayer:MediaPlayer?=null
    private var prefetch:Job?=null
    private var linked=false
    private val repeatOne get()=music.loop && order?.inserted!=true && sleepMinutes!=-1

    internal fun select(next:MusicQueue){
        failed.clear()
        music.error=""
        interrupted=false
        if(sleepMinutes==-1)setSleep(0)
        fadeOut {load(next,music.canPlay)}
    }
    internal fun skip(direction:Int){order?.let {select(it.step(direction))}}
    internal fun refresh(next:MusicQueue){
        order=next
        music.track=next.current
        dropNext()
        updateLoop()
        syncQueue()
        updateMetadata()
    }
    private fun syncQueue(){
        val list=order?:return
        val at=list.queueIndex
        session.setQueue((maxOf(0,at-5)..minOf(at+12,list.queue.lastIndex)).map {i->
            val song=list.queue[i]
            val info=music.catalog.resolve(song)
            MediaSession.QueueItem(MediaDescription.Builder().setTitle(info.title).setSubtitle(info.artist)
                .setMediaId(song.getString("name")).build(),i.toLong())
        })
    }
    private fun failed(song:JSONObject,message:String){
        failed+=song.trackPath()
        val list=order?:return
        val next=(1..list.queue.size).firstNotNullOfOrNull {i->
            list.step(i).takeUnless {it.current.trackPath() in failed}
        }
        if(next==null || music.files.authorizedAssetLease()==null){
            music.error=message
            finishPlayback()
        }else{
            music.error="已跳过无法播放的曲目 · "+music.catalog.resolve(song).title
            load(next,wantsPlay)
        }
    }
    private fun preparePlayer(p:MediaPlayer,song:JSONObject,ready:()->Unit):Job {
        val region=checkNotNull(music.region)
        fun error(message:String){
            when(p){
                player->failed(song,message)
                nextPlayer->{
                    android.util.Log.w("KRS",message)
                    if(linked)player?.setNextMediaPlayer(null)
                    linked=false
                    nextPlayer=null
                    p.release()
                }
            }
        }
        return scope.launch {
            var fd:ParcelFileDescriptor?=null
            try {
                withContext(Dispatchers.IO){fd=music.files.openAsset(region,song.trackPath())}
                p.setAudioAttributes(attributes)
                p.setWakeMode(applicationContext,PowerManager.PARTIAL_WAKE_LOCK)
                p.setDataSource(checkNotNull(fd).fileDescriptor)
                p.setOnErrorListener {_,what,extra->error("无法解码此音频 · $what / $extra");true}
                p.setOnPreparedListener {if(player===p || nextPlayer===p)ready()}
                p.setOnSeekCompleteListener {
                    if(player===p){
                        music.seconds=p.currentPosition/1000f
                        state()
                    }
                }
                p.setOnCompletionListener {if(player===p && wantsPlay)complete(p)}
                p.prepareAsync()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){error(e.message?:"音频读取失败")}
            finally {fd?.close()}
        }
    }
    private fun load(next:MusicQueue,run:Boolean,chained:MediaPlayer?=null,position:Float=0f){
        releasePlayer()
        order=next
        val song=next.current
        music.track=song
        music.seconds=position
        music.duration=song.getDouble("duration").toFloat()
        music.pending=chained==null
        music.playing=chained!=null
        wantsPlay=run
        syncQueue()
        if(chained!=null){
            player=chained
            music.duration=chained.duration/1000f
            updateLoop()
            started(chained,false)
            updateMetadata()
            return
        }
        updateMetadata()
        val p=MediaPlayer()
        player=p
        prepare=preparePlayer(p,song){
            music.pending=false
            music.duration=p.duration/1000f
            updateLoop()
            if(position>0)seek((position*1000).toLong())
            updateMetadata()
            play(wantsPlay)
        }
    }
    private fun complete(p:MediaPlayer){
        val list=order?:return
        when {
            sleepMinutes==-1->sleepNow()
            repeatOne->{seek(loopFrom);p.start()}
            else->{
                val prepared=nextPlayer?.takeIf {linked}
                if(prepared!=null){
                    nextPlayer=null
                    linked=false
                    prefetch=null
                }
                failed.clear()
                load(list.step(1),true,prepared)
            }
        }
    }
    private fun prepareNext(p:MediaPlayer){
        val list=order?:return
        if(!wantsPlay || prefetch!=null || repeatOne || sleepMinutes==-1 || ending)return
        val song=list.step(1).current
        val standby=MediaPlayer()
        nextPlayer=standby
        prefetch=preparePlayer(standby,song){
            try {
                val level=music.gainFor(song)*(if(duck).2f else 1f)
                standby.setVolume(level,level)
                p.setNextMediaPlayer(standby)
                linked=true
            }catch(e:IllegalStateException){
                android.util.Log.w("KRS","Cannot chain this decoder",e)
                standby.release()
                nextPlayer=null
            }
        }
    }
    private fun dropNext(){
        prefetch?.cancel()
        prefetch=null
        if(linked)player?.setNextMediaPlayer(null)
        linked=false
        nextPlayer?.release()
        nextPlayer=null
    }
    private fun updateLoop(){
        val song=music.track?:return
        val p=player?:return
        if(music.pending)return
        val window=if(repeatOne)song.loopWindow(music.duration) else null
        loopFrom=((window?.start?:0f)*1000).roundToLong()
        loopEnd=((window?.endInclusive?:0f)*1000).roundToLong()
        p.isLooping=repeatOne && window==null
    }
    internal fun volume(){
        if(music.pending)return
        val multiplier=envelope*(if(duck).2f else 1f)
        val gain=music.gain*multiplier
        player?.setVolume(gain,gain)
        if(linked)order?.let {
            val next=music.gainFor(it.step(1).current)*multiplier
            nextPlayer?.setVolume(next,next)
        }
    }
    private fun fade(target:Float,ms:Long,done:()->Unit={}){
        fadeJob?.cancel()
        val from=envelope
        val start=SystemClock.elapsedRealtime()
        fadeJob=scope.launch {
            while(true){
                val t=((SystemClock.elapsedRealtime()-start).toFloat()/ms).coerceAtMost(1f)
                envelope=from+(target-from)*t
                volume()
                if(t==1f)break
                delay(16)
            }
            done()
        }
    }
    private fun fadeOut(ms:Long=150,done:()->Unit){
        if(music.playing){
            // A completion callback during the fade must not start the next track.
            wantsPlay=false
            dropNext()
            fade(0f,ms,done)
        }else done()
    }
    internal fun stopSmoothly()=fadeOut {finishPlayback()}
    internal fun play(run:Boolean){
        interrupted=false
        if(!run || !music.canPlay){
            if(run || !music.canPlay)pause() else fadeOut {pause()}
            return
        }
        val p=player?:return
        wantsPlay=true
        if(music.pending){publish();return}
        if(music.playing){if(!ending)fade(1f,150);return}
        // Android 15+ requires a visible activity or an active FGS before requesting focus.
        if(!promoted)publish()
        if(!wantsPlay)return
        if(!focused)focused=audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if(!focused){
            music.error="无法获得音频焦点"
            pause()
            return
        }
        started(p,true)
        publish()
    }
    private fun started(p:MediaPlayer,manual:Boolean){
        envelope=if(manual)0f else 1f
        volume()
        if(manual){p.start();fade(1f,160)}
        music.playing=true
        music.record(checkNotNull(music.track))
        timer=scope.launch {
            var last=-1L
            val end=p.duration.toLong()
            while(isActive && player===p && music.playing){
                val now=p.currentPosition.toLong()
                if(wantsPlay && loopEnd>0 && now>=loopEnd)seek(loopFrom)
                else {
                    music.seconds=now/1000f
                    if(now<last)state()
                }
                if(wantsPlay && sleepMinutes==-1 && !ending && end-now<=1500)endWithFade(maxOf(1L,end-now))
                else if(end-now<=8000 && !ending)prepareNext(p)
                last=now
                val boundary=if(sleepMinutes==-1 && !ending)end-1500 else loopEnd
                val interval=if(music.foreground)180L else 1000L
                delay(if(boundary>now)(boundary-now).coerceIn(10,interval) else interval)
            }
        }
    }
    private fun pause(keepFocus:Boolean=false){
        wantsPlay=false
        timer?.cancel()
        fadeJob?.cancel()
        ending=false
        if(music.playing)player?.let {if(it.isPlaying)it.pause();music.seconds=it.currentPosition/1000f}
        music.playing=false
        if(!keepFocus)abandonFocus()
        publish()
    }

    internal fun setSleep(minutes:Int){
        sleepJob?.cancel()
        if(ending){ending=false;fade(1f,150)}
        sleepMinutes=minutes
        remaining=minutes.coerceAtLeast(0)*60
        dropNext()
        updateLoop()
        if(minutes<=0)return
        val until=SystemClock.elapsedRealtime()+minutes*60000L
        sleepJob=scope.launch {
            while(isActive){
                val left=until-SystemClock.elapsedRealtime()
                remaining=((left+999)/1000).toInt().coerceAtLeast(0)
                if(left<=1500){endWithFade(maxOf(1L,left));return@launch}
                delay(minOf(left-1500,1000L))
            }
        }
    }
    private fun endWithFade(ms:Long){
        ending=true
        fadeOut(ms){sleepNow()}
    }
    private fun sleepNow(){
        val endOfTrack=sleepMinutes==-1
        pause()
        if(endOfTrack)music.seconds=0f
        music.initialQueue=order
        music.pending=false
        finishPlayback(sleeping=true)
    }
    private fun abandonFocus(){
        if(focused)audio.abandonAudioFocusRequest(focus)
        focused=false
        duck=false
    }
    internal fun seek(position:Long){
        val p=player?:return
        if(music.pending)return
        val value=position.coerceIn(0,p.duration.toLong())
        music.seconds=value/1000f
        p.seekTo(value,MediaPlayer.SEEK_CLOSEST)
        state()
    }
    internal fun permissionChanged(){
        if(!music.canPlay)play(false) else publish()
    }

    private fun state(){
        val mode=when {
            music.pending && wantsPlay->PlaybackState.STATE_BUFFERING
            music.playing->PlaybackState.STATE_PLAYING
            else->PlaybackState.STATE_PAUSED
        }
        val actions=PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
        val state=PlaybackState.Builder().setActions(actions)
            .setActiveQueueItemId(order?.queueIndex?.toLong()?:-1L)
            .setState(mode,(music.seconds*1000).toLong(),if(music.playing)1f else 0f,SystemClock.elapsedRealtime())
        // Android 13+ builds the expanded card from session actions instead of notification buttons.
        if(Build.VERSION.SDK_INT>=33)state.addCustomAction("stop","停止",android.R.drawable.ic_menu_close_clear_cancel)
        session.setPlaybackState(state.build())
    }
    internal fun updateMetadata(){
        val song=music.track?:return
        val info=music.catalog.resolve(song)
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE,info.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST,info.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM,"Blue Archive OST · "+song.getString("name"))
            .putLong(MediaMetadata.METADATA_KEY_DURATION,(music.duration*1000).toLong())
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,music.art)
            .build())
        publish()
    }
    private fun command(action:String)=PendingIntent.getService(this,0,
        Intent(this,MusicPlaybackService::class.java).setAction(action),PendingIntent.FLAG_IMMUTABLE)
    private fun notification(info:MusicTitle):Notification {
        fun action(icon:Int,label:String,key:String)=Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this,icon),label,command(key)).build()
        return Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(info.title).setContentText(info.artist)
            .setLargeIcon(music.art).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false).setOnlyAlertOnce(true)
            .setOngoing(wantsPlay).setDeleteIntent(command("dismiss"))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(action(android.R.drawable.ic_media_previous,"上一首","previous"))
            .addAction(if(wantsPlay)action(android.R.drawable.ic_media_pause,"暂停","pause")
                else action(android.R.drawable.ic_media_play,"播放","play"))
            .addAction(action(android.R.drawable.ic_media_next,"下一首","next"))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel,"停止","stop"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0,1,2))
            .build()
    }
    private fun publish(){
        val song=music.track?:return
        state()
        val allowed=music.notificationsAllowed
        session.isActive=allowed
        if(!allowed){
            if(promoted)stopForeground(STOP_FOREGROUND_REMOVE)
            else manager.cancel(ID)
            promoted=false
            return
        }
        val card=notification(music.catalog.resolve(song))
        if(wantsPlay && !promoted){
            try {
                startForeground(ID,card,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            }catch(e:IllegalStateException){
                // A system focus gain may arrive after the background start exemption expired.
                music.error=e.message?:"无法启动后台播放"
                pause()
                return
            }
            promoted=true
        }else{
            if(!wantsPlay && promoted){
                stopForeground(STOP_FOREGROUND_DETACH)
                promoted=false
            }
            manager.notify(ID,card)
        }
    }
    private fun releasePlayer(){
        fadeJob?.cancel()
        ending=false
        dropNext()
        prepare?.cancel()
        timer?.cancel()
        player?.release()
        player=null
    }
    internal fun finishPlayback(sleeping:Boolean=false){
        sleepJob?.cancel()
        sleepMinutes=0
        interrupted=false
        wantsPlay=false
        releasePlayer()
        abandonFocus()
        if(!sleeping)music.clear()
        music.service=null
        session.isActive=false
        stopForeground(STOP_FOREGROUND_REMOVE)
        promoted=false
        manager.cancel(ID)
        stopSelf()
    }
    override fun onDestroy(){
        unregisterReceiver(noisy)
        scope.cancel()
        releasePlayer()
        abandonFocus()
        session.release()
        if(music.service===this){
            music.service=null
            manager.cancel(ID)
            music.clear()
        }
        super.onDestroy()
    }
}
