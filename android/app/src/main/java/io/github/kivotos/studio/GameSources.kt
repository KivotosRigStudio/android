package io.github.kivotos.studio

enum class GameRegion(val label: String, val packageId: String, val bundleDirectory: String) {
    JAPAN("日服", "com.YostarJP.BlueArchive", "AssetBundles"),
    CHINA("国服", "com.RoamingStar.BlueArchive", "AssetBundles")
}

data class GameBundle(val region: GameRegion, val path: String, val size: Long, val modified: Long = 0, val available: Boolean = true) {
    val name: String get() = path.substringAfterLast('/')
    val gamePath: String get() = "${region.bundleDirectory}/$path"
}

private val actorBundleName=Regex("""^(?:prologdepengroup-)?assets-_mx-(?:characters|npcs)-(.+?)-_mx(?:dependency-(?:meshes|textures|materials|animationclips)|prolog)-""",RegexOption.IGNORE_CASE)

data class GameCatalog(val region: GameRegion, val bundles: List<GameBundle>, val version: String = "") {
    internal val byName by lazy { bundles.associateBy { it.name } }
    internal val prefabKeys by lazy {
        bundles.asSequence().filter {it.available && "-_mxload-prefabs-" in it.name}
            .map {it.name.substringBefore("-_mxload-prefabs-")}.toSet()
    }
    // A missing or wrong-sized file is still an indexed package. Keep this
    // lazy so an ordinary hit does not walk the catalog a second time.
    internal val incompletePrefabKeys by lazy {
        bundles.asSequence().filter {!it.available && "-_mxload-prefabs-" in it.name}
            .map {it.name.substringBefore("-_mxload-prefabs-")}.toSet()
    }
    internal val locallyReadyModels:Set<String> by lazy {
        actors.keys.filterTo(linkedSetOf()) {hasModel(it)}
    }
    internal val actors by lazy {
        val parts=mutableMapOf<String,MutableList<GameBundle>>()
        for(bundle in bundles){
            val name=bundle.name
            val key=if(name.startsWith("character-") && "-_mxload-animationclips-" in name)
                name.removePrefix("character-").substringBefore("-_mxload-animationclips-")
                else actorBundleName.find(name)?.groupValues?.get(1)?.lowercase() ?: continue
            if(key=="np0036" && "-npcs-" in name)continue
            parts.getOrPut(key){mutableListOf()}+=bundle
        }
        parts
    }
}

data class GameScan(val installed: Set<GameRegion>, val catalog: GameCatalog?, val unavailable: List<String>)

/** A failed explicit switch does not silently change servers. Keep the
 * previous index only when it still belongs to an installed app of the same
 * version. Refreshing the same failed server must not re-enable stale reads. */
internal fun GameScan.afterServerChoice(previous:GameCatalog?,requested:GameRegion?,
                                        versions:Map<GameRegion,String>):GameScan {
    if(catalog!=null || requested==null || previous==null || requested==previous.region)return this
    val oldCode=versions[previous.region] ?: return this
    if(previous.region !in installed || previous.version.substringBefore('-')!=oldCode)return this
    return copy(catalog=previous)
}

internal fun GameCatalog.isOtherVersion(origin:String):Boolean =
    GameRegion.entries.any {origin.startsWith(it.name+"/")} && origin!="${region.name}/$version"

internal val GameRegion.packingManifestPath:String get()=
    bundleDirectory+"/Catalog/"+if(this==GameRegion.JAPAN)"BundlePackingInfo.bytes" else "BundlePackingInfo.json"

internal class UnreadablePackingList(cause:Exception):IllegalArgumentException("本机资源清单不可读",cause)

internal fun parseGamePackages(lines: Sequence<String>): Map<GameRegion, String> {
    val row = Regex("""package:(\S+)\s+versionCode:(\d+)""")
    val installed = mutableMapOf<GameRegion, String>()
    for (line in lines.map { it.trim() }.filter { it.isNotEmpty() }) {
        if (line == "OK") return installed
        val match = row.matchEntire(line) ?: throw java.io.IOException("查询游戏包失败 · $line")
        val region = GameRegion.entries.find { it.packageId == match.groupValues[1] } ?: continue
        installed[region] = match.groupValues[2]
    }
    throw java.io.IOException("游戏包列表读取不完整")
}

fun scanGameSources(
    installed: Map<GameRegion, String>,
    listDirectory: (String, String) -> List<AdbFile>,
    readableBundle: (String, String) -> Boolean,
    packingList: (GameRegion) -> PackingList = { PackingList("", emptyMap()) },
    selected: GameRegion? = null,
): GameScan {
    val unavailable = mutableListOf<String>()
    for (region in GameRegion.entries) {
        if (selected != null && region != selected) continue
        val version = installed[region]
        if (version == null) {
            unavailable += "${region.label}未安装"
            continue
        }
        val pending = ArrayDeque<String>()
        pending.add("")
        val bundles = mutableListOf<GameBundle>()
        while (pending.isNotEmpty()) {
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            val prefix = pending.removeFirst()
            val directory = if (prefix.isEmpty()) region.bundleDirectory else "${region.bundleDirectory}/$prefix"
            for (entry in listDirectory(region.packageId, directory)) {
                if (entry.name.isEmpty() || entry.name == "." || entry.name == ".." || '/' in entry.name) continue
                val path = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                if (entry.isDirectory) {
                    if (entry.name != "Catalog") pending.add(path)
                } else if (entry.size > 0 && entry.name.endsWith(".bundle", ignoreCase = true)) {
                    bundles.add(GameBundle(region, path, entry.size, entry.modified))
                }
            }
        }
        if (bundles.none {
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            readableBundle(region.packageId, it.gamePath)
        }) {
            unavailable += "${region.label}未找到可读的本机资源包"
            continue
        }
        val packing = try {packingList(region)} catch(e:UnreadablePackingList) {
            // No data from this server can be mixed into the next attempt.
            unavailable += "${region.label} · 本机资源清单不可读"
            continue
        }
        val indexed = bundles.associateByTo(LinkedHashMap()) { it.path }
        for ((path, expectedSize) in packing.entries) {
            val local = indexed[path]
            if (local == null || local.size != expectedSize) {
                indexed[path] = GameBundle(region, path, expectedSize, available = false)
            }
        }
        val revision = listOf(version, packing.revision).filter { it.isNotBlank() }.joinToString("-")
        return GameScan(installed.keys, GameCatalog(region, indexed.values.sortedBy { it.path }, revision), unavailable)
    }
    return GameScan(installed.keys, null, unavailable)
}
