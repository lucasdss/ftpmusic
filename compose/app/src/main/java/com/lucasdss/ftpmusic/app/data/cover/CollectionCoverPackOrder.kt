package com.lucasdss.ftpmusic.app.data.cover

/**
 * Defaults strip ordering: active pack first, then remaining packs (stable by id).
 */
object CollectionCoverPackOrder {
    data class PackThumb(val packId: String, val label: String, val assetPath: String)

    /**
     * Gallery highlight id when [activePackId] may be alias-only (classic → anime).
     * Prefer the active id when it owns assets; else the aliased folder pack.
     */
    fun galleryHighlightPackId(
        activePackId: String,
        galleryPackIds: Collection<String>,
        coverAssetPackId: (String) -> String,
    ): String =
        if (activePackId in galleryPackIds) activePackId else coverAssetPackId(activePackId)

    fun orderedThumbs(
        packs: List<DefaultCollectionCoverCatalog.Pack>,
        activePackId: String,
        resolveAsset: (packId: String) -> String?,
    ): List<PackThumb> {
        if (packs.isEmpty()) return emptyList()
        val active = packs.firstOrNull { it.id == activePackId } ?: packs.first()
        val rest = packs.filter { it.id != active.id }.sortedBy { it.id }
        return (listOf(active) + rest).mapNotNull { pack ->
            val path = resolveAsset(pack.id)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            PackThumb(pack.id, pack.label, path)
        }
    }
}
