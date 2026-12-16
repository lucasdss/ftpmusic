package com.lucasdss.ftpmusic.app.data.cover

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.ui.FtpColors
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DefaultCollectionCoverCatalogTest {

    private lateinit var catalog: DefaultCollectionCoverCatalog

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        catalog = DefaultCollectionCoverCatalog(context)
    }

    @Test
    fun `default pack is classic`() {
        assertEquals("classic", catalog.defaultPackId())
    }

    @Test
    fun `classic covers alias to anime assets`() {
        assertEquals("anime", catalog.coverAssetPackId("classic"))
        val r = catalog.resolveMix("classic", "Rock Mix")
        assertNotNull(r)
        assertTrue(
            "classic should resolve under anime folder, got ${r!!.assetPath}",
            r.assetPath.contains("collection_defaults/anime/"),
        )
        assertEquals("classic", r.packId)
        val listed = catalog.listAssets("classic")
        assertTrue(listed.isNotEmpty())
        assertTrue(listed.all { it.assetPath.contains("/anime/") })
    }

    @Test
    fun `exact mix slug resolves`() {
        val r = catalog.resolveMix("anime", "Rock Mix")
        assertNotNull(r)
        assertTrue(r!!.assetPath.contains("/mixes/rock_mix.webp") || r.assetPath.contains("/mixes/rock.webp"))
    }

    @Test
    fun `name minus mix falls back to genre slug`() {
        val r = catalog.resolveMix("anime", "Jazz Mix")
        assertNotNull(r)
        assertTrue(
            r!!.assetPath.endsWith("jazz_mix.webp") ||
                r.assetPath.endsWith("jazz.webp") ||
                r.assetPath.endsWith("default.webp"),
        )
    }

    @Test
    fun `dominantGenre exact maps to genre asset when name unknown`() {
        val r = catalog.resolveMix("anime", "Mystery Custom Mix", dominantGenre = "Rock")
        assertNotNull(r)
        assertTrue(
            "expected genre rock asset, got ${r!!.assetPath}",
            r.assetPath.endsWith("genres/rock.webp") || r.assetPath.endsWith("mixes/default.webp"),
        )
    }

    @Test
    fun `unknown dominantGenre falls through to default`() {
        val r = catalog.resolvePlaylist("anime", "Totally Unknown Playlist XYZ", dominantGenre = "NotARealGenre")
        assertNotNull(r)
        assertTrue(r!!.assetPath.endsWith("playlists/default.webp"))
    }

    @Test
    fun `listAssets returns webps and caches`() {
        val first = catalog.listAssets("anime")
        assertTrue(first.isNotEmpty())
        assertTrue(first.all { it.assetPath.endsWith(".webp") })
        val second = catalog.listAssets("anime")
        assertEquals(first.size, second.size)
        assertEquals(first.first().assetPath, second.first().assetPath)
    }

    @Test
    fun `listAssets unknown pack empty`() {
        assertTrue(catalog.listAssets("no-such-pack").isEmpty())
    }

    @Test
    fun `classic resolveGenre and resolvePlaylist alias anime assets`() {
        val genre = catalog.resolveGenre("classic", "Rock")
        assertNotNull(genre)
        assertTrue(
            "classic genre should resolve under anime folder, got ${genre!!.assetPath}",
            genre.assetPath.contains("collection_defaults/anime/"),
        )
        assertEquals("classic", genre.packId)

        val playlist = catalog.resolvePlaylist("classic", "Totally Unknown Playlist XYZ")
        assertNotNull(playlist)
        assertTrue(
            playlist!!.assetPath.contains("collection_defaults/anime/"),
        )
        assertEquals("classic", playlist.packId)
    }

    @Test
    fun `packsWithOwnCoverAssets excludes classic alias`() {
        val own = catalog.packsWithOwnCoverAssets()
        assertTrue(own.none { it.id == "classic" })
        assertTrue(own.any { it.id == "anime" })
        assertEquals(own.map { it.id }.toSet(), own.map { it.coversPackId }.toSet())
    }

    @Test
    fun `blank coverAssetPackId returns default pack`() {
        assertEquals("classic", catalog.coverAssetPackId(""))
        assertEquals("classic", catalog.coverAssetPackId("   "))
    }

    @Test
    fun `packs json ids match ThemeCatalog knownIds`() {
        val catalogIds = catalog.packs().map { it.id }.toSet()
        val themeIds = ThemeCatalog.knownIds()
        assertEquals(
            "catalog packs missing ThemeCatalog ids: ${themeIds - catalogIds}",
            themeIds,
            catalogIds,
        )
        assertEquals(
            "ThemeCatalog missing packs.json ids: ${catalogIds - themeIds}",
            catalogIds,
            themeIds,
        )
        for (id in catalogIds) {
            if (id == "classic") {
                assertEquals(FtpColors.Classic, ThemeCatalog.colors(id))
            } else {
                assertNotEquals(
                    "pack $id must not silently use Classic primary",
                    FtpColors.Classic.primary,
                    ThemeCatalog.colors(id).primary,
                )
            }
        }
    }
}
