package io.github.kivotos.studio

/** Five C11 v1 descriptors. No provider, installation API, legacy hooks, or route activation. */
object UnityNestedJniV1 {
    private val endpoint:NestedPacketCoordinatorV1<*>?=null
    @JvmStatic fun capabilityV1():Int=0
    private fun enabled()=if(capabilityV1()==1)endpoint else null
    @JvmStatic fun claimDraftV1(version:Int,sessionToken:String?):ByteArray? =
        enabled()?.claimDraftV1(version,sessionToken)
    @JvmStatic fun isCurrentV1(version:Int,sessionToken:String?):Boolean =
        enabled()?.isCurrentV1(version,sessionToken)==true
    @JvmStatic fun takeBundleV1(version:Int,sessionToken:String?,exactLoaderKey:String?):ByteArray? =
        enabled()?.takeBundleV1(version,sessionToken,exactLoaderKey)
    @JvmStatic fun finishV1(version:Int,sessionToken:String?):Boolean =
        enabled()?.finishV1(version,sessionToken)==true
}
