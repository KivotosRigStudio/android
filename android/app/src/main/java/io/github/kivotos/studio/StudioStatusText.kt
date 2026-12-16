package io.github.kivotos.studio

/**
 * Only translate known display text. Captured clip keys, paths and counts are
 * opaque values, not dictionary lookups. No Java format strings from bundles.
 */
internal class StudioStatusText(private val words:Map<String,String>) {
    private data class Template(
        val prefix:String, val source:Regex, val target:String, val tokens:List<String>
    )
    private val token = Regex("""\{(?:n|total|id|path)\}""")
    private val patterns = words.entries.mapNotNull { (source,target) ->
        if ('{' !in source) return@mapNotNull null
        val matches=token.findAll(source).toList()
        if(matches.isEmpty())return@mapNotNull null
        val tokens=matches.map{it.value}
        // A malformed translation is less useful than the unchanged diagnostic.
        if(tokens.distinct().size!=tokens.size || tokens.sorted()!=token.findAll(target).map{it.value}.sorted().toList())
            return@mapNotNull null
        val pattern=buildString {
            var at=0
            for(field in matches) {
                append(Regex.escape(source.substring(at,field.range.first)))
                append(when(field.value) {
                    "{n}","{total}" -> """([0-9]{1,10})"""
                    "{id}" -> """([A-Za-z0-9_.-]{1,128})"""
                    else -> """(/[A-Za-z0-9_/.-]{1,384})"""
                })
                at=field.range.last+1
            }
            append(Regex.escape(source.substring(at)))
        }
        Template(source.substringBefore('{'),Regex(pattern),target,tokens)
    }
    internal fun translate(s:String):String? {
        words[s]?.let{return it}
        if('\n' in s) {
            val title=s.substringBefore('\n')
            return translate(title)?.plus(s.substring(title.length))
        }
        if(s.length>512 || s.none{it in '\u3400'..'\u9fff'})return null
        for(entry in patterns) {
            if(entry.prefix.isEmpty()) {
                if(entry.tokens.first()=="{n}" && s.first() !in '0'..'9')continue
            } else if(!s.startsWith(entry.prefix))continue
            val match=entry.source.matchEntire(s) ?: continue
            return token.replace(entry.target) { match.groupValues[entry.tokens.indexOf(it.value)+1] }
        }
        return null
    }
}
