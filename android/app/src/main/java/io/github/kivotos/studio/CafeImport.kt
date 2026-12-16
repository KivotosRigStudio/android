package io.github.kivotos.studio

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** An imported pack is an in-memory namespace, never an instruction to open a file or URL. */
private const val maxEntries=128
private const val maxPack=96*1024*1024
private const val maxModel=64*1024*1024
private const val maxManifest=256*1024
private const val badPath="家具包只支持包内的相对文件名"
private const val duplicate="家具包中存在重名文件"
private const val tooLarge="家具包过大或文件过多"
private const val badPack="请选择一个家具 ZIP 或一至两个 GLB 和可选的 pack.json"
private const val badZip="家具 ZIP 不完整或无法读取"

internal fun cafePackPath(input:String):String {
    require(input.length in 1..1024 && input.none {it.isISOControl() || it in "?:#"}){badPath}
    val normalized=Normalizer.normalize(input.replace('\\','/'),Normalizer.Form.NFC).removePrefix("./")
    val parts=normalized.split('/')
    require(parts.all {it.isNotBlank() && it.trim()!="." && it.trim()!=".."}){badPath}
    return normalized
}

private fun String.isManifest()=substringAfterLast('/').equals("pack.json",true)
private fun String.isModel()=endsWith(".glb",true)
private fun String.isArchive()=endsWith(".zip",true)
private fun String.limit()=if(isManifest())maxManifest else maxModel
private fun List<String>.checkDocuments() {
    require(size in 1..3){badPack}
    require(map {it.lowercase(Locale.ROOT)}.toSet().size==size){duplicate}
    if(size==1 && first().isArchive())return
    require(all {it.isModel() || it.isManifest()}){badPack}
    require(count {it.isManifest()}<=1){"家具包中有多份 pack.json"}
    require(count {it.isModel()} in 1..2){"家具包需要一至两个 GLB 文件"}
}

/** Charge actual bytes, including entries not kept. Advancing a ZipInputStream past an
 * ignored entry could otherwise decompress it outside the limit. Never trust a ZIP size. */
internal fun readCafeBytes(input:InputStream,limit:Int,keep:Boolean=true):Pair<ByteArray?,Int> {
    require(limit in 0..maxPack){tooLarge}
    val chunk=ByteArray(16*1024)
    val out=if(keep)ByteArrayOutputStream(minOf(limit,chunk.size)) else null
    var used=0
    while(true) {
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
        val n=input.read(chunk,0,minOf(chunk.size,limit-used+1))
        if(n<0)break
        require(n>0 && n<=limit-used){tooLarge}
        used+=n
        out?.write(chunk,0,n)
    }
    return out?.toByteArray() to used
}

/** Validate the whole picker selection before opening any body. Only the caller's granted
 * document handles are used; display names are not system paths. */
internal fun <T> readCafeDocuments(documents:List<T>,nameOf:(T)->String,open:(T)->InputStream):Map<String,ByteArray> {
    require(documents.size in 1..3){badPack}
    val names=documents.map {cafePackPath(nameOf(it)).also {name->require('/' !in name){badPath}}}
    names.checkDocuments()
    var left=maxPack
    return buildMap {
        for((i,name) in names.withIndex()){
            val (bytes,used)=open(documents[i]).use {readCafeBytes(it,minOf(left,name.limit()))}
            left-=used
            put(name,requireNotNull(bytes))
        }
    }
}

internal fun cafeDocuments(files:Map<String,ByteArray>):Map<String,ByteArray> {
    val names=files.keys.map(::cafePackPath)
    names.checkDocuments()
    var left=maxPack
    val checked=buildMap {
        for((i,value) in files.values.withIndex()){
            val path=names[i]
            require(value.size<=minOf(path.limit(),left)){tooLarge}
            left-=value.size
            put(path,value)
        }
    }
    if(names.size!=1 || !names.single().isArchive())return checked
    val result=linkedMapOf<String,ByteArray>()
    val seen=mutableSetOf<String>()
    var entries=0
    left=maxPack
    try {
        ZipInputStream(checked.values.single().inputStream()).use {zip->
            while(true) {
                val entry=zip.nextEntry ?: break
                require(++entries<=maxEntries){tooLarge}
                val directory=entry.isDirectory
                val path=if(directory && entry.name=="./")"." else cafePackPath(entry.name.removeSuffix("/"))
                val hidden=path.split('/').any {it.startsWith(".") || it.equals("__MACOSX",true)}
                val keep=!directory && !hidden && (path.isModel() || path.isManifest())
                if(keep){
                    require(seen.add(path.lowercase(Locale.ROOT))){duplicate}
                    require(result.size<3){badPack}
                    if(path.isManifest())require(result.keys.none {it.isManifest()}){"家具包中有多份 pack.json"}
                    if(path.isModel())require(result.keys.count {it.isModel()}<2){"家具包需要一至两个 GLB 文件"}
                }
                val limit=if(keep)minOf(left,path.limit()) else left
                require(entry.size<=limit.toLong()){tooLarge}
                val (body,used)=readCafeBytes(zip,limit,keep)
                left-=used
                if(body!=null)result[path]=body
                zip.closeEntry()
            }
        }
    } catch(e:ZipException){
        throw IllegalArgumentException(badZip,e)
    } catch(e:java.io.EOFException){
        throw IllegalArgumentException(badZip,e)
    }
    require(entries>0){badZip}
    result.keys.toList().checkDocuments()
    return result
}

