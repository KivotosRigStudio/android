package io.github.kivotos.studio

import android.opengl.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal enum class StageTool(val title:String) { OFF("无操纵柄"), MOVE("移动"), ROTATE("旋转"), SCALE("缩放") }

@Composable
internal fun StageToolPicker(tool:StageTool,set:(StageTool)->Unit) {
    StudioSegmented("操纵柄",StageTool.entries,tool,set){it.title}
}

private data class Handle(val axis:Int,val line:List<Offset>,val sensitivity:Float)
private data class Hit(val handle:Handle,val direction:Offset) {
    fun delta(start:Offset,end:Offset):Float {
        val points=handle.line
        if(points.size>2){
            val centre=(points[0]+points[16])/2f
            val a=points[0]-centre;val b=points[8]-centre
            fun cross(v:Offset,w:Offset)=v.x*w.y-v.y*w.x
            // A ring seen edge-on is a line; its tangent still allows a drag.
            if(abs(cross(a,b))>maxOf(a.getDistanceSquared(),b.getDistanceSquared())*.05f){
                fun angle(point:Offset):Float {
                    val v=point-centre
                    return atan2(cross(a,v),cross(v,b))
                }
                return (angle(end)-angle(start))*(180f/PI.toFloat())
            }
        }
        return dot(end-start,direction)*handle.sensitivity
    }
}
private fun dot(a:Offset,b:Offset)=a.x*b.x+a.y*b.y

private fun hitHandle(handles:List<Handle>,point:Offset,radius:Float):Hit? {
    var best=radius
    var hit:Hit?=null
    for(handle in handles) for((a,b) in handle.line.zipWithNext()){
        val delta=b-a
        val length=delta.getDistance()
        if(length<0.5f)continue
        val dir=delta/length
        val distance=(point-(a+dir*dot(point-a,dir).coerceIn(0f,length))).getDistance()
        if(distance<best){best=distance;hit=Hit(handle,dir)}
    }
    return hit
}

// The handle follows the mesh centre. Transform values stay relative to the selected mount.
private fun localCentre(p:RigPlayback,prop:Boolean):FloatArray {
    val world=StagePose(0f).world(StageMember(p))
    val pelvis=p.actor.nodes.indexOfFirst { it.name.replace(' ','_').equals("Bip001_Pelvis",true) }
    if(!prop && pelvis>=0)return world[pelvis].copyOfRange(12,15)
    var minX=Float.POSITIVE_INFINITY;var minY=minX;var minZ=minX
    var maxX=Float.NEGATIVE_INFINITY;var maxY=maxX;var maxZ=maxX
    for(mesh in p.actor.meshes)if(p.actor.nodes[mesh.node].let {it.visible && it.rendererEnabled}){
        skinnedVertices(mesh,world){x,y,z->
            minX=minOf(x,minX);minY=minOf(y,minY);minZ=minOf(z,minZ)
            maxX=maxOf(x,maxX);maxY=maxOf(y,maxY);maxZ=maxOf(z,maxZ)
        }
    }
    return if(minX.isFinite())floatArrayOf((minX+maxX)/2,(minY+maxY)/2,(minZ+maxZ)/2)
           else FloatArray(3)
}

