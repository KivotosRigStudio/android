package io.github.kivotos.studio

/** Serialized AnimationCurve, evaluated in the source's own clock. Weighted
 * tangent handles live in the X (time) dimension as well as in the Y axis.
 * Volume, fade and particle curves deliberately share the same sampler. */
internal class LocalDirectorCurve private constructor(private val points:List<Key>) {
    private data class Key(val time:Float,val value:Float,val left:Float,val right:Float,
                           val incoming:Float,val outgoing:Float)

    companion object {
        fun read(raw:Any?):LocalDirectorCurve? {
            if(raw==null)return null
            val data=raw.fields()
            val input=data["m_Curve"].rows()
            require(input.size<=8192)
            if(input.isEmpty())return null
            val keys=input.map {p->
                val mask=(p["weightedMode"] as? Number)?.toInt() ?: 0
                require(mask in 0..3)
                val wi=if(mask and 1!=0)p.f("inWeight") else 1f/3f
                val wo=if(mask and 2!=0)p.f("outWeight") else 1f/3f
                require(wi in 0f..1f && wo in 0f..1f)
                Key(p.f("time"),p.f("value"),p.f("inSlope"),p.f("outSlope"),wi,wo)
            }
            require(keys.all {it.time.isFinite() && it.value.isFinite() && !it.left.isNaN() && !it.right.isNaN()})
            require(keys.indices.drop(1).all {keys[it-1].time<keys[it].time})
            return LocalDirectorCurve(keys)
        }
        private fun cubic(a:Float,b:Float,c:Float,d:Float,u:Float):Float {
            val v=1f-u
            return v*v*v*a+3*v*v*u*b+3*v*u*u*c+u*u*u*d
        }
    }

    fun sample(t:Float):Float {
        if(t<=points.first().time)return points.first().value
        if(t>=points.last().time)return points.last().value
        val index=points.binarySearchBy(t){it.time}
        if(index>=0)return points[index].value
        val a=points[-index-2]
        val b=points[-index-1]
        // Unity represents stepped tangents by infinity.
        if(!a.right.isFinite() || !b.left.isFinite())return a.value
        val span=b.time-a.time
        val x=(t-a.time)/span
        var u=x
        if(a.outgoing!=1f/3f || b.incoming!=1f/3f){
            var low=0f
            var high=1f
            repeat(20){
                if(cubic(0f,a.outgoing,1f-b.incoming,1f,u)<x)low=u else high=u
                u=.5f*(low+high)
            }
        }
        return cubic(a.value,a.value+span*a.right*a.outgoing,b.value-span*b.left*b.incoming,b.value,u)
    }
}
