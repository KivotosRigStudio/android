package io.github.kivotos.studio

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.asImageBitmap
import com.unity3d.player.*
import rikka.shizuku.Shizuku

class StudioActivity : ComponentActivity(), IUnityPlayerLifecycleEvents, IUnityPermissionRequestSupport, IUnityPlayerSupport {
    // Unity's Activity entry point looks up this field by name.
    protected lateinit var mUnityPlayer: UnityPlayerForActivityOrService
    internal lateinit var desk: PhoneStudio
    private val notificationPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()){
        desk.music.notificationDenied=!it
        desk.music.service?.permissionChanged()
    }
    internal fun requestMusicNotifications(){
        if(android.os.Build.VERSION.SDK_INT>=33 && !desk.music.notificationsAllowed &&
            !desk.prefs.getBoolean("musicNotificationAsked",false)){
            desk.prefs.edit().putBoolean("musicNotificationAsked",true).apply()
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 42) runOnUiThread {
            if (result == 0) desk.connect(desk.requestedRegion) else desk.notice = "未授权 Shizuku，仍可导入本地模型"
            desk.requestedRegion=null
        }
    }
    private val received = Shizuku.OnBinderReceivedListener { runOnUiThread { desk.binderReady() } }
    private val lost = Shizuku.OnBinderDeadListener { runOnUiThread { desk.disconnected() } }

    // Unity reasserts the sensor orientation on its render thread when the surface is resized.
    override fun setRequestedOrientation(orientation: Int) {
        if (::desk.isInitialized && desk.full && android.os.Looper.myLooper() != mainLooper) return
        super.setRequestedOrientation(orientation)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(state)
        // An in-place update can retain the previous task's landscape request.
        requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.statusBarColor=android.graphics.Color.TRANSPARENT
        window.navigationBarColor=android.graphics.Color.TRANSPARENT
        window.isStatusBarContrastEnforced=false
        window.isNavigationBarContrastEnforced=false
        window.attributes=window.attributes.apply {
            layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        mUnityPlayer = UnityPlayerForActivityOrService(this,this)
        setContentView(mUnityPlayer.frameLayout)
        mUnityPlayer.frameLayout.requestFocus()
        desk = PhoneStudio(this)
        if(intent.action==MusicPlaybackService.OPEN)desk.showMusic()
        addContentView(ComposeView(this).apply { setContent { PhoneWorkbench(desk) } },
            ViewGroup.LayoutParams(-1,-1))
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(lost)
    }

    fun onStudioReady(api:String,device:String) = runOnUiThread {
        desk.graphics = api
        desk.gpu = device
        android.util.Log.i("KRS","Renderer=$api GPU=$device light=${desk.performance.light}")
        desk.look.apply()
        if(desk.waitingForView){desk.waitingForView=false;desk.open()}
    }
    fun studioSchedule(fps:Int):Boolean {
        val active=desk.performance.schedule(fps)
        if(fps>0)runOnUiThread {desk.hints=active}
        return active
    }
    fun studioWork(nanos:Long)=desk.performance.report(nanos)
    fun studioRenderThread() {
        desk.performance.rendererTid=android.os.Process.myTid()
        desk.export.context=android.opengl.EGL14.eglGetCurrentContext()
    }
    fun studioTexture(id:Int)=desk.export.textureReady(id)
    fun openStudioAsset(path:String):Int = desk.openAsset(path)
    fun readStudioSkin(path:String,name:String)=desk.readSkin(path,name)
    private var activeImports=emptyList<ImportedRig>()
    fun readStudioTake():String=desk.payload.also {activeImports=desk.imports}
    fun readStudioModel(index:Int)=activeImports[index].geometry()
    fun readStudioPose(index:Int,seconds:Float)=activeImports[index].pose(seconds)
    fun onStudioPortraitUnavailable(id:Int,region:String) = runOnUiThread {
        if(region==desk.region.slug && desk.portraits[id]==null)desk.portraits.remove(id)
    }
    fun onStudioPortrait(id:Int,region:String,width:Int,height:Int,colors:IntArray) {
        val image=android.graphics.Bitmap.createBitmap(colors,width,height,android.graphics.Bitmap.Config.ARGB_8888)
        image.setHasMipMap(true)
        runOnUiThread {
            if(region==desk.region.slug && id in desk.portraits)desk.keepPortrait(id,image.asImageBitmap())
        }
    }
    fun studioBuffer():java.nio.ByteBuffer=checkNotNull(desk.export.buffer)
    fun onStudioFrame(message:String){desk.export.reply.offer(message)}
    fun onStudioSound(samples:FloatArray,channels:Int,rate:Int,start:Float,gain:Float,pitch:Float){
        desk.export.sounds.add(StudioSound(samples,channels,rate,start,gain,pitch))
    }
    fun onStudioLoad(count:Int,total:Int) = runOnUiThread { desk.status="加载资源 · $count / $total" }
    fun onStudioClosed() = runOnUiThread {
        activeImports=emptyList()
        desk.tuningSeat=-1
        desk.seatParts=emptyList()
        desk.formationClip=0
        desk.duration=0f
        desk.now=0f
        desk.playing=false
        desk.loading=false
        desk.status=""
    }
    fun onStudioOpened(nodes:String,note:String,view:Int) = runOnUiThread {
        desk.renderedPerformance=desk.cut!=null || desk.stage!=null
        desk.camera=view
        desk.seatParts=org.json.JSONObject(nodes).items("slots")
        desk.cast=desk.cast.mapIndexed {i,r->
            if(r.mouth<0)r else r.copy(mouth=desk.seatParts[i].optInt("mouth",-1))
        }
        desk.loading=false
        desk.ready=true
        desk.status=note
        desk.payload=""
        if(desk.tuningSeat>=0){
            desk.applyRigEdit(desk.tuningSeat)
            desk.tuningSeat=-1
        }
    }
    fun onStudioError(message:String) = runOnUiThread {
        desk.tuningSeat=-1
        desk.loading=false
        desk.ready=false
        desk.status=message
        desk.payload=""
    }
    fun onStudioTime(time:Float,duration:Float,playing:Boolean) = runOnUiThread {
        if(!desk.dragging)desk.now=time
        desk.duration=duration
        desk.playing=playing
    }
    fun onFormationPose(id:Int) = runOnUiThread {desk.formationClip=id}
    override fun getUnityPlayerConnection() = mUnityPlayer
    override fun onUnityPlayerUnloaded() { moveTaskToBack(true) }
    override fun onUnityPlayerQuitted() {}
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        mUnityPlayer.newIntent(intent)
        if(intent.action==MusicPlaybackService.OPEN)desk.showMusic()
    }
    override fun onStart() {
        super.onStart()
        desk.music.foreground=true
        desk.music.notificationDenied=desk.prefs.getBoolean("musicNotificationAsked",false) && !desk.music.notificationsAllowed
        desk.music.service?.permissionChanged()
        mUnityPlayer.onStart()
    }
    override fun onStop() {
        if(!isChangingConfigurations)desk.music.leaveForeground()
        mUnityPlayer.onStop()
        super.onStop()
    }
    override fun onPause() {
        if(desk.export.busy)desk.export.stop.cancel()
        desk.look.save()
        mUnityPlayer.onPause()
        super.onPause()
    }
    override fun onResume() { super.onResume(); mUnityPlayer.onResume() }
    override fun onWindowFocusChanged(focus:Boolean) {
        super.onWindowFocusChanged(focus)
        if (!::mUnityPlayer.isInitialized) return
        mUnityPlayer.windowFocusChanged(focus)
        if (focus) WindowCompat.getInsetsController(window,window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        mUnityPlayer.configurationChanged(config)
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_RUNNING_CRITICAL || level == TRIM_MEMORY_RUNNING_LOW)
            mUnityPlayer.onTrimMemory(UnityPlayerForActivityOrService.MemoryUsage.High)
    }
    override fun requestPermissions(request: PermissionRequest) = mUnityPlayer.addPermissionRequest(request)
    override fun onRequestPermissionsResult(code:Int, permissions:Array<String>, results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        mUnityPlayer.permissionResponse(this,code,permissions,results)
    }
    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permission)
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(lost)
        desk.music.detach()
        desk.performance.catalog.close()
        mUnityPlayer.destroy()
        super.onDestroy()
    }
}
