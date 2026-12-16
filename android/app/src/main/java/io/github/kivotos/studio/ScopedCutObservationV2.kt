package io.github.kivotos.studio

/** Compact observations only; no byte arrays, paths to files, native handles, or scene grant. */
internal data class ScopedCabObservationV2(val name:String,val externals:List<String>)
internal data class ScopedBundleObservationV2(
    val row:ScopedCutRowV2,val transferSha256:String,val cabs:List<ScopedCabObservationV2>
)
