package io.github.kivotos.studio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val fixtureLoc="Assets/fixture/CH0069_Exs_Cutin.playable"
private const val fixtureKey="private-fixture/full/subtest.bundle"
private const val stableKey="character/ch0069/ch0069_exs_cutin"

private fun little(vararg ints:Int):ByteArray=ByteBuffer.allocate(4*ints.size).order(ByteOrder.LITTLE_ENDIAN).apply{
    ints.forEach{putInt(it)}
}.array()
private fun cat(
    subasset:Int?=null,primary:String=stableKey,alias:String="fixture-unused",deflated:Boolean=true,
    depCount:Int=1,wrongType:Boolean=false,corruptPrimaryIndex:Boolean=false,extraZip:Boolean=false,
    bundleID:String="AssetBundles/$fixtureKey",prefixMode:Boolean=false,late:Boolean=true,noise:String="noise"
):ByteArray{
    val keyData=ByteArrayOutputStream()
    keyData.write(little(3))
    fun keyAt(k:String):Int {
        val p=keyData.size();val b=k.toByteArray(Charsets.US_ASCII)
        keyData.write(0);keyData.write(little(b.size));keyData.write(b);return p
    }
    val targetKey=keyAt(primary);val bundleKey=keyAt("bundle direct bucket");val aliasKey=keyAt(alias)
    val bucket=if(subasset!=null)little(3,targetKey,2,0,2,bundleKey,2,1,3,aliasKey,1,0) else if(depCount==1)little(3,targetKey,1,0,bundleKey,1,1,aliasKey,1,0)
        else little(3,targetKey,1,0,bundleKey,2,1,1,aliasKey,1,0)
    val entries=if(subasset!=null)little(4,1,0,1,0,-1,0,0, 2,1,-1,0,-1,1,1, 1,0,1,0,-1,0,subasset, 0,1,-1,0,-1,1,1) else little(2,
        1,0,1,0,-1,if(corruptPrimaryIndex)2 else 0,if(wrongType)1 else 0,
        2,1,-1,0,-1,1,1)
    fun b64(bytes:ByteArray)=Base64.getEncoder().encodeToString(bytes)
    val ids=if(prefixMode)listOf(noise,"0#CH0069_Exs_Cutin.playable","1#"+fixtureKey) else listOf(if(subasset!=null)"other/unread.bundle" else noise,fixtureLoc,bundleID)
    val idsJson="\"m_InternalIds\":[\""+ids.joinToString("\",\"")+"\"]"
    val text=("""
        {${if(late)"" else idsJson+","}
         "m_ResourceProviderData":[{"ignored":[1,true,null,"a"]}],
         "m_KeyDataString":"${b64(keyData.toByteArray())}",
         "m_BucketDataString":"${b64(bucket)}","m_EntryDataString":"${b64(entries)}",
         "m_ProviderIds":["UnityEngine.ResourceManagement.ResourceProviders.BundledAssetProvider",
         "UnityEngine.ResourceManagement.ResourceProviders.AssetBundleProvider"],
         "m_resourceTypes":[{"m_ClassName":"UnityEngine.Timeline.TimelineAsset","m_AssemblyName":"Unity.Timeline, Version=0.0.0.0"},
         {"m_AssemblyName":"Unity.ResourceManager","m_ClassName":"UnityEngine.ResourceManagement.ResourceProviders.IAssetBundleResource"}],
         ${if(late)idsJson+"," else ""}"m_InternalIdPrefixes":["Assets/fixture/","AssetBundles/"]}
    """.trimIndent()).toByteArray(Charsets.UTF_8)
    val result=ByteArrayOutputStream()
    ZipOutputStream(result).use { out->
        val e=ZipEntry("catalog_Remote.json")
        if(!deflated){
            e.method=ZipEntry.STORED;e.size=text.size.toLong();e.compressedSize=e.size
            e.crc=CRC32().apply{update(text)}.value
        }
        out.putNextEntry(e);out.write(text);out.closeEntry()
        if(extraZip){out.putNextEntry(ZipEntry("other.json"));out.write(byteArrayOf(123,125));out.closeEntry()}
    }
    return result.toByteArray()
}
private fun packing(path:String=fixtureKey,size:Long=68096L,extra:String=""):ByteArray =
    """{"Version":73,"BundleFiles":[{"Name":"other/unread.bundle","Size":19},{"Size":$size,"Name":"$path"}$extra]}"""
        .toByteArray(Charsets.UTF_8)