private fun handles(member:StageMember,centre:FloatArray,tool:StageTool,camera:RigCamera,time:Float,
                    shot:StageMember?,width:Int,height:Int,extent:Float):List<Handle> {
    val pose=StagePose(time)
    val parent=member.anchor?.let { matrixProduct(pose.model(it.host),pose.world(it.host)[it.node]) }
        ?: FloatArray(16).also {Matrix.setIdentityM(it,0)}
    val model=pose.model(member)
    val cinematic=shot?.playback?.shotCamera?.camera(time,16f/9)?.let {pose.mountedView(shot,it)}
    val vp=cinematic ?: editorViewProjection(camera,width,height)
    val w=if(cinematic==null)width else minOf(width,(height*16f/9).roundToInt())
    val h=if(cinematic==null)height else (w*9f/16).roundToInt().coerceAtLeast(1)
    val pivot=FloatArray(4)
    Matrix.multiplyMV(pivot,0,model,0,floatArrayOf(centre[0],centre[1],centre[2],1f),0)
    fun project(x:Float,y:Float,z:Float):Offset? {
        val clip=FloatArray(4)
        Matrix.multiplyMV(clip,0,vp,0,floatArrayOf(x,y,z,1f),0)
        if(clip[3]<=0f || abs(clip[2])>clip[3])return null
        return Offset(width*.5f+w*.5f*clip[0]/clip[3],height*.5f-h*.5f*clip[1]/clip[3])
    }
    val origin=project(pivot[0],pivot[1],pivot[2]) ?: return emptyList()
    // Translate in parent space, scale in object space. Euler angle edits follow Y, then X, then Z.
    val yawBasis=parent.copyOf().also {Matrix.rotateM(it,0,member.place.yaw,0f,1f,0f)}
    val pitchBasis=yawBasis.copyOf().also {Matrix.rotateM(it,0,member.place.pitch,1f,0f,0f)}
    fun axisVector(basis:FloatArray,axis:Int):Offset? {
        val i=axis*4
        val factor=.01f
        val q=project(pivot[0]+basis[i]*factor,pivot[1]+basis[i+1]*factor,pivot[2]+basis[i+2]*factor) ?: return null
        return (q-origin)/factor
    }
    return buildList {
        for(axis in 0..2){
            val basis=when(tool){
                StageTool.MOVE->parent
                StageTool.SCALE->model
                StageTool.ROTATE->when(axis){0->yawBasis;1->parent;else->pitchBasis}
                StageTool.OFF->return@buildList
            }
            if(tool==StageTool.ROTATE){
                val a=axisVector(basis,(axis+1)%3) ?: continue
                val b=axisVector(basis,(axis+2)%3) ?: continue
                val length=maxOf(a.getDistance(),b.getDistance())
                if(length<.01f)continue
                val factor=extent/length
                val points=List(33){i->
                    val angle=i*2*PI/32
                    origin+(a*cos(angle).toFloat()+b*sin(angle).toFloat())*factor
                }
                add(Handle(axis,points,(180/PI/extent).toFloat()))
            }else{
                val v=axisVector(basis,axis) ?: continue
                val length=v.getDistance()
                if(length<.01f)continue
                val maxProjection=(0..2).maxOf {axisVector(basis,it)?.getDistance() ?: 0f}
                if(length<maxProjection*.10f)continue
                val dir=v/length
                val sensitivity=if(tool==StageTool.MOVE)1f/length else (if(member.place.axisScale(axis)<0f)-1f else 1f)/extent
                add(Handle(axis,listOf(origin+dir*(extent*.12f),origin+dir*extent),sensitivity))
            }
        }
    }
}

internal fun dragPlacement(p:Placement,tool:StageTool,axis:Int,delta:Float,independent:Boolean):Placement {
    fun move(value:Float)=(value+delta).coerceIn(-3f,3f)
    fun angle(value:Float)=((value+delta+180f)%360f+360f)%360f-180f
    return when(tool){
        StageTool.OFF->p
        StageTool.MOVE->when(axis){0->p.copy(x=move(p.x));1->p.copy(y=move(p.y));else->p.copy(z=move(p.z))}
        StageTool.ROTATE->when(axis){0->p.copy(pitch=angle(p.pitch));1->p.copy(yaw=angle(p.yaw));else->p.copy(roll=angle(p.roll))}
        StageTool.SCALE->if(independent)p.withAxisScale(axis,(p.axisScale(axis)+delta).coerceIn(-3f,3f))
                         else p.copy(scale=(p.scale+delta).coerceIn(.05f,3f))
    }
}

