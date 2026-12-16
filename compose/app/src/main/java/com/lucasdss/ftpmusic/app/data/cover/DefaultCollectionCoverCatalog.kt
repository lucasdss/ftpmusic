package com.lucasdss.ftpmusic.app.data.cover

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loads bundled style packs + subject catalog from
 * `assets/collection_defaults/` (ADR 0151).
 */
@Singleton
class DefaultCollectionCoverCatalog @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    data class Pack(
        val id: String,
        val label: String,
        val isDefault: Boolean,
        /** WebP folder id; equals [id] unless packs.json sets `"covers"` alias. */
        val coversPackId: String = id,
    )

    data class ResolvedAsset(
        val packId: String,
        val assetPath: String,
    )

    data class PackAsset(
        val packId: String,
        val folder: String,
        val fileName: String,
        val assetPath: String,
    )

    private val packsRef = AtomicReference<List<Pack>?>(null)
    private val genreSlugRef = AtomicReference<Map<String, String>?>(null)
    private val mixSlugRef = AtomicReference<Map<String, String>?>(null)
    private val playlistSlugRef = AtomicReference<Map<String, String>?>(null)
    private val assetsByPackRef = AtomicReference<Map<String, List<PackAsset>>>(emptyMap())

    fun packs(): List<Pack> = packsRef.get() ?: loadPacks().also { packsRef.set(it) }

    fun defaultPackId(): String =
        packs().firstOrNull { it.isDefault }?.id
            ?: packs().firstOrNull()?.id
            ?: "classic"

    /** Folder used for WebP assets (ADR-0194 cover alias, e.g. classic → anime). */
    fun coverAssetPackId(packId: String): String {
        val id = packId.trim()
        if (id.isBlank()) return defaultPackId()
        return packs().firstOrNull { it.id == id }?.coversPackId ?: id
    }

    /**
     * Packs that own their own WebP folder (excludes alias-only themes like classic).
     * Cover gallery / PackCoverBrowser use this to avoid duplicate identical thumbs.
     */
    fun packsWithOwnCoverAssets(): List<Pack> =
        packs().filter { it.coversPackId == it.id }

    fun resolveGenre(packId: String, genreName: String): ResolvedAsset? {
        val slug = genreSlug()[normalize(genreName)] ?: "default"
        return assetIfExists(packId, "genres/$slug.webp")
            ?: assetIfExists(packId, "genres/default.webp")
    }

    fun resolveMix(
        packId: String,
        mixName: String,
        dominantGenre: String? = null,
    ): ResolvedAsset? {
        val normalized = normalize(mixName)
        val exactSlug = mixSlug()[normalized]
        if (exactSlug != null) {
            assetIfExists(packId, "mixes/${exactSlug}_mix.webp")?.let { return it }
            assetIfExists(packId, "mixes/$exactSlug.webp")?.let { return it }
        }
        val withoutMix = genreSlug()[normalized.removeSuffix(" mix")]
        if (withoutMix != null) {
            assetIfExists(packId, "mixes/${withoutMix}_mix.webp")?.let { return it }
            assetIfExists(packId, "mixes/$withoutMix.webp")?.let { return it }
        }
        dominantGenreAsset(packId, dominantGenre)?.let { return it }
        return assetIfExists(packId, "mixes/default.webp")
    }

    fun resolvePlaylist(
        packId: String,
        playlistName: String,
        dominantGenre: String? = null,
    ): ResolvedAsset? {
        val slug = playlistSlug()[normalize(playlistName)]
        if (slug != null) {
            assetIfExists(packId, "playlists/$slug.webp")?.let { return it }
        }
        dominantGenreAsset(packId, dominantGenre)?.let { return it }
        return assetIfExists(packId, "playlists/default.webp")
    }

    /**
     * Lists bundled WebPs for [packId], grouped folders genres/mixes/playlists.
     * Cached in-process; safe to call repeatedly after first load.
     */
    fun listAssets(packId: String): List<PackAsset> {
        val id = packId.trim()
        if (id.isBlank()) return emptyList()
        assetsByPackRef.get()[id]?.let { return it }
        val loaded = loadPackAssets(id)
        assetsByPackRef.updateAndGet { prev -> prev + (id to loaded) }
        return loaded
    }

    fun assetUri(assetPath: String): String = "file:///android_asset/$assetPath"

    private fun dominantGenreAsset(packId: String, dominantGenre: String?): ResolvedAsset? {
        val genre = dominantGenre?.takeIf { it.isNotBlank() } ?: return null
        val slug = genreSlug()[normalize(genre)] ?: return null
        return assetIfExists(packId, "genres/$slug.webp")
    }

    private fun loadPackAssets(packId: String): List<PackAsset> {
        val assetRoot = coverAssetPackId(packId)
        val folders = listOf("genres", "mixes", "playlists")
        return buildList {
            for (folder in folders) {
                val names = try {
                    context.assets.list("collection_defaults/$assetRoot/$folder") ?: emptyArray()
                } catch (_: Exception) {
                    emptyArray()
                }
                names.filter { it.endsWith(".webp", ignoreCase = true) }
                    .sorted()
                    .forEach { fileName ->
                        add(
                            PackAsset(
                                packId = packId,
                                folder = folder,
                                fileName = fileName,
                                assetPath = "collection_defaults/$assetRoot/$folder/$fileName",
                            ),
                        )
                    }
            }
        }
    }

    private fun assetIfExists(packId: String, relative: String): ResolvedAsset? {
        val assetRoot = coverAssetPackId(packId)
        val path = "collection_defaults/$assetRoot/$relative"
        return try {
            context.assets.open(path).use { /* exists */ }
            ResolvedAsset(packId, path)
        } catch (_: Exception) {
            null
        }
    }

    private fun genreSlug(): Map<String, String> =
        genreSlugRef.get() ?: loadCatalogMaps().first.also { genreSlugRef.set(it) }

    private fun mixSlug(): Map<String, String> =
        mixSlugRef.get() ?: loadCatalogMaps().second.also { mixSlugRef.set(it) }

    private fun playlistSlug(): Map<String, String> =
        playlistSlugRef.get() ?: loadCatalogMaps().third.also { playlistSlugRef.set(it) }

    private fun loadPacks(): List<Pack> {
        val json = readAssetJson("collection_defaults/packs.json") ?: return listOf(
            Pack("classic", "Classic", true, coversPackId = "anime"),
        )
        val arr = json.optJSONArray("packs") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val covers = o.optString("covers").trim().ifBlank { id }
                add(
                    Pack(
                        id = id,
                        label = o.optString("label", id),
                        isDefault = o.optBoolean("default", false),
                        coversPackId = covers,
                    ),
                )
            }
        }
    }

    private fun loadCatalogMaps(): Triple<Map<String, String>, Map<String, String>, Map<String, String>> {
        val json = readAssetJson("collection_defaults/catalog.json")
            ?: return Triple(emptyMap(), emptyMap(), emptyMap())
        fun mapFrom(key: String): Map<String, String> {
            val obj = json.optJSONObject(key) ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) out[normalize(k)] = v
            }
            return out
        }
        return Triple(mapFrom("genres"), mapFrom("mixes"), mapFrom("playlists"))
    }

    private fun readAssetJson(path: String): JSONObject? = try {
        context.assets.open(path).bufferedReader().use { JSONObject(it.readText()) }
    } catch (_: Exception) {
        null
    }

    private fun normalize(name: String): String =
        name.trim().lowercase().replace('_', ' ').replace(Regex("\\s+"), " ")
}