private fun go(
    catalog:ByteArray=cat(),pack:ByteArray=packing(),active:()->Boolean={true},opened:()->Unit={}
)=seekSelectedCnCutIndexPinV2(ByteArrayInputStream(catalog),{
    opened();ByteArrayInputStream(pack)
},active)
private fun CnSingleIndexV1.only(code:CnSingleIndexCodeV1)=status==code && key==null && exactAddress==null && size==0L

/** Same object and logical FD; a rewind is impossible before both actual stream EOF and owner permit. */
private class MockFd(private val first:ByteArray,private val replay:ByteArray=first,private val allow:Boolean=true)
    :InputStream(),Cn069CatalogRewindV1 {
    var closed=false; private set
    var attempts=0; private set
    var passes=0; private set
    var maxRequest=0; private set
    private var pos=0
    private var eof=false
    private val current get()=if(passes==0)first else replay
    override fun close(){closed=true}
    override fun read():Int{
        check(!closed)
        if(pos==current.size){eof=true;return -1}
        return current[pos++].toInt() and 255
    }
    override fun read(out:ByteArray,off:Int,len:Int):Int{
        check(!closed)
        maxRequest=maxOf(maxRequest,len)
        if(pos==current.size){eof=true;return -1}
        val amount=minOf(len,current.size-pos)
        current.copyInto(out,off,pos,pos+amount);pos+=amount;return amount
    }
    override fun rewindVerifiedCatalogOnce(bytesRead:Int):Boolean {
        attempts++
        if(!allow || closed || !eof || attempts!=1 || pos!=first.size || bytesRead!=first.size)return false
        passes=1;pos=0;eof=false;return true
    }
}
private fun gained(fd:MockFd,packingOpen:()->Unit={})=seekSelectedCnCutIndexPinV2(fd,{
    check(fd.closed);packingOpen();ByteArrayInputStream(packing())
},{true})

private fun corruptCrc(raw:ByteArray):ByteArray{
    val needle="\"ignored\"".toByteArray(Charsets.US_ASCII)
    val found=(0..raw.size-needle.size).single{ i->needle.indices.all{raw[i+it]==needle[it]} }
    // Change only the spelling of an unrelated JSON field, so syntax and required roles
    // still parse. Trailer CRC remains the original value and must now reject.
    return raw.copyOf().apply{this[found+1]='I'.code.toByte()}
}

/** >2048 singleton buckets, with bundle row before targeted playable entry and InternalIds
 * before all relation data. The extra IDs are made-up strings and are never read from disk. */
private fun manyCatalog(aliasBefore:Boolean=false,aliasAfter:Boolean=false):ByteArray{
    val fill=2100
    val entryCount=fill+2
    val target=if(aliasAfter)fill else fill+1
    val keys=ByteArrayOutputStream();keys.write(little(entryCount))
    val offsets=ByteArrayOutputStream();offsets.write(little(entryCount))
    for(k in 0 until entryCount){
        val key=when(k){0->stableKey;1->"owner bucket";else->"fake-row-$k"}
        val at=keys.size();val kb=key.toByteArray(Charsets.US_ASCII)
        keys.write(0);keys.write(little(kb.size));keys.write(kb)
        val i=when(k){0->target;1->0;else->{ val n=k-1; if(n>=target)n+1 else n }}
        offsets.write(little(at,1,i))
    }
    val locs=ByteArrayOutputStream();locs.write(little(entryCount))
    for(i in 0 until entryCount){
        val v=when(i){
            0->little(2,1,-1,0,-1,1,1)
            target->little(1,0,1,0,-1,0,0)
            else->little(if(aliasBefore && i==1 || aliasAfter && i==entryCount-1)1 else i+3,
                1,-1,0,-1,i,1)
        }
        locs.write(v)
    }
    val meta=List(entryCount+3){i->when(i){1->fixtureLoc;2->"AssetBundles/$fixtureKey";else->"other/$i"}}
        .joinToString(","){'"'+it+'"'}
    val b=Base64.getEncoder()
    val plain=("""
        {"m_InternalIds":[$meta],
         "m_KeyDataString":"${b.encodeToString(keys.toByteArray())}",
         "m_BucketDataString":"${b.encodeToString(offsets.toByteArray())}",
         "m_EntryDataString":"${b.encodeToString(locs.toByteArray())}",
         "m_ProviderIds":["UnityEngine.ResourceManagement.ResourceProviders.BundledAssetProvider",
          "UnityEngine.ResourceManagement.ResourceProviders.AssetBundleProvider"],
         "m_resourceTypes":[
          {"m_ClassName":"UnityEngine.Timeline.TimelineAsset","m_AssemblyName":"Unity.Timeline"},
          {"m_ClassName":"UnityEngine.ResourceManagement.ResourceProviders.IAssetBundleResource","m_AssemblyName":"Unity.ResourceManager"}]}
    """.trimIndent()).toByteArray(Charsets.UTF_8)
    val result=ByteArrayOutputStream()
    ZipOutputStream(result).use{it.putNextEntry(ZipEntry("catalog_Remote.json"));it.write(plain);it.closeEntry()}
    return result.toByteArray()
}

