package io.github.kivotos.studio

import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

private val makotoTiles=setOf(100,101,200,201,202,203,300,301,302,303)

internal class MouthAtlas(
    val bind:FloatArray,val columns:Int,val rows:Int,val material:String,
    val texture:RigTexture?=null,val image:Pair<JSONObject,File>?=null
) {
    fun contains(tile:Int):Boolean {
        if(tile==Int.MIN_VALUE || columns<=0 || rows<=0)return false
        val cell=abs(tile)
        return cell%100<columns && cell/100<rows && (material!="ch0079_eyemouth" || cell in makotoTiles)
    }
    fun transform(tile:Int?):FloatArray {
        if(tile==null || !contains(tile))return bind
        return floatArrayOf(if(tile<0)-abs(bind[0]) else abs(bind[0]),bind[1],
            (abs(tile)%100+if(tile<0)1 else 0).toFloat()/columns,(abs(tile)/100).toFloat()/rows)
    }
}

class ExFace internal constructor(
    val actor:String,val eyes:RigTexture?,internal val mouth:MouthAtlas?,
    internal val iris:FloatArray?,internal val grayPadding:Boolean=false,
    internal val material:String="",internal val eyeSides:ByteArray?=null,
    private val alternateMouths:List<MouthAtlas> = emptyList()
) {
    internal val split=iris!=null && (abs(iris[0]+iris[2]-iris[4]-iris[6])>.4f ||
        abs(iris[1]+iris[3]-iris[5]-iris[7])>.4f)

    internal fun sample(edits:RigEdits,motion:ExFace?,tile:Int?,receive:Boolean):FaceSample {
        fun donor(source:String)=if(!receive)null else when(source) {
            "动作 B"->motion
            "动作 C"->edits.faceDonor
            else->null
        }
        val borrowed=donor(edits.eyeSource)?.takeIf {it.eyes!=null && it.eyes!==eyes}
        val preferred=donor(edits.mouthSource)?.mouth ?: mouth
        val atlas=if(receive && edits.mouthSource=="自动" && tile!=null && preferred?.contains(tile)!=true)
            motion?.mouth?.takeIf {it.contains(tile)} ?: motion?.alternateMouths?.firstOrNull {it.contains(tile)} ?: preferred
            else preferred
        return FaceSample(this,borrowed,atlas,atlas?.transform(tile))
    }
}

internal class FaceSample(val actor:ExFace,val donor:ExFace?,val mouth:MouthAtlas?,val transform:FloatArray?) {
    val remap=actor.iris!=null && donor?.iris!=null && (actor.split || donor.split)
}

// Join triangles by UV, not mesh indices. Split vertices at normal seams still share an iris.
private class Island(var u:Float,var v:Float) {
    var right=u
    var top=v
    var area=0f
    var alignment=0f
    private var parent=this
    fun root():Island {
        var p=this
        while(p.parent!==p)p=p.parent
        parent=p
        return p
    }
    fun merge(other:Island) {
        if(other===this)return
        other.parent=this
        u=minOf(u,other.u);v=minOf(v,other.v)
        right=maxOf(right,other.right);top=maxOf(top,other.top)
        area+=other.area;alignment+=other.alignment
    }
}

private fun irisRegion(mesh:RigMesh,part:RigPart,side:Int):FloatArray? {
    if(mesh.uv.size<mesh.positions.size/3*2)return null
    val points=mutableMapOf<Int,Island>()
    fun weld(u:Float,v:Float)=points.getOrPut((u*10000).roundToInt()+65536*(v*10000).roundToInt()){Island(u,v)}.root()
    // Compare both Unity and glTF actors in top-down texture coordinates.
    fun v(i:Int)=if(part.topDown)mesh.uv[i*2+1] else 1f-mesh.uv[i*2+1]
    for(i in 0 until part.indices.size-2 step 3){
        val a=part.indices[i];val b=part.indices[i+1];val c=part.indices[i+2]
        val ax=mesh.positions[a*3];val bx=mesh.positions[b*3];val cx=mesh.positions[c*3]
        if((ax+bx+cx)*side<=0)continue
        val au=mesh.uv[a*2];val bu=mesh.uv[b*2];val cu=mesh.uv[c*2]
        val av=v(a);val bv=v(b);val cv=v(c)
        if(maxOf(au,bu,cu)<=.25f && minOf(av,bv,cv)>=.75f)continue
        val area=abs((bu-au)*(cv-av)-(cu-au)*(bv-av))*.5f
        if(area<1e-8f)continue
        val root=weld(au,av)
        root.merge(weld(bu,bv));root.merge(weld(cu,cv))
        root.area+=area
        root.alignment+=(au-bu)*(ax-bx)+(bu-cu)*(bx-cx)+(cu-au)*(cx-ax)
    }
    val iris=points.values.map {it.root()}.maxByOrNull {it.area} ?: return null
    if(iris.area<.06f)return null
    return if(iris.alignment<0f)floatArrayOf(iris.right,iris.v,iris.u,iris.top)
        else floatArrayOf(iris.u,iris.v,iris.right,iris.top)
}

