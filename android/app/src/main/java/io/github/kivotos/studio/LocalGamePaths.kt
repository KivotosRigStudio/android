package io.github.kivotos.studio

import java.io.File

/** The complete read boundary exposed by the game-file service. "Remote" in
 * playerCatalogPath is the name of a local Addressables catalog, never a URL. */
internal object LocalGamePaths {
    private val media=Regex("MediaPatch/[0-9]{1,20}_[0-9]{1,10}")
    private val cnMusic=Regex("MediaPatch/audio/bgm/[a-z0-9_]+\\.ogg")
    private fun GameRegion.packingName()=
        if(this==GameRegion.JAPAN)"BundlePackingInfo.bytes" else "BundlePackingInfo.json"

    fun region(pkg:String,relative:String,listing:Boolean):GameRegion {
        val region=requireNotNull(GameRegion.entries.singleOrNull {it.packageId==pkg})
        require(relative.none {it=='\\' || it==':' || it.isISOControl()})
        require(relative.split('/').none {it.isEmpty() || it=="." || it==".."})
        val root=region.bundleDirectory
        val catalog="$root/Catalog"
        val allowed=when {
            media.matches(relative) -> !listing
            region!=GameRegion.JAPAN && cnMusic.matches(relative) -> !listing
            relative==region.playerCatalogPath -> !listing
            relative==root || relative==catalog -> listing
            relative.startsWith("$catalog/") -> !listing && relative=="$catalog/${region.packingName()}"
            relative.startsWith("$root/") -> if(listing)!relative.endsWith(".bundle",true) else relative.endsWith(".bundle",true)
            else -> false
        }
        require(allowed){"只允许读取游戏资源包、音乐和资源目录"}
        return region
    }

    fun file(root:File,pkg:String,relative:String,listing:Boolean):File {
        region(pkg,relative,listing)
        val base=root.canonicalFile
        val resolved=File(base,relative).canonicalFile
        // Neither symlinks nor a sibling with a shared prefix may redirect
        // the privileged reader into another app, account or save directory.
        require(resolved==File(base,relative)){"资源路径无效"}
        return resolved
    }

    fun visible(region:GameRegion,parent:String,name:String,isDirectory:Boolean):Boolean {
        if(name.isBlank() || name=="." || name==".." || name.any {it=='/' || it=='\\' || it==':' || it.isISOControl()})return false
        if(parent=="${region.bundleDirectory}/Catalog")return !isDirectory && name==region.packingName()
        return isDirectory && !name.endsWith(".bundle",true) || !isDirectory && name.endsWith(".bundle",true)
    }
}
