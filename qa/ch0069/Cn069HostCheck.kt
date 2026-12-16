package io.github.kivotos.studio
import java.io.ByteArrayInputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private class Catalog(bytes:ByteArray):ByteArrayInputStream(bytes),Cn069CatalogRewindV1 {
    var replay=false
    override fun rewindVerifiedCatalogOnce(bytesRead:Int):Boolean {
        check(!replay && bytesRead==count && available()==0)
        replay=true
        reset()
        return true
    }
}
fun main(args:Array<String>){
    require(args.size==2 && args[0]=="--serial"){"Usage: --serial <local emulator serial>"}
    val serial=args[1]
    require(Regex("""(?:emulator-|127\.0\.0\.1:)\d{1,5}""").matches(serial) &&
        serial.substringAfterLast('-').substringAfterLast(':').toInt() in 1..65535) {
        "Choose a specific local Android emulator"
    }
    fun adb(limit:Int,vararg command:String):ByteArray{
        val process=ProcessBuilder("adb","-s",serial,*command)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val reader=FutureTask {process.inputStream.use {it.readNBytes(limit+1)}}
        try {
            thread(isDaemon=true,name="cn069-adb-stream"){reader.run()}
            val bytes=reader.get(30,TimeUnit.SECONDS)
            check(bytes.size in 1..limit){"Unexpected response length"}
            check(process.waitFor(5,TimeUnit.SECONDS) && process.exitValue()==0){"ADB failed or timed out"}
            return bytes
        }finally{
            if(process.isAlive)process.destroyForcibly()
            reader.cancel(true)
        }
    }
    check(adb(256,"get-serialno").decodeToString().trim()==serial){"ADB target mismatch"}
    check(adb(64,"get-state").decodeToString().trim()=="device"){"Emulator not ready"}
    fun read(path:String,limit:Int)=adb(limit,"exec-out","cat",
        "/sdcard/Android/data/com.RoamingStar.BlueArchive/files/"+path)
    val c=Catalog(read("catalog_Remote.zip",Cn069Limits.index))
    val selected=seekSelectedCnCutIndexPinV2(c,{
        ByteArrayInputStream(read("AssetBundles/Catalog/BundlePackingInfo.json",Cn069Limits.index))
    },{true})
    println("Index ${selected.status} × ${selected.count} replay=${c.replay}")
    if(selected.status!=CnSingleIndexCodeV1.EXACT)return
    println("Manifest ${selected.bundleSizes.size} bundles / ${selected.bundleSizes.sum()} bytes / ${selected.bundleSizes.count {it>4194304}} above 4 MiB")
    val key=checkNotNull(selected.key)
    check(key.matches(Regex("[a-zA-Z0-9_.-]+[.]bundle")) && !key.startsWith("."))
    val bytes=read("AssetBundles/"+key,Cn069Limits.bundle)
    check(bytes.size.toLong()==selected.size)
    val report=Cn069Report()
    report.bundleBytes=selected.size
    try {
        report.code=Cn069ArchiveProbe(report){true}.inspect(bytes)
        check(report.code==Cn069Status.PROFILE_ONLY)
        val row=ScopedCutRowV2(0,key,selected.size,2)
        val transfer=TransferredBufferV2(bytes,java.security.MessageDigest.getInstance("SHA-256").digest(bytes).scopedHexV2())
        val facts=inspectScopedCabsV2(row,transfer,Cn069Limits.expanded,{true},ScopedInventoryBudgetV2(),metadataTimeline=checkNotNull(selected.exactAddress))
        val hits=facts.addresses.filter {it.exactAssetAddress.equals(selected.exactAddress,true)}
        println("CAB address matches=${hits.size}; exact case=${hits.count {it.exactAssetAddress==selected.exactAddress}}")
        val objs=hits.map {h->facts.objects.singleOrNull {it.cab==h.declaringContainer.cab && it.signedPathId==h.signedTargetPathId && h.rawFileId==0}}
        println("Classes=${objs.map {it?.classId}} distinct=${objs.distinct().size}")
        val hit=localTimelineEntry(checkNotNull(selected.exactAddress),facts.addresses,facts.objects)!!
        check(hit.rawFileId==0)
        val target=facts.objects.single {it.signedPathId==hit.signedTargetPathId && it.cab==hit.declaringContainer.cab}
        check(target.classId==114)
        val timeline=checkNotNull(facts.localTimeline)
        check(timeline.entry===hit)
        val controls=timeline.clips
        val outer=UnityArchive(key,bytes,Cn069Limits.expanded).assets.single()
        for(clip in controls){
            val settings=outer.objects.getValue(clip.prefab.source.signedPathId).fields()
            val src=settings.getValue("sourceGameObject").fields()
            println("keyPresent=${src["exposedName"].toString().isNotBlank()} default=${src["defaultValue"].fields()["m_PathID"]!=0L}")
        }
        val distinct=controls.map {it.prefab.fileId to it.prefab.signedPathId}.distinct()
        println("Controls=${controls.size}, distinct prefabs=${distinct.size}, external=${controls.count{it.prefab.fileId!=0}}")
        check(controls.size==7 && distinct.size==7 && controls.all {it.active && it.updateDirector && it.updateITimeControl && it.updateParticle})
        val externals=facts.declaration.cabs.single().externals
        var originalPaths=listOf<String>();var nestedPaths=listOf<String>()
        val originalMeshes=mutableSetOf<Pair<String,Long>>();val nestedMeshes=mutableSetOf<Pair<String,Long>>()
        val trackInfo=mutableMapOf<Pair<String,Long>,String>()
        val timelines=mutableMapOf<Pair<String,Long>,Set<Pair<String,Long>>>()
        var inner:Pair<String,Long>?=null
        val bound=mutableMapOf<Pair<String,Long>,Int>()
        val seenCabs=mutableSetOf<String>()
        val resolved=mutableMapOf<String,List<Int>>()
        val wanted=controls.groupBy {clip->
            val path=externals[clip.prefab.fileId-1].removePrefix("archive:/").lowercase().split('/')
            check(path.size in 1..2 && path.distinct().size==1 && path.first().matches(Regex("cab-[a-f0-9]{32}")))
            path.first()
        }
        check(selected.bundleNames.size==131 && selected.bundleSizes.sum()==141491093L)
        for(i in 1 until selected.bundleNames.size){
            val name=selected.bundleNames[i]
            check(name.matches(Regex("[a-zA-Z0-9_.-]+[.]bundle")) && !name.startsWith("."))
            val data=read("AssetBundles/"+name,selected.bundleSizes[i].toInt())
            try {
                check(data.size.toLong()==selected.bundleSizes[i])
                val archive=UnityArchive(name,data,128*1024*1024)
                for(cab in archive.assets){
                    val id=cab.name.lowercase()
                    check(seenCabs.add(id))
                    fun address(p:Map<String,Any>):Pair<String,Long>{
                        val file=p.getValue("m_FileID") as Int
                        return (if(file==0)id else cab.externals[file-1]) to (p.getValue("m_PathID") as Long)
                    }
                    val scripts=cab.objects.values.filter {it.classId==115 && it.fields()["m_ClassName"]=="TimelineAsset"}
                    if(scripts.isNotEmpty()){
                        for(obj in cab.objects.values.filter {it.classId==114}){
                            val fields=obj.fields()
                            if("m_Tracks" !in fields)continue
                            val ptr=address(fields.getValue("m_Script").fields())
                            if(ptr.first!=id || scripts.none {it.id==ptr.second})continue
                            val tracks=mutableSetOf<Pair<String,Long>>()
                            fun walk(ref:Map<String,Any>){
                                val a=address(ref)
                                check(a.first==id && tracks.add(a))
                                val track=cab.objects.getValue(a.second)
                                check(track.classId==114)
                                val ft=track.fieldsExactForVerifiedExposure()
                                trackInfo[a]="clips=${ft["m_Clips"].rows().size} muted=${ft["m_Muted"]} infinite=${ft["m_InfiniteClip"]?.fields()?.get("m_PathID")!=0L}"
                                ft["m_Children"].rows().forEach(::walk)
                            }
                            obj.fieldsExactForVerifiedExposure().getValue("m_Tracks").rows().forEach(::walk)
                            timelines[id to obj.id]=tracks
                        }
                    }
                    val gameObjects=cab.objects.values.filter {it.classId==1}
                    val root=gameObjects.singleOrNull {it.fields()["m_Name"].toString().equals("ch0069_mesh",true)}
                    if(root!=null){
                        val goById=gameObjects.associateBy {it.id}
                        fun paths(tr:UnityObject,path:String):List<String>{
                            val tf=tr.fields()
                            val go=goById.getValue(tf["m_GameObject"].fields()["m_PathID"] as Long)
                            val next=path+"/"+go.fields()["m_Name"]
                            return listOf(next)+tf["m_Children"].rows().flatMap {paths(cab.objects.getValue(it["m_PathID"] as Long),next)}
                        }
                        val transform=root.fields()["m_Component"].rows().map {cab.objects.getValue(it["component"].fields()["m_PathID"] as Long)}.single {it.classId==4}
                        val all=paths(transform,"").map {it.substringAfter("/", "").substringAfter("/", "")}
                        if(transform.fields()["m_Father"].fields()["m_PathID"]==0L){
                            originalPaths=all
                            for(skin in cab.objects.values.filter {it.classId==137})originalMeshes+=address(skin.fields()["m_Mesh"].fields())
                        } else nestedPaths=all
                        println("model root=${transform.fields()["m_Father"].fields()["m_PathID"]==0L} nodes=${all.size}")
                    }
                    val uses=wanted[id] ?: continue
                    check(id !in resolved)
                    resolved[id]=uses.map {clip->
                        val obj=cab.objects.getValue(clip.prefab.signedPathId)
                        check(obj.classId==1)
                        val components=obj.fieldsExactForVerifiedExposure().getValue("m_Component").rows()
                        components.count {row->
                            val ref=row.getValue("component").fields()
                            check(ref["m_FileID"]==0)
                            val component=cab.objects.getValue(ref["m_PathID"] as Long)
                            if(component.classId==320){
                                val fields=component.fieldsExactForVerifiedExposure()
                                val go=fields.getValue("m_GameObject").fields()
                                check(go["m_FileID"]==0 && go["m_PathID"]==obj.id)
                                val timelineRef=fields.getValue("m_PlayableAsset").fields()
                                val bindings=fields.getValue("m_SceneBindings").rows()
                                check(inner==null)
                                inner=address(timelineRef)
                                for(binding in bindings){
                                    val key=address(binding.getValue("key").fields())
                                    val value=address(binding.getValue("value").fields())
                                    check(value.first==id && key !in bound)
                                    val boundObject=cab.objects.getValue(value.second)
                                    bound[key]=boundObject.classId
                                    if(boundObject.classId==95){
                                        fun ref(m:Map<String,Any>):UnityObject {
                                            val ptr=address(m)
                                            check(ptr.first==id)
                                            return cab.objects.getValue(ptr.second)
                                        }
                                        val go=ref(boundObject.fields().getValue("m_GameObject").fields())
                                        val actorName=go.fields()["m_Name"].toString()
                                        println("Identity matches actor=${actorName.contains("ch0069",true)}")
                                        val tr=go.fields().getValue("m_Component").rows().map {ref(it["component"].fields())}.single {it.classId==4}
                                        if(actorName.contains("ch0069",true)){
                                            fun tree(t:UnityObject,prefix:String):List<String>{
                                                val n=ref(t.fields()["m_GameObject"].fields()).fields()["m_Name"]
                                                val path=if(t===tr)"" else if(prefix.isEmpty())"$n" else "$prefix/$n"
                                                return listOf(path)+t.fields()["m_Children"].rows().flatMap {tree(ref(it),path)}
                                            }
                                            nestedPaths=tree(tr,"")
                                        }
                                        val children=tr.fields()["m_Children"].rows().map {ref(ref(it).fields()["m_GameObject"].fields())}
                                        for(child in children){
                                            val components=child.fields()["m_Component"].rows().map {ref(it["component"].fields())}
                                            for(component in components){
                                                if(component.classId==114 && "FollowTarget" in component.fields()){
                                                    val follow=component.fields().getValue("FollowTarget").fields()
                                                    val head=ref(ref(follow).fields()["m_GameObject"].fields())
                                                    println("Follower matched head=${head.fields()["m_Name"]=="Bip001 Head"}")
                                                }
                                                if(component.classId==137){
                                                    val skin=component.fields()
                                                    if(actorName.contains("ch0069",true))nestedMeshes+=address(skin["m_Mesh"].fields())
                                                    val bones=skin["m_Bones"].rows()
                                                    println("Body matches actor=${child.fields()["m_Name"].toString().contains("ch0069",true)} Skin body=${child.fields()["m_Name"].toString().contains("Body",true)} null=${bones.count {it["m_PathID"]==0L}} external=${bones.count {it["m_FileID"]!=0}}")
                                                }
                                            }
                                        }
                                        val skins=children.flatMap {child->child.fields()["m_Component"].rows().map {ref(it["component"].fields())}}.filter {it.classId==137}
                                        println("Animator children=${children.size} direct skins=${skins.size} halo=${children.count {it.fields()["m_Name"]=="HaloRoot"}} palette=${skins.map {it.fields()["m_Bones"].rows().size}}")
                                    }
                                }
                            }
                            component.classId==320
                        }
                    }
                }
            }finally{data.fill(0)}
        }
        println("FBX=${originalPaths.size} nested=${nestedPaths.size} missing=${(originalPaths-nestedPaths.toSet()).size} extras=${(nestedPaths-originalPaths.toSet()).size}")
        check(resolved.keys==wanted.keys)
        println("matched meshes=${originalMeshes.intersect(nestedMeshes).size} of ${nestedMeshes.size}")
        println("absent by depth="+(originalPaths-nestedPaths.toSet()).groupingBy {it.count {ch->ch==47.toChar()}}.eachCount())
        println("Timeline candidates=${timelines.size} innerCabSeen=${inner!!.first in seenCabs} bindings=${bound.values.groupingBy {it}.eachCount()}")
        val tracks=timelines.getValue(inner!!)
        println("Inner tracks=${tracks.size} matched bindings=${bound.keys.count {it in tracks}}")
        check(bound.keys.all {it in tracks})
        for((key,value) in bound)println("binding=$value ${trackInfo[key]}")
        println("Resolved CABs=${resolved.size} Class1=${resolved.values.flatten().size} direct directors=${resolved.values.flatten().sum()}")
    }
    finally {bytes.fill(0)}
    println(report.screen())
}