@Composable
internal fun StageManipulator(modifier:Modifier,member:StageMember?,tool:StageTool,independent:Boolean,camera:RigCamera,
                              time:Float,shot:StageMember?,change:(Placement)->Unit,panCamera:(Offset,Float,Boolean)->Unit,
                              pause:()->Unit,tap:()->Unit,pickup:PickupSession?=null,onPickupPlay:()->Unit={}) {
    val density=LocalDensity.current
    val extent=with(density){52.dp.toPx()}
    val tolerance=with(density){13.dp.toPx()}
    val active=member?.takeIf {tool!=StageTool.OFF}
    val centre=remember(active?.playback,independent){active?.let {localCentre(it.playback,independent)}}
    val currentChange by rememberUpdatedState(change)
    val currentPan by rememberUpdatedState(panCamera)
    val currentPause by rememberUpdatedState(pause)
    val currentTap by rememberUpdatedState(tap)
    val currentPlace by rememberUpdatedState(active?.place)
    val currentMember by rememberUpdatedState(member)
    val currentCamera by rememberUpdatedState(camera)
    val currentTime by rememberUpdatedState(time)
    val currentPlay by rememberUpdatedState(onPickupPlay)
    val focused=LocalWindowInfo.current.isWindowFocused
    val student=pickup?.takeIf {focused && tool==StageTool.OFF && !independent && shot==null}
    BackHandler(enabled=student?.dragging==true){student?.cancel()}
    BoxWithConstraints(modifier){
        val w=constraints.maxWidth;val h=constraints.maxHeight
        val lines=remember(active,centre,tool,camera,time,shot,w,h,extent){
            if(active!=null && centre!=null && w>0 && h>0)handles(active,centre,tool,camera,time,shot,w,h,extent) else emptyList()
        }
        val currentLines by rememberUpdatedState(lines)
        val outline=MaterialTheme.colorScheme.surface
        // Keep the gesture alive when a re-grab swaps idle for the held take.
        // Changing student, window focus, tool or viewport instead cancels it.
        Canvas(Modifier.matchParentSize().pointerInput(active?.playback,tool,independent,student,w,h){
            awaitEachGesture {
                val down=awaitFirstDown()
                val target=currentMember
                val primary=down.type!=PointerType.Mouse || currentEvent.buttons.isPrimaryPressed
                if(primary && student!=null && target!=null && student.active && student.slot.playback===target.playback){
                    val plane=pickupPlane(target,currentCamera,currentTime,w,h,down.position.x,down.position.y)
                    if(plane!=null && student.grab()){
                        down.consume()
                        try {
                            currentPlay()
                            while(student.dragging){
                                val event=awaitPointerEvent()
                                val pointer=event.changes.firstOrNull {it.id==down.id}
                                // Android dispatches a consumed synthetic up for ACTION_CANCEL.
                                if(pointer==null || pointer.isConsumed || !student.dragging)break
                                if(pointer.position!=pointer.previousPosition){
                                    plane.at(pointer.position.x,pointer.position.y)?.let {student.move(it.x,it.y,it.z)}
                                }
                                val released=pointer.changedToUp()
                                event.changes.forEach {it.consume()}
                                if(released){student.drop();break}
                                if(!pointer.pressed)break
                            }
                        } finally {
                            // Also runs on loss of focus, navigating away and disposal.
                            student.cancel()
                        }
                        return@awaitEachGesture
                    }
                }
                val hit=hitHandle(currentLines,down.position,tolerance)
                val initial=currentPlace
                var moved=false
                var multi=false
                var changed=false
                do {
                    val event=awaitPointerEvent()
                    val fingers=event.changes.count {it.pressed}
                    if(fingers>=2){
                        if(!multi && changed && initial!=null)currentChange(initial)
                        multi=true
                        currentPan(event.calculatePan(),event.calculateZoom(),true)
                    }else if(!multi && fingers==1){
                        val pointer=event.changes.first {it.pressed}
                        val total=pointer.position-down.position
                        if(!moved && total.getDistance()>viewConfiguration.touchSlop){
                            moved=true
                            if(hit!=null)currentPause()
                        }
                        if(moved){
                            if(hit!=null && initial!=null){
                                currentChange(dragPlacement(initial,tool,hit.handle.axis,hit.delta(down.position,pointer.position),independent))
                                changed=true
                            }else currentPan(pointer.position-pointer.previousPosition,1f,false)
                        }
                    }
                    event.changes.forEach {it.consume()}
                }while(event.changes.any {it.pressed})
                if(!multi && !moved && hit==null)currentTap()
            }
        }){
            for(handle in lines){
                val color=listOf(Color(0xffda5549),Color(0xff338756),Color(0xff3975cb))[handle.axis]
                for((a,b) in handle.line.zipWithNext()){
                    drawLine(outline,a,b,4.dp.toPx(),StrokeCap.Round)
                    drawLine(color,a,b,2.dp.toPx(),StrokeCap.Round)
                }
                val end=handle.line.last()
                when(tool){
                    StageTool.MOVE->drawCircle(color,5.dp.toPx(),end)
                    StageTool.SCALE->{val r=4.dp.toPx();drawRect(color,end-Offset(r,r),Size(r*2,r*2))}
                    else->Unit
                }
            }
        }
    }
}
