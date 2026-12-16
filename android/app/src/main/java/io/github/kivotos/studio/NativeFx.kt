package io.github.kivotos.studio

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

internal data class FxSection(val start:Int,val end:Int,val file:File)
internal class NativeFx(val fps:Float,val sections:List<FxSection>,val tracks:JSONArray,val materials:JSONObject,
                        val textures:Map<String,Pair<JSONObject,File>>,val original:Set<String>,val cameraMask:Int?=null,
                        val grab:Boolean=false,val layered:Boolean=false)

internal class FxGeometry(file:File) {
    val views:Array<IntArray>
    val frames:JSONArray
    val vertices:ByteBuffer
    init {
        val raw=GZIPInputStream(file.inputStream().buffered()).use {it.readBytes()}
        val src=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val packed=src.getInt(0)==0x31545846
        val flags=if(packed)src.getInt(4) else 0
        val count=if(packed)src.getInt(12) else 0
        val base=if(packed)16+count*4 else 0
        val length=src.getInt(base)
        val start=base+4+length
        val directory=JSONObject(String(raw,base+4,length,Charsets.UTF_8))
        val entries=directory.getJSONArray("views")
        views=Array(entries.length()){i->val row=entries.getJSONArray(i);IntArray(3){row.getInt(it)}}
        frames=directory.getJSONArray("frames")
        vertices=ByteBuffer.allocateDirect(raw.size-start).order(ByteOrder.LITTLE_ENDIAN)
        if(!packed)vertices.put(raw,start,raw.size-start) else {
            require(flags in 1..3 && views.size==count && src.getInt(8)==raw.size-base)
            for((i,view) in views.withIndex()){
                val offset=view[0];val size=view[1]
                val code=src.getInt(16+i*4)
                val step=4*((code and 3)+1)
                val previous=code ushr 2
                require(offset>=0 && size%step==0 && offset+size<=vertices.capacity() && previous<=i)
                if(flags and 1!=0) {
                    var from=start+offset
                    for(lane in 0 until step)for(to in offset+lane until offset+size step step)vertices.put(to,raw[from++])
                } else {vertices.position(offset);vertices.put(raw,start+offset,size)}
                if(previous!=0){
                    val ref=views[i-previous]
                    require(flags and 2!=0 && ref[1]==size)
                    for(k in 0 until size step 4)vertices.putInt(offset+k,vertices.getInt(offset+k) xor vertices.getInt(ref[0]+k))
                }
            }
        }
        vertices.rewind()
    }
}
