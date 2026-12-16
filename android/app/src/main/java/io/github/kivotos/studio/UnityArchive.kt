package io.github.kivotos.studio

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

private fun ByteBuffer.align(n: Int) { position((position() + n - 1) and -n) }
private fun ByteBuffer.skip(n: Int) { position(Math.addExact(position(), n)) }
private fun ByteBuffer.bytes(n: Int): ByteArray {
    require(n in 0..remaining()) { "Unity 数据长度越界" }
    return ByteArray(n).also { get(it) }
}
private fun ByteBuffer.cstring(): String {
    val start = position()
    while (get().toInt() != 0) { }
    val length=position()-start-1
    if(hasArray())return String(array(),arrayOffset()+start,length,Charsets.UTF_8)
    return duplicate().apply {position(start)}.bytes(length).toString(Charsets.UTF_8)
}
private fun ByteBuffer.sliceAt(offset: Int, length: Int): ByteBuffer {
    require(offset >= 0 && length >= 0 && offset <= limit() - length)
    return duplicate().apply { position(offset); limit(offset + length) }.slice().order(order())
}

private fun expand(block: ByteArray, rawSize: Int, compression: Int): ByteArray {
    checkStudioDecode()
    if (compression == 0) { require(rawSize == block.size); return block }
    require(compression in 2..3) { "不支持的 UnityFS 压缩方式 $compression" }
    val raw = ByteArray(rawSize)
    var src = 0
    var dst = 0
    fun length(base: Int): Int {
        if (base < 15) return base
        var result = base
        do {
            val part = block[src++].toInt() and 255
            result = Math.addExact(result, part)
        } while (part == 255)
        return result
    }
    var checkpoint=65536L
    while (src < block.size) {
        if(dst>=checkpoint){checkStudioDecode();checkpoint=dst+65536L}
        val token = block[src++].toInt() and 255
        val literals = length(token ushr 4)
        block.copyInto(raw, dst, src, src + literals)
        src += literals
        dst += literals
        if (src == block.size) break
        val distance = (block[src++].toInt() and 255) or ((block[src++].toInt() and 255) shl 8)
        require(distance in 1..dst)
        val match = length(token and 15) + 4
        repeat(match) { raw[dst] = raw[dst - distance]; dst++ }
    }
    require(dst == rawSize)
    return raw
}

private fun unityDirectory(name:String,input:ByteBuffer):ByteBuffer {
    require(input.cstring()=="UnityFS" && input.int in 7..8){"不支持的 UnityFS 资源包 · $name"}
    input.cstring()
    input.cstring()
    require(input.long==input.limit().toLong())
    val compressed=input.int
    val raw=input.int
    val flags=input.int
    input.align(16)
    val dataStart=input.position()
    val atEnd=flags and 128!=0
    if(atEnd)input.position(input.limit()-compressed)
    val table=ByteBuffer.wrap(expand(input.bytes(compressed),raw,flags and 63))
    if(atEnd)input.position(dataStart)
    if(flags and 512!=0)input.align(16)
    table.skip(16)
    return table
}

// Asset references use serialized CAB names, while Addressables lists only bundle files.
internal fun bundleAssets(name:String,file:FileInputStream):List<String> {
    val table=unityDirectory(name,file.channel.map(FileChannel.MapMode.READ_ONLY,0,file.channel.size()))
    table.skip(table.int*10)
    return List(table.int) {
        table.skip(20)
        table.cstring().lowercase()
    }.filter {it.startsWith("cab-") && '.' !in it}
}

class UnityArchive(name: String, bytes: ByteArray,maxExpanded:Int=Int.MAX_VALUE) {
    val resources = LinkedHashMap<String, ByteBuffer>()
    val assets = mutableListOf<UnityAsset>()
    init {
        val sourceBundle = name
        val input = ByteBuffer.wrap(bytes)
        val table = unityDirectory(name,input)
        val blocks = List(table.int) { Triple(table.int, table.int, table.short.toInt() and 63) }
        val expanded=blocks.sumOf {it.first.toLong()}
        require(expanded in 0L..maxExpanded.toLong()) {"UnityFS 展开大小超限"}
        checkStudioDecode()
        val payload = ByteBuffer.allocate(expanded.toInt())
        for ((size, packed, codec) in blocks) payload.put(expand(input.bytes(packed), size, codec))
        payload.rewind()
        repeat(table.int) {
            checkStudioDecode()
            val offset = Math.toIntExact(table.long)
            val size = Math.toIntExact(table.long)
            table.int
            val name = table.cstring()
            val data = payload.sliceAt(offset, size)
            if (name.startsWith("CAB-", true) && '.' !in name) assets += UnityAsset(name, data, sourceBundle)
            else resources[name.lowercase()] = data
        }
    }
}

