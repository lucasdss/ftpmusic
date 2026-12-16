package com.lucasdss.ftpmusic.app.data.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionCoverPackOrderTest {
    @Test
    fun `B3-1 active pack first then remaining by id`() {
        val packs = listOf(
            DefaultCollectionCoverCatalog.Pack("noir", "Noir", false),
            DefaultCollectionCoverCatalog.Pack("anime", "Anime", true),
            DefaultCollectionCoverCatalog.Pack("vintage", "Vintage", false),
        )
        val thumbs = CollectionCoverPackOrder.orderedThumbs(
            packs = packs,
            activePackId = "anime",
            resolveAsset = { id -> "collection_defaults/$id/mixes/default.webp" },
        )
        assertEquals("anime", thumbs.first().packId)
        assertEquals(listOf("anime", "noir", "vintage"), thumbs.map { it.packId })
    }

    @Test
    fun `B3-2 skips packs with blank asset`() {
        val packs = listOf(
            DefaultCollectionCoverCatalog.Pack("anime", "Anime", true),
            DefaultCollectionCoverCatalog.Pack("noir", "Noir", false),
        )
        val thumbs = CollectionCoverPackOrder.orderedThumbs(
            packs = packs,
            activePackId = "anime",
            resolveAsset = { id -> if (id == "noir") null else "path/$id.webp" },
        )
        assertEquals(1, thumbs.size)
        assertEquals("anime", thumbs.single().packId)
        assertTrue(thumbs.single().assetPath.isNotBlank())
    }

    @Test
    fun `classic active pack sorts first among own-asset packs`() {
        val packs = listOf(
            DefaultCollectionCoverCatalog.Pack("anime", "Anime", false),
            DefaultCollectionCoverCatalog.Pack("futuristic", "Futuristic", false),
            DefaultCollectionCoverCatalog.Pack("noir", "Noir", false),
        )
        val thumbs = CollectionCoverPackOrder.orderedThumbs(
            packs = packs,
            activePackId = "anime", // classic aliases → gallery uses anime as active
            resolveAsset = { id -> "collection_defaults/$id/mixes/default.webp" },
        )
        assertEquals("anime", thumbs.first().packId)
        assertEquals(listOf("anime", "futuristic", "noir"), thumbs.map { it.packId })
    }

    @Test
    fun `galleryHighlightPackId maps classic to anime when classic not in gallery`() {
        val gallery = listOf("anime", "futuristic", "noir")
        assertEquals(
            "anime",
            CollectionCoverPackOrder.galleryHighlightPackId(
                activePackId = "classic",
                galleryPackIds = gallery,
                coverAssetPackId = { if (it == "classic") "anime" else it },
            ),
        )
        assertEquals(
            "noir",
            CollectionCoverPackOrder.galleryHighlightPackId(
                activePackId = "noir",
                galleryPackIds = gallery,
                coverAssetPackId = { it },
            ),
        )
    }

    @Test
    fun `live theme flip classic to noir changes highlight and order`() {
        val packs = listOf(
            DefaultCollectionCoverCatalog.Pack("anime", "Anime", false),
            DefaultCollectionCoverCatalog.Pack("futuristic", "Futuristic", false),
            DefaultCollectionCoverCatalog.Pack("noir", "Noir", false),
        )
        val alias = { id: String -> if (id == "classic") "anime" else id }
        val galleryIds = packs.map { it.id }
        val classicHighlight = CollectionCoverPackOrder.galleryHighlightPackId(
            "classic",
            galleryIds,
            alias,
        )
        val classicThumbs = CollectionCoverPackOrder.orderedThumbs(
            packs = packs,
            activePackId = classicHighlight,
            resolveAsset = { id -> "collection_defaults/$id/mixes/default.webp" },
        )
        assertEquals("anime", classicThumbs.first().packId)

        val noirHighlight = CollectionCoverPackOrder.galleryHighlightPackId(
            "noir",
            galleryIds,
            alias,
        )
        val noirThumbs = CollectionCoverPackOrder.orderedThumbs(
            packs = packs,
            activePackId = noirHighlight,
            resolveAsset = { id -> "collection_defaults/$id/mixes/default.webp" },
        )
        assertEquals("noir", noirThumbs.first().packId)
        assertEquals("noir", noirHighlight)
    }
}
