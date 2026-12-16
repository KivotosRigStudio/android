package io.github.kivotos.studio

import java.util.Base64

private const val badImage="GLB 仅支持内嵌贴图"
private const val badRange="GLB 数据范围无效或过大"
private val inlineImage=Regex("""data:(?:image/[a-z0-9.+_-]+|application/octet-stream)?;base64""",RegexOption.IGNORE_CASE)

/** This reader never retrieves an external resource. Validate the whole header, not an
 * arbitrary "base64," substring in a path, and allow whitespace only in the payload. */
internal fun glbImageStart(uri:String):Int {
    val comma=uri.indexOf(',')
    require(comma in 1..100 && comma<uri.lastIndex && inlineImage.matches(uri.substring(0,comma))){badImage}
    return comma+1
}

internal fun glbImageBytes(uri:String):ByteArray {
    val data=uri.substring(glbImageStart(uri))
    val payload=if(data.any {it.isWhitespace()})data.filterNot {it.isWhitespace()} else data
    require(payload.isNotEmpty()){badImage}
    return try {Base64.getDecoder().decode(payload)}
    catch(e:IllegalArgumentException){throw IllegalArgumentException(badImage,e)}
}

/** Validate a byte span before allocating an accessor output. Long arithmetic keeps stride
 * and element counts safe even if a file's metadata exceeds the available buffer. */
internal fun glbSpan(offset:Int,count:Int,element:Int,stride:Int,limit:Int):Int {
    require(offset>=0 && count>=0 && element>0 && stride>=element){badRange}
    val end=offset.toLong()+if(count==0)0L else (count-1L)*stride+element
    require(end<=limit){badRange}
    return end.toInt()
}

internal fun glbArraySize(count:Int,width:Int):Int {
    val n=count.toLong()*width
    require(count>=0 && width>0 && n<=16L*1024*1024){badRange}
    return n.toInt()
}

