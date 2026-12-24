package io.github.kivotos.studio

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean

private val swept=AtomicBoolean()
private val cacheExport=Regex("""studio-(?:ex-)?[0-9]+\.(?:gif|mp4|webm|zip|png)""")

/** A dead process cannot run its finally. Only sweep once per process on
 * startup, never on each export, and never descend into any directory. */
internal fun recoverExportCache(cache:File){
    if(swept.compareAndSet(false,true))pruneExportCache(cache,System.currentTimeMillis())
}

internal fun pruneExportCache(cache:File,now:Long){
    val cutoff=now-48L*60*60*1000
    cache.listFiles()?.forEach {file->
        if(cacheExport.matches(file.name) && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) &&
            file.lastModified() in 1L until cutoff)file.delete()
    }
}