internal fun NativeActor.prepareFaces() {
    val pack=exMaterials
    exFaces.clear()
    for(mesh in meshes)for(part in mesh.parts){
        val id=part.passKey
        val profile=pack?.materials?.optJSONObject(id)
        val grid=profile?.optJSONArray("mouthGrid")
        val material=part.material.lowercase()
        if(grid==null && part.mouth==null && "eyemouth" !in material && "eyemounth" !in material)continue
        val previous=exFaces[id]
        // Several submeshes can reuse a pass. A later empty/prop pass must
        // not replace the facial textures or bind-pose side map we already found.
        if(previous?.iris!=null && previous.eyes!=null && previous.mouth!=null)continue
        val atlas=if(grid!=null){
            val image=pack.textures[profile.getJSONObject("textures").optString("_MouthTileTex")]
            val st=profile.getJSONObject("vectors").optJSONArray("_MouthTileTex_ST")
            if(image!=null && st!=null) {
                val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                BitmapFactory.decodeFile(image.second.path,bounds)
                if(bounds.outWidth>1)MouthAtlas(FloatArray(4){st.getDouble(it).toFloat()},grid.getInt(0),grid.getInt(1),
                    material,image=image) else null
            } else null
        }else if(part.mouth!=null && part.mouth.width>1 && part.mouthST!=null && part.mouthGrid!=null){
            MouthAtlas(part.mouthST,part.mouthGrid[0],part.mouthGrid[1],material,texture=part.mouth)
        }else null
        val iris=irisRegion(mesh,part,-1)?.let {left->irisRegion(mesh,part,1)?.let {left+it}}
        if(previous?.iris!=null && iris==null)continue
        val sides=if(iris!=null && !part.topDown){
            // Unity's runtime meshes are non-readable. Preserve the bind-pose side for split donor atlases.
            ByteArray(mesh.positions.size/3).also {signs->
                for(i in part.indices)if(mesh.uv[i*2]>.25f || mesh.uv[i*2+1]>.25f)signs[i]=if(mesh.positions[i*3]<0f)1 else 2
            }
        }else null
        val prior=previous?.takeIf {it.iris!=null && iris!=null}
        exFaces[id]=ExFace(key,part.texture?.takeIf {it.width>1} ?: prior?.eyes,atlas ?: prior?.mouth,iris,
            material=="tsurugi_original_eyemouth",material,sides)
    }
    // Props can use the same face shader. Prefer real eye geometry whenever it exists.
    val candidates=exFaces.values.filter {it.iris!=null}.ifEmpty {exFaces.values.toList()}
    val eyes=candidates.firstOrNull {it.eyes!=null}
    val atlases=candidates.mapNotNull {it.mouth}
    face=if(candidates.isEmpty())null else ExFace(key,eyes?.eyes,atlases.firstOrNull(),eyes?.iris,eyes?.grayPadding==true,
        eyes?.material ?: candidates.first().material,eyes?.eyeSides,atlases.drop(1))
}

internal fun RigMesh.isBorrowedFaceOverlay(node:RigNode)=
    parts.isNotEmpty() && parts.all {it.material.endsWith("_cutin_eyeshadow",true)} ||
        node.path.contains("CH0145_Face01_Outline",true)

internal fun StudioWeb.loadFace(actor:NativeActor):ExFace? {
    return actor.face?.takeIf {it.eyes!=null || it.mouth!=null}
}

internal fun bindEyeSource(program:Int,face:FaceSample?) {
    val at=glGetUniformLocation(program,"exEyeOptions")
    if(face?.donor==null){glUniform4f(at,0f,0f,0f,0f);return}
    glUniform4f(at,if(face.remap)2f else 1f,if(face.donor.grayPadding)1f else 0f,
        if(face.actor.eyes?.format==RigTexture.ENCODED)0f else 1f,if(face.donor.eyes?.format==RigTexture.ENCODED)0f else 1f)
    if(face.remap){
        glUniform4fv(glGetUniformLocation(program,"exActorIris[0]"),2,face.actor.iris!!,0)
        glUniform4fv(glGetUniformLocation(program,"exDonorIris[0]"),2,face.donor.iris!!,0)
    }
}

internal const val eyeVertexInputs="""
layout(location=8) in highp float exBindX;
out highp float exEyeX;
"""

internal const val eyeFragment="""
in highp float exEyeX;
uniform highp sampler2D exDonorEyes;
uniform highp vec4 exEyeOptions;
uniform highp vec4 exActorIris[2], exDonorIris[2];
highp vec4 exSampleEye(highp sampler2D ownMap, highp vec2 uv, highp float bias) {
    highp vec4 own=texture(ownMap,uv,bias);
    if(exEyeOptions.x==0.)return own;
    highp vec2 donorUV=uv;
    if(exEyeOptions.z!=0.)donorUV.y=1.-donorUV.y;
    if(exEyeOptions.x>1.) {
        int side=exEyeX<0.?0:1;
        highp vec4 source=exActorIris[side], target=exDonorIris[side];
        highp vec2 p=(donorUV-source.xy)/(source.zw-source.xy);
        if(any(lessThan(p,vec2(-.001))) || any(greaterThan(p,vec2(1.001))))return own;
        donorUV=mix(target.xy,target.zw,p);
    }
    if(exEyeOptions.w!=0.)donorUV.y=1.-donorUV.y;
    highp vec4 color=texture(exDonorEyes,donorUV,bias);
    highp float low=min(color.r,min(color.g,color.b));
    highp float neutral=1.-smoothstep(.012,.045,max(color.r,max(color.g,color.b))-low);
    highp float white=smoothstep(.76,.9,min(own.r,min(own.g,own.b)));
    color.rgb=mix(color.rgb,own.rgb,white*neutral);
    if(exEyeOptions.y!=0.)color.rgb=mix(color.rgb,vec3(1.),smoothstep(.015,.145,low)*neutral);
    return color;
}
highp vec4 exSampleEye(highp sampler2D ownMap, highp vec2 uv){return exSampleEye(ownMap,uv,0.);}
"""
