package io.github.kivotos.studio

/** Canonical metadata transmission only. Never grants a loader, pose or renderer capability. */
internal object NestedExposureWireEncoderV1 {
    fun encode(dto:NestedExposureDtoV1):ByteArray {
        require(dto.protocolVersion==1 && !dto.nativeIdentityVerified && dto.sessionToken.matches(Regex("[0-9a-f]{32}")))
        val text=StringBuilder()
        fun row(vararg cols:String) {
            require(cols.all {it.isNotEmpty() && it.all {c->c in '!'..'~'}})
            text.append(cols.joinToString("\t")).append('\n')
        }
        fun role(r:NestedBundleRoleV1)=when(r){NestedBundleRoleV1.INNER->"inner";NestedBundleRoleV1.OUTER->"outer"}
        fun ref(r:NestedObjectV1)=arrayOf(role(r.role),r.cab,r.pathIdDecimal,r.classId.toString())
        fun address(k:String,r:NestedAddressV1)=row("address",k,role(r.declaring.role),
            r.declaring.address,r.declaring.classId.toString(),*ref(r.target))
        fun pointer(k:String,p:NestedRawPointerV1)=row(k,p.fileId.toString(),p.pathId.toString(),p.classId.toString())
        row("NXEX-DRAFT","1")
        row("token",dto.sessionToken)
        row("nativeIdentityVerified","0")
        require(dto.bundles.map {it.role}==listOf(NestedBundleRoleV1.INNER,NestedBundleRoleV1.OUTER))
        for(x in dto.bundles)row("bundle",role(x.role),x.logicalKey,x.size.toString(),x.sha256)
        val b=dto.bindings
        address("donor",b.donor);address("outerTimeline",b.outerTimeline)
        address("nestedPrefab",b.nestedPrefab);address("innerTimeline",b.innerTimeline)
        row("ref","stageDirector",*ref(b.stageDirector));row("ref","childDirector",*ref(b.childDirector))
        require(b.orderedRoots.size in 2..8 && b.orderedRoots.none {it.kind==NestedTrackKindV1.MarkerTrack})
        row("rootCount",b.orderedRoots.size.toString())
        b.orderedRoots.forEach {row("root",it.kind.name,*ref(it.ref))}
        row("ref","separateMarker",*ref(b.separateMarker));row("ref","selectedTrack",*ref(b.selectedTrack))
        row("ref","selectedControl",*ref(b.selectedControl));row("ref","stageMount",*ref(b.stageMount))
        row("propertyKey",b.propertyKey)
        dto.clock.let {row("clock",it.start,it.duration,it.clipIn,it.speed)}
        pointer("default",dto.defaultPointer);pointer("mount",dto.mountPointer)
        row("end")
        return text.toString().toByteArray(Charsets.US_ASCII).also {require(it.size in 256..8192)}
    }
}