fun main(){
    var count=0
    var n=0
    fun ok(s:String,v:Boolean){check(v){s};n++;println("PASS $s")}
    val proof=go(opened={count++})
    ok("exact primary/type/full-address/bundle-key/size join, one delayed packing open",
        proof.status==CnSingleIndexCodeV1.EXACT && proof.exactAddress==fixtureLoc && proof.key==fixtureKey && proof.size==68096L && count==1)
    ok("stored ZIP and explicit path prefix reconstruction",
        go(cat(deflated=false,prefixMode=true)).let{it.status==CnSingleIndexCodeV1.EXACT && it.exactAddress==fixtureLoc && it.key==fixtureKey})
    ok("no suffix or wrong-case key promoted; no packing open",go(cat(primary="Assets/fixture/$stableKey.playable"),opened={count++})
        .only(CnSingleIndexCodeV1.PRIMARY_KEY_MISSING) &&
        go(cat(primary=stableKey.uppercase()),opened={count++}).only(CnSingleIndexCodeV1.PRIMARY_KEY_MISSING) && count==1)
    ok("raw exact-key construction refuses duplicate alias before packing",
        go(cat(alias=stableKey.uppercase()),opened={count++}).only(CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY) && count==1)
    ok("type/primary index not inferred from .playable suffix",
        go(cat(wrongType=true)).only(CnSingleIndexCodeV1.TARGET_TYPE_REFUSED) &&
        go(cat(corruptPrimaryIndex=true)).only(CnSingleIndexCodeV1.TARGET_TYPE_REFUSED))
    ok("duplicate direct dependency and URL bundle key cannot be guessed",
        go(cat(depCount=2)).only(CnSingleIndexCodeV1.OWNER_UNPROVEN) &&
        go(cat(bundleID="https://example.invalid/any/$fixtureKey")).only(CnSingleIndexCodeV1.OWNER_UNPROVEN))
    ok("same basename under wrong physical directory rejected",
        go(pack=packing("wrong/subtest.bundle")).only(CnSingleIndexCodeV1.PACKING_KEY_MISSING))
    ok("duplicate or normalized case fold packing key fails closed",
        go(pack=packing(extra=""",{"Name":"${fixtureKey.uppercase()}","Size":68096}"""))
            .only(CnSingleIndexCodeV1.AMBIGUOUS_PACKING_KEY))
    ok("4MiB stored selected bundle is ceiling, not sizing proof for an actual file",
        go(pack=packing(size=4_194_305L)).only(CnSingleIndexCodeV1.BUNDLE_SIZE_LIMIT))
    val bad=corruptCrc(cat(deflated=false))
    ok("ZIP damaged payload, extra entry and trailing junk rejected",
        go(bad).only(CnSingleIndexCodeV1.ZIP_REFUSED) &&
        go(cat(extraZip=true)).only(CnSingleIndexCodeV1.ZIP_REFUSED) &&
        go(cat()+byteArrayOf(42)).only(CnSingleIndexCodeV1.ZIP_REFUSED))
    ok("cancel before first read does not touch packing",
        go(active={false},opened={count++}).only(CnSingleIndexCodeV1.CANCELLED) && count==1)
    ok("one typed timeline among subassets with owner-first dependencies",go(cat(subasset=2,bundleID="{PlatformUtils.AddressableLoadPath}/$fixtureKey")).status==CnSingleIndexCodeV1.EXACT)
    ok("a second timeline is ambiguous",go(cat(subasset=0)).only(CnSingleIndexCodeV1.TARGET_TYPE_REFUSED))
    ok("complete owner-first sizes keep dependency order",go(cat(subasset=2)).bundleSizes==listOf(68096L,19L))
    ok("missing non-owner member refuses the whole index",go(cat(subasset=2),
        pack=String(packing()).replace("other/unread","other/missing").toByteArray()).only(CnSingleIndexCodeV1.PACKING_KEY_MISSING))
    ok("duplicate non-owner member is ambiguous",go(cat(subasset=2),
        pack=packing(extra=""",{"Name":"other/unread.bundle","Size":19}""")).only(CnSingleIndexCodeV1.AMBIGUOUS_PACKING_KEY))
    val over=cat(deflated=false).apply{
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(22,96*1024*1024+1)
    }
    ok("expanded declaration above 96MiB rejects before packing",
        go(over,opened={count++}).only(CnSingleIndexCodeV1.INPUT_LIMIT) && count==1)
    val direct=MockFd(cat())
    ok("late IDs succeed without unnecessary rewind on the same owner",
        gained(direct).status==CnSingleIndexCodeV1.EXACT && direct.attempts==0 && direct.maxRequest<=16384)
    val old=MockFd(cat(late=false))
    val oldStored=MockFd(cat(late=false,deflated=false,prefixMode=true))
    ok("two legacy early-ID layouts replay only after first exact EOF and close before packing",
        gained(old).let{it.status==CnSingleIndexCodeV1.EXACT && it.exactAddress==fixtureLoc} &&
        gained(oldStored).let{it.status==CnSingleIndexCodeV1.EXACT && it.key==fixtureKey} &&
        listOf(old,oldStored).all{it.passes==1 && it.attempts==1 && it.closed && it.maxRequest<=16384})
    val denied=MockFd(cat(late=false),allow=false)
    var opened=0
    ok("no second file without same-stream rewind capability or when owner denies",
        gained(denied){opened++}.only(CnSingleIndexCodeV1.CATALOG_REPLAY_REFUSED) &&
        go(cat(late=false),opened={opened++}).only(CnSingleIndexCodeV1.CATALOG_REPLAY_REFUSED) &&
        denied.attempts==1 && denied.passes==0 && opened==0)
    val first=cat(late=false,deflated=false)
    val drift=cat(late=false,deflated=false,noise="other")
    check(first.size==drift.size)
    val shifted=MockFd(first,drift)
    ok("same length and fresh valid CRC are insufficient when replay raw digest differs",
        gained(shifted){opened++}.only(CnSingleIndexCodeV1.CATALOG_REPLAY_MISMATCH) &&
        shifted.passes==1 && opened==0)
    val damaged=MockFd(corruptCrc(first))
    ok("first-pass corruption cannot authorize even one lseek",
        gained(damaged){opened++}.only(CnSingleIndexCodeV1.ZIP_REFUSED) && damaged.attempts==0 && opened==0)
    ok("packing must reach exact closing JSON/EOF, not stop on first matching row",
        go(pack=packing()+byteArrayOf(42)).only(CnSingleIndexCodeV1.PACKING_FORMAT))
    val p=packing()
    val oversize=object:InputStream(){
        var at=0
        var max=0
        override fun read():Int {
            if(at==16*1024*1024+1)return -1
            val b=if(at<p.size)p[at].toInt() and 255 else 32
            at++; return b
        }
        override fun read(buffer:ByteArray,off:Int,len:Int):Int{
            max=maxOf(max,len)
            val possible=minOf(len,16*1024*1024+1-at)
            if(possible==0)return -1
            repeat(possible){i->buffer[off+i]=read().toByte()}
            return possible
        }
    }
    ok("packing streaming byte hard cap without overlarge requests",
        seekSelectedCnCutIndexPinV2(ByteArrayInputStream(cat()),{oversize},{true})
            .only(CnSingleIndexCodeV1.INPUT_LIMIT) && oversize.max<=16384)
    val owner=object:java.io.IOException("synthetic FD owner refusal"){}
    val failed=object:InputStream(){
        override fun read():Int=throw owner
        override fun read(b:ByteArray,off:Int,len:Int):Int=throw owner
    }
    ok("owner error comes back by exact exception identity",
        runCatching{seekSelectedCnCutIndexPinV2(failed,{opened++;ByteArrayInputStream(packing())},{true})}
            .exceptionOrNull()===owner && opened==0)
    val full=MockFd(manyCatalog())
    ok("2102 singleton relations, owner before target, early IDs, still exactly one replay",
        gained(full).let{it.status==CnSingleIndexCodeV1.EXACT && it.key==fixtureKey} &&
        full.attempts==1 && full.passes==1 && full.maxRequest<=16384)
    val before=MockFd(manyCatalog(aliasBefore=true))
    val after=MockFd(manyCatalog(aliasAfter=true))
    ok("another entry sharing selected InternalId before or after target is ambiguous; no replay",
        gained(before){opened++}.only(CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY) &&
        gained(after){opened++}.only(CnSingleIndexCodeV1.AMBIGUOUS_PRIMARY_KEY) &&
        before.attempts==0 && after.attempts==0 && opened==0)
    println("KIVOTOS_CN069_STREAM_V6: $n/$n PASS; fixture streams only, no real file or grant")
}
