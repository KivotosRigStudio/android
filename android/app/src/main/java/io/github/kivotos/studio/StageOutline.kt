package io.github.kivotos.studio

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal val skipOutline=Regex("""halo|(?:^|/)mouth_|(?:^|[/\s_-])outline\d*(?:[/\s_-]|$)""",RegexOption.IGNORE_CASE)

internal fun smoothHull(mesh:RigMesh):RigMesh {
    val p=mesh.positions
    val welded=HashMap<Triple<Int,Int,Int>,FloatArray>()
    val group=Array(p.size/3){i->
        val k=3*i
        val key=Triple((p[k]*1e4f).roundToInt(),(p[k+1]*1e4f).roundToInt(),(p[k+2]*1e4f).roundToInt())
        welded.getOrPut(key){FloatArray(4)}
    }
    for(part in mesh.parts){
        val indices=part.indices
        for(i in indices.indices step 3){
            val a=3*indices[i];val b=3*indices[i+1];val c=3*indices[i+2]
            val bx=p[b]-p[a];val by=p[b+1]-p[a+1];val bz=p[b+2]-p[a+2]
            val cx=p[c]-p[a];val cy=p[c+1]-p[a+1];val cz=p[c+2]-p[a+2]
            // Both readers supply clockwise triangles.
            val x=cy*bz-cz*by;val y=cz*bx-cx*bz;val z=cx*by-cy*bx
            val area=sqrt(x*x+y*y+z*z)
            for(j in i..i+2){
                val n=group[indices[j]]
                n[0]+=x;n[1]+=y;n[2]+=z;n[3]+=area
            }
        }
    }
    val normals=FloatArray(p.size)
    for((i,n) in group.withIndex()){
        val length=sqrt(n[0]*n[0]+n[1]*n[1]+n[2]*n[2])
        for(k in 0..2)normals[3*i+k]=if(length>n[3]*.001f)n[k]/length else mesh.normals.getOrNull(3*i+k) ?: 0f
    }
    return mesh.copy(normals=normals)
}
