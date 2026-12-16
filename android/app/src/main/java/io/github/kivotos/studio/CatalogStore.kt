package io.github.kivotos.studio

import android.util.JsonReader
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class PackingList(val revision: String, val entries: Map<String, Long>)

fun japanesePackingList(bytes: ByteArray): PackingList {
    val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun count(): Int = input.int.also { require(it >= 0 && it <= input.remaining()) { "日服清单长度无效" } }
    fun skip(n: Int) { input.position(Math.addExact(input.position(), n)) }
    fun string(): String {
        val length = input.int
        if (length == -1 || length == 0) return ""
        val utf8 = length < 0
        val size = if (utf8) { skip(4); length.inv() } else Math.multiplyExact(length, 2)
        require(size in 0..input.remaining())
        return ByteArray(size).also(input::get).toString(if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
    }
    require(input.get().toInt() == 4) { "未知日服清单格式" }
    val revision = string() + "-" + input.int
    val entries = LinkedHashMap<String, Long>()
    // MemoryPack stores full packages and incremental patches in separate lists.
    repeat(2) {
        repeat(count()) {
            require(input.get().toInt() == 8)
            string()
            skip(18)
            repeat(count()) {
                require(input.get().toInt() == 8)
                val name = string()
                val size = input.long
                skip(10)
                string()
                skip(8)
                string()
                if (name.endsWith(".bundle", true)) entries[name] = size
            }
            repeat(2) { skip(Math.multiplyExact(count(), 8)) }
        }
    }
    require(!input.hasRemaining())
    return PackingList(revision, entries)
}

fun chinesePackingList(input: InputStream): PackingList {
    val entries = LinkedHashMap<String, Long>()
    JsonReader(input.reader(Charsets.UTF_8)).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() != "BundleFiles") { reader.skipValue(); continue }
            reader.beginArray()
            while (reader.hasNext()) {
                reader.beginObject()
                var name = ""
                var size = 0L
                while (reader.hasNext()) when (reader.nextName()) {
                    "Name" -> name = reader.nextString()
                    "Size" -> size = reader.nextLong()
                    else -> reader.skipValue()
                }
                if (name.endsWith(".bundle", true)) entries[name] = size
                reader.endObject()
            }
            reader.endArray()
        }
        reader.endObject()
    }
    return PackingList("", entries)
}
