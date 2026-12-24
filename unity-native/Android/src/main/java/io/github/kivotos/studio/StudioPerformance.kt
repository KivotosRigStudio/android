package io.github.kivotos.studio

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

internal class StudioPerformance(private val app:Context) {
    private val memory=app.getSystemService(ActivityManager::class.java)
    private val ram=ActivityManager.MemoryInfo().also {memory.getMemoryInfo(it)}.totalMem
    val light=memory.isLowRamDevice || ram<=4L*1024*1024*1024 || Runtime.getRuntime().availableProcessors()<=4
    val catalog=Executors.newSingleThreadExecutor {task->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        },"KRS Catalog")
    }.asCoroutineDispatcher()

    @Volatile var rendererTid=0
    private var session:PerformanceHintManager.Session?=null
    private var budget=0L
    private var spareFrames=0

    // Called on UnityMain. The render thread registers itself from a GL event.
    fun schedule(fps:Int):Boolean {
        if(Build.VERSION.SDK_INT<31)return false
        session?.close()
        session=null
        if(fps==0)return false
        val main=Process.myTid()
        val render=rendererTid
        val threads=if(render!=0 && render!=main)intArrayOf(main,render) else intArrayOf(main)
        val manager=app.getSystemService(PerformanceHintManager::class.java)
        val target=1_000_000_000L/fps
        session=manager?.createHintSession(threads,target)
        budget=if(fps==30)target else 0L
        spareFrames=0
        Log.i("KRS","ADPF=${session!=null} threads=${threads.joinToString()} target=$fps")
        return session!=null
    }

    fun report(nanos:Long) {
        if(Build.VERSION.SDK_INT<31)return
        val hint=session?:return
        hint.reportActualWorkDuration(nanos)
        // At 30 FPS, favour efficient cores after a second of headroom. Release this
        // preference as soon as a frame exceeds its CPU budget.
        if(Build.VERSION.SDK_INT>=35 && budget>0){
            if(nanos>budget){
                if(spareFrames==30)hint.setPreferPowerEfficiency(false)
                spareFrames=0
            }else if(spareFrames<30){
                spareFrames=if(nanos<budget*3/4)spareFrames+1 else 0
                if(spareFrames==30)hint.setPreferPowerEfficiency(true)
            }
        }
    }
}
