package io.github.kivotos.studio

/**
 * Explicit v2.1 JNI façade. No default issuer, Android lifecycle handler, discovery or fallback.
 * The host has to provide the exact current, independently authorized parent, on its I/O worker.
 */
internal object UnityScopedCutJniV2 {
    private val gate=Any()
    private var registered:Binding?=null

    private class Binding(
        val host:ScopedCutAuthorityV2,val owner:ScopedCutParentV2,val loads:ScopedCutLoadsV2
    ) {
        var begun=false
        var reading=false
        var revoked=false
        fun live()=!revoked && host.current.get()===owner
    }

    // A Kotlin-internal receipt and compare-cancel handle, not a grant from token text.
    // The six Java methods do not issue, replace, discover, or disclose this handle.
    internal class Issued internal constructor(
        val token:String,val manifestSha:String,
        private val revoke:(ScopedCutParentV2)->Boolean,
        private val observed:(ScopedCutParentV2)->List<ScopedBundleObservationV2>?,
        private val resolve:(ScopedCutParentV2)->ScopedQualifiedRawObjectV2?
    ) {
        fun cancelByOwner(expected:ScopedCutParentV2):Boolean=revoke(expected)
        fun observationsForOwner(expected:ScopedCutParentV2):List<ScopedBundleObservationV2>?=observed(expected)
        fun controlPrefabForOwner(expected:ScopedCutParentV2)=resolve(expected)
    }

    @JvmSynthetic
    internal fun issueExplicit(host:ScopedCutAuthorityV2?,owner:ScopedCutParentV2):Issued? {
        val exactHost=host ?: return null
        if(exactHost.current.get()!==owner || synchronized(gate){registered!=null})return null
        // This is the same approved snapshot I/O worker and same authorizer, not a new reader.
        val loads=ScopedCutLoadsV2.prepare(exactHost,owner) ?: return null
        val binding=Binding(exactHost,owner,loads)
        var published=false
        try {
            val handle=Issued(owner.token,loads.manifestSha,{cancel(binding,it)},{observations(binding,it)},
                {controlPrefab(binding,it)})
            return synchronized(gate) {
                if(registered!=null || !binding.live())return@synchronized null
                registered=binding
                published=true
                handle
            }
        } finally {
            if(!published)loads.abandonBeforeBegin(owner)
        }
    }

    private fun bound(v:Int,t:String?,m:String?):Binding? =
        registered?.takeIf {v==2 && t==it.owner.token && m==it.loads.manifestSha}

    @JvmStatic fun beginV2(v:Int,t:String?,m:String?):Boolean=synchronized(gate){
        val b=bound(v,t,m) ?: return@synchronized false
        if(b.begun || !b.live() || !b.loads.beginV2(v,t,m))return@synchronized false
        // Even if the owner expires after begin, the receiver now owns compare-finish.
        b.begun=true
        true
    }

    @JvmStatic fun isCurrentV2(v:Int,t:String?,m:String?):Boolean=synchronized(gate){
        val b=bound(v,t,m) ?: return@synchronized false
        b.begun && b.live() && b.loads.isCurrentV2(v,t,m) && b.live()
    }

    @JvmStatic fun takeV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int):ByteArray? {
        val b=synchronized(gate){
            val current=bound(v,t,m) ?: return null
            if(!current.begun || current.reading || !current.live())return null
            current.reading=true
            current
        }
        try {
            val bytes=b.loads.takeV2(v,t,m,i,key,mask) ?: return null
            return synchronized(gate){
                bytes.takeIf {registered===b && b.live() && b.loads.isCurrentV2(v,t,m) && b.live()}
            }
        } finally {
            synchronized(gate){b.reading=false}
        }
    }

    @JvmStatic fun matchesTransferV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int,sha:String?):Boolean =
        synchronized(gate){
            val b=bound(v,t,m) ?: return@synchronized false
            b.begun && !b.reading && b.live() && b.loads.matchesTransferV2(v,t,m,i,key,mask,sha) && b.live()
        }

    @JvmStatic fun ackV2(v:Int,t:String?,m:String?,i:Int,key:String?,mask:Int,sha:String?):Boolean =
        synchronized(gate){
            val b=bound(v,t,m) ?: return@synchronized false
            b.begun && !b.reading && b.live() && b.loads.ackV2(v,t,m,i,key,mask,sha) && b.live()
        }

    @JvmStatic fun finishV2(v:Int,t:String?,m:String?):Boolean=synchronized(gate){
        val b=bound(v,t,m) ?: return@synchronized false
        // No host-current requirement for retiring the same captured old grant.
        // Clear only on confirmed exact close; a new grant cannot replace an unretired one.
        if(!b.begun || b.reading || !b.loads.finishV2(v,t,m))return@synchronized false
        check(registered===b)
        registered=null
        true
    }

    private fun observations(b:Binding,expected:ScopedCutParentV2):List<ScopedBundleObservationV2>? =
        synchronized(gate) {
            if(registered!==b || expected!==b.owner || !b.begun || b.reading || !b.live())return@synchronized null
            b.loads.observations(expected)?.takeIf {b.live()}
        }

    private fun controlPrefab(b:Binding,expected:ScopedCutParentV2):ScopedQualifiedRawObjectV2? {
        fun current()=registered===b && expected===b.owner && b.begun && !b.reading && b.live()
        val batch=synchronized(gate){
            if(!current())return null
            b.loads.observedBatch(expected) ?: return null
        }
        val result=b.loads.resolveControlPrefab(expected,batch) ?: return null
        return synchronized(gate){result.takeIf {current() && b.loads.isBatchCurrent(expected,batch)}}
    }

    private fun cancel(b:Binding,expected:ScopedCutParentV2):Boolean {
        synchronized(gate){
            if(registered!==b || expected!==b.owner || b.revoked)return false
            b.revoked=true
            if(!b.begun){
                if(!b.loads.abandonBeforeBegin(expected))return false
                registered=null
                return true
            }
        }
        // Cancel exact old synchronous read outside the façade lock. Never wait or clear here.
        // Even if finish wins the race, this captured call cannot touch a newer registration.
        b.loads.cancelFromHost(expected)
        return true
    }
}