private interface ExactExposureFieldReader : (ByteBuffer)->Any {
    fun readExactForVerifiedExposure(input:ByteBuffer):Any
}

private class Field(val type: String, val name: String, val flags: Int):ExactExposureFieldReader {
    val children = mutableListOf<Field>()
    override fun invoke(input:ByteBuffer):Any=read(input,false)
    override fun readExactForVerifiedExposure(input:ByteBuffer):Any=read(input,true)
    private fun read(input:ByteBuffer,exact:Boolean):Any {
        val value: Any = when (type) {
            "bool" -> input.get().toInt().let {raw->
                if(exact)require(raw==0 || raw==1)
                raw!=0
            }
            "char", "UInt8", "unsigned char" -> input.get().toInt() and 255
            "SInt8" -> input.get().toInt()
            "short", "SInt16" -> input.short.toInt()
            "UInt16", "unsigned short" -> input.short.toInt() and 65535
            "int", "SInt32", "UInt32", "unsigned int", "Type*" -> input.int
            "long long", "unsigned long long", "SInt64", "UInt64", "FileSize" -> input.long
            "float" -> input.float
            "double" -> input.double
            "string" -> {
                val bytes=input.bytes(input.int)
                val decoded=if(exact)Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    else bytes.toString(Charsets.UTF_8)
                input.align(4)
                decoded
            }
            "TypelessData" -> input.bytes(input.int)
            "Array" -> {
                val n = input.int
                require(n in 0..input.remaining())
                val element = children[1]
                when (element.type) {
                    "UInt8", "char", "SInt8" -> input.bytes(n)
                    "unsigned int", "UInt32", "int", "SInt32" -> IntArray(n) { input.int }
                    "float" -> FloatArray(n) { input.float }
                    else -> List(n) { element.read(input,exact) }
                }
            }
            else -> if (children.singleOrNull()?.type == "Array") children[0].read(input,exact)
                else {
                    require(children.isNotEmpty()) { "未知 Unity 字段 $type $name" }
                    if(exact)require(children.map{it.name}.toSet().size==children.size)
                    children.associate { it.name to it.read(input,exact) }
                }
        }
        if (flags and 0x4000 != 0) input.align(4)
        return value
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.fields() = this as Map<String, Any>
@Suppress("UNCHECKED_CAST")
internal fun Any?.rows() = this as List<Map<String, Any>>
internal fun Map<String, Any>.i(key: String) = (getValue(key) as Number).toInt()
internal fun Map<String, Any>.f(key: String) = (getValue(key) as Number).toFloat()

class UnityObject(val asset: UnityAsset, val id: Long, val classId: Int, private val data: ByteBuffer,
                  private val decode: (ByteBuffer) -> Any) {
    internal fun fieldsExactForVerifiedExposure():Map<String,Any> {
        val input=data.duplicate().order(data.order())
        val reader=decode as? ExactExposureFieldReader ?: error("No exact TypeTree reader")
        val value=reader.readExactForVerifiedExposure(input).fields()
        require(!input.hasRemaining())
        return value
    }
    internal val serializedBytes:Int get()=data.remaining()
    fun fields() = decode(data.duplicate().order(data.order())).fields()
    val name: String get() {
        val buf = data.duplicate().order(data.order())
        return buf.bytes(buf.int).toString(Charsets.UTF_8)
    }
}

class UnityAsset(val name: String, input: ByteBuffer, internal val sourceBundle:String="") {
    // A read-only view, not a second copy of the expanded bundle. Compare the selected
    // timeline with its freshly resolved CAB before using it to authorize a nested cast.
    private val encoded=input.asReadOnlyBuffer()
    internal fun sameCab(other:UnityAsset)=name.equals(other.name,true) &&
        sourceBundle==other.sourceBundle && encoded==other.encoded
    val objects = LinkedHashMap<Long, UnityObject>()
    val externals: List<String>
    val version: String
    init {
        input.skip(8)
        require(input.int == 22) { "未知 Unity serialized file 版本 · $name" }
        input.skip(4)
        val endian = input.get().toInt()
        input.skip(7)
        require(input.long == input.limit().toLong())
        val dataOffset = input.long
        input.skip(8)
        input.order(if (endian == 0) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        version = input.cstring()
        input.int
        require(input.get().toInt() != 0) { "资源缺少类型树 · $name" }
        val types = List(input.int) {
            val classId = input.int
            input.skip(3)
            input.skip(if (classId == 114) 32 else 16)
            val count = input.int
            val localSize = input.int
            val nodes = input.sliceAt(input.position(), Math.multiplyExact(count, 32))
            input.skip(nodes.limit())
            val local = input.bytes(localSize)
            fun symbol(offset: Int): String {
                if (offset < 0) return UnityStrings.at(offset and Int.MAX_VALUE)
                var end = offset
                while (local[end].toInt() != 0) end++
                return String(local, offset, end - offset, Charsets.UTF_8)
            }
            val stack = mutableListOf<Field>()
            repeat(count) {
                nodes.short
                val depth = nodes.get().toInt() and 255
                nodes.get()
                val type = symbol(nodes.int)
                val field = symbol(nodes.int)
                nodes.skip(8)
                val node = Field(type, field, nodes.int)
                nodes.skip(8)
                while (stack.size > depth) stack.removeAt(stack.lastIndex)
                stack.lastOrNull()?.children?.add(node)
                stack.add(node)
            }
            input.skip(Math.multiplyExact(input.int, 4))
            classId to stack.first()
        }
        repeat(input.int) {
            input.align(4)
            val id = input.long
            val start = Math.toIntExact(dataOffset + input.long)
            val size = input.int
            val (classId, type) = types[input.int]
            objects[id] = UnityObject(this,id,classId,input.sliceAt(start,size),type)
        }
        repeat(input.int) { input.int; input.align(4); input.long }
        externals = List(input.int) {
            input.cstring()
            input.skip(20)
            input.cstring().substringAfterLast('/').lowercase()
        }
    }
}

class UnityLibrary(archives: Iterable<UnityArchive>,private val external:((String)->UnityArchive?)?=null) {
    constructor(paths:List<File>):this(paths.map {UnityArchive(it.name,it.readBytes())})
    val assets = archives.flatMap { it.assets }.associateBy { it.name.lowercase() }
    internal var actorDiagnosticSources:ActorDiagnosticSources?=null
    private val resources = archives.flatMap { it.resources.entries }.associateTo(mutableMapOf()) { it.key to it.value }
    private val dependencies=mutableMapOf<String,UnityAsset>()

    /** The caller already proved this owner from an exact local prefab
     * address. Reuse a CAB opened earlier by resolve(), but never expose
     * other cached dependencies as candidates or replace a different CAB. */
    internal fun storyOwnerAssets(owner:String,open:()->UnityArchive):List<UnityAsset> {
        fun mounted(cab:String)=assets[cab] ?: dependencies[cab]
        val cached=(assets.values.asSequence()+dependencies.values.asSequence())
            .filter {it.sourceBundle==owner}.distinct().toList()
        if(cached.isNotEmpty()){
            require(cached.all {mounted(it.name.lowercase())===it})
            return cached
        }
        val archive=open()
        val cabs=archive.assets.map {it.name.lowercase()}
        require(cabs.isNotEmpty() && cabs.distinct().size==cabs.size && archive.assets.all {it.sourceBundle==owner})
        require(cabs.none {mounted(it)!=null} && archive.resources.keys.none {it in resources})
        resources.putAll(archive.resources)
        archive.assets.associateByTo(dependencies){it.name.lowercase()}
        return archive.assets
    }
    private fun dependency(name:String):UnityAsset? {
        if(name !in dependencies){
            val archive=external?.invoke(name) ?: return null
            resources.putAll(archive.resources)
            archive.assets.associateByTo(dependencies){it.name.lowercase()}
        }
        return dependencies[name]
    }
    fun resolve(owner: UnityAsset, ref: Map<String, Any>): UnityObject? {
        val id = ref["m_PathID"] as Long
        if (id == 0L) return null
        val index = ref.i("m_FileID")
        val cab = if(index==0)owner else owner.externals[index-1].let { assets[it] ?: dependency(it) }
        return cab?.objects?.get(id)
    }
    fun resource(path: String, offset: Long, size: Int): ByteArray {
        val data = requireNotNull(resources[path.substringAfterLast('/').lowercase()]) { "当前服缺少此资源 · $path" }
        return data.sliceAt(Math.toIntExact(offset), size).bytes(size)
    }
}