internal data class CafePackModels(val furniture:String,val student:String?)
internal data class CafeModelInfo(val mesh:Boolean,val humanoid:Boolean,val clips:Set<String>)

/** Peek only at the bounded GLB JSON directory to distinguish two local files. The real
 * reader still validates and decodes the selected payloads; never open a referenced URI. */
internal fun cafeModelInfo(bytes:ByteArray):CafeModelInfo {
    val header=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(header.remaining()>=20 && header.int==0x46546c67 && header.int==2 && header.int==bytes.size){
        "请选择 glTF 2.0 二进制 GLB 文件"
    }
    val length=header.int
    require(header.int==0x4e4f534a && length in 1..minOf(header.remaining(),32*1024*1024)){"GLB 数据范围无效或过大"}
    val document=JSONObject(String(bytes,20,length,Charsets.UTF_8))
    val nodes=document.optJSONArray("nodes")
    val humanoid=(0 until (nodes?.length() ?: 0)).any {i->
        cafePelvis.matches(nodes?.optJSONObject(i)?.optString("name").orEmpty())
    }
    val takes=document.optJSONArray("animations")
    val clips=(0 until (takes?.length() ?: 0)).mapNotNullTo(linkedSetOf()) {i->
        takes?.optJSONObject(i)?.optString("name")?.ifBlank {"Animation ${i+1}"}
    }
    return CafeModelInfo((document.optJSONArray("meshes")?.length() ?: 0)>0,humanoid,clips)
}

private val cafePelvis=Regex("^bip001[ _]pelvis$",RegexOption.IGNORE_CASE)
private val cafeStudentFile=Regex("^(?:student|interaction|animation)(?:[_. -]|$)",RegexOption.IGNORE_CASE)
private val cafeFurnitureFile=Regex("^(?:furniture|prop)(?:[_. -]|$)",RegexOption.IGNORE_CASE)

internal fun cafePackModels(paths:Set<String>,furniture:String,student:String,studentClip:String="",
                            inspect:(String)->CafeModelInfo?={null}):CafePackModels {
    val models=paths.filter {it.isModel()}
    val folder=paths.singleOrNull {it.isManifest()}?.substringBeforeLast('/',"").orEmpty()
    fun resolve(text:String):String? {
        if(text.isEmpty())return null
        val name=cafePackPath(text)
        require(name.isModel()){badPath}
        val exact=models.filter {it==name || folder.isNotEmpty() && it=="$folder/$name"}
        if(exact.size>1)error(duplicate)
        if(exact.size==1)return exact.single()
        // A SAF multi-selection may have discarded the original folder. Only a unique
        // basename is acceptable, and never use this as a fallback for URI-like values.
        val base=name.substringAfterLast('/')
        return models.singleOrNull {it.substringAfterLast('/')==base} ?: error("家具包缺少文件 · $name")
    }
    var actor=resolve(student)
    var prop=resolve(furniture)
    if(models.size==2 && actor==null && prop==null){
        val info by lazy {models.associateWith(inspect)}
        // As in Web, a named interaction, skeleton-only file, matching clip or unique
        // humanoid identifies the motion. Never silently pick a file when both match.
        actor=models.singleOrNull {cafeStudentFile.containsMatchIn(it.substringAfterLast('/'))}
            ?: models.singleOrNull {info[it]?.mesh==false}
            ?: models.singleOrNull {studentClip.isNotBlank() && info[it]?.clips?.contains(studentClip)==true}
            ?: models.singleOrNull {info[it]?.humanoid==true}
        if(actor==null)prop=models.singleOrNull {cafeFurnitureFile.containsMatchIn(it.substringAfterLast('/'))}
    }
    val exactProp=prop ?: models.singleOrNull {it!=actor} ?: error("请在 pack.json 指定家具模型")
    val exactActor=actor ?: models.singleOrNull {it!=exactProp}
    require(exactProp!=exactActor){"家具和学生动作必须使用不同的 GLB"}
    return CafePackModels(exactProp,exactActor)
}

internal fun cafePackNumber(value:Any?):Float {
    val number=(value as? Number)?.toFloat()
    require(number!=null && number.isFinite()){"家具包参数无效"}
    return number
}

