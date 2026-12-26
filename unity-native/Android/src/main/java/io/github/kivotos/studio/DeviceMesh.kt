package io.github.kivotos.studio

import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

// The player can draw a non-readable skin but cannot split its triangles.
// Read only this skin from the same installed mesh bundle used by Unity.
internal fun PhoneStudio.readSkin(path:String,key:String):ByteArray {
    val stream=ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(openAsset(path)))
    val lib=UnityLibrary(listOf(UnityArchive(path.substringAfterLast('/'),stream.use {it.readBytes()})))
    val obj=if(key.endsWith(".mesh",true)){
        lib.containers().firstOrNull { (asset,mesh)->mesh.classId==43 && asset.equals(key,true) }?.second
    }else lib.assets.values.firstNotNullOfOrNull { a->a.objects.values.find { it.classId==43 && it.name==key } }
    val data=requireNotNull(obj){"找不到蒙皮 · $key"}.fields()
    val (xyz,uv,colors,weights,joints,faces,raw)=unityGeometry(data,lib)
    val poses=data["m_BindPose"].rows()
    val n=xyz.size/3
    val packed=data["m_CompressedMesh"].fields()
    fun normal(tangent:Boolean):FloatArray {
        val key=if(tangent)"Tangent" else "Normal"
        val xy=Packed(packed["m_"+key+"s"].fields()).floats()
        if(xy.isEmpty())return FloatArray(0)
        val signs=Packed(packed["m_"+key+"Signs"].fields()).ints()
        val width=if(tangent)4 else 3
        val a=FloatArray(width*n)
        repeat(n){i->
            val x=xy[i*2]
            val y=xy[i*2+1]
            val z=sqrt((1-x*x-y*y).coerceAtLeast(0f))
            val s=if(tangent)i*2 else i
            a[i*width]=x
            a[i*width+1]=y
            a[i*width+2]=if(signs[s]==0)-z else z
            if(tangent)a[i*width+3]=if(signs[s+1]==0)-1f else 1f
        }
        return a
    }
    val channels=listOf(xyz,raw?.get(1,3)?:normal(false),raw?.get(2,4)?:normal(true),
        colors,uv,raw?.get(5,2)?:FloatArray(0),weights)
    val buf=ByteBuffer.allocate(4*(channels.sumOf { 1+it.size } + joints.size + 2 + poses.size*16 +
        faces.sumOf { 1+it.size })).order(ByteOrder.LITTLE_ENDIAN)
    for(a in channels){ buf.putInt(a.size); buf.asFloatBuffer().put(a); buf.position(buf.position()+a.size*4) }
    buf.asIntBuffer().put(joints)
    buf.position(buf.position()+joints.size*4)
    buf.putInt(poses.size)
    for(pose in poses)repeat(16){buf.putFloat(pose.f("e${it%4}${it/4}"))}
    buf.putInt(faces.size)
    for(tri in faces){ buf.putInt(tri.size); buf.asIntBuffer().put(tri); buf.position(buf.position()+tri.size*4) }
    return buf.array()
}
