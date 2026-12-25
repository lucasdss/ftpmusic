package com.lucasdss.ftpmusic.app.data.repository

import android.util.Log
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.cover.UserCoverLibrary
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistPendingEntryDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistPendingEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.playlistimport.ExternalImportResult
import com.lucasdss.ftpmusic.app.data.playlistimport.ExternalPlaylistMatcher
import com.lucasdss.ftpmusic.app.data.playlistimport.ImportParseResult
import com.lucasdss.ftpmusic.app.data.playlistimport.ImportTrackRef
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.ui.library.PlaylistView
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class PlaylistRepository @Inject constructor(
    private val api: SubsonicApi,
    private val playlistDao: PlaylistDao,
    private val pendingChangeDao: PendingPlaylistChangeDao,
    private val pendingEntryDao: PlaylistPendingEntryDao,
    private val syncWorker: PlaylistSyncWorker,
    private val trackDao: TrackDao,
    private val storage: SecureStorage,
    private val downloadManager: DownloadManager,
    private val coverStore: CollectionCoverStore,
    private val userCoverLibrary: UserCoverLibrary,
    private val externalMatcher: ExternalPlaylistMatcher,
) {
    companion object {
        const val COVER_PREFIX = "pl"
    }
    private val auth = SubsonicAuthHelper()

    private suspend fun authParams(): Map<String, String> {
        val user = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        val pass = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        return auth.buildAuthParams(user, pass)
    }

    /**
     * Create a new playlist locally and enqueue sync to server.
     * Returns the generated temp ID for immediate UI feedback.
     */
    suspend fun createPlaylist(name: String): String {
        val tempId = "new-${System.currentTimeMillis()}"
        val entity = PlaylistEntity(
            id = tempId,
            name = name,
            trackCount = 0,
            coverArt = null,
            updatedAt = System.currentTimeMillis(),
        )
        playlistDao.upsertAll(listOf(entity))
        pendingChangeDao.insert(
            PendingPlaylistChangeEntity(
                playlistId = tempId,
                changeType = "create",
                payload = "name=$name",
            ),
        )
        val synced = syncWorker.flushNowAndAwait()
        // Remap only — never match by name (duplicate titles → wrong playlist id).
        val serverId = if (synced) syncWorker.consumeIdRemap(tempId) else null
        val resolvedId = serverId ?: tempId
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "create playlistId=$tempId resolvedId=$resolvedId synced=$synced",
        )
        return resolvedId
    }

    /**
     * Import a playlist from the server — saves metadata, entries and track
     * entities locally, and (when `auto_download_playlists` is enabled) enqueues
     * the track downloads so the playlist is ready to play offline. Local-first:
     * the user manually imports/resyncs; Navidrome is only called for listing
     * (getPlaylists) and syncing (getPlaylist).
     */
    suspend fun importPlaylist(playlistId: String) {
        val params = authParams()
        val response = api.getPlaylist(params, id = playlistId)
        if (!auth.checkResponseStatus(response)) return
        val sr = response["subsonic-response"] as? Map<*, *> ?: return
        val pl = sr["playlist"] as? Map<*, *> ?: return

        val existing = playlistDao.getById(playlistId)
        val songCount = (pl["songCount"] as? Number)?.toInt() ?: 0
        val entries = pl["entry"] as? List<*>
        val entryEntities = mutableListOf<PlaylistEntryEntity>()
        val trackEntities = mutableListOf<TrackEntity>()
        entries?.forEachIndexed { index, e ->
            val m = e as? Map<*, *> ?: return@forEachIndexed
            val tid = m["id"] as? String ?: return@forEachIndexed
            entryEntities.add(PlaylistEntryEntity(playlistId = playlistId, trackId = tid, position = index))
            val rg = ReplayGainParse.fromSongMap(m)
            trackEntities.add(
                TrackEntity(
                    id = tid, title = m["title"] as? String ?: tid,
                    artist = m["artist"] as? String,
                    albumId = m["albumId"] as? String,
                    artistId = m["artistId"] as? String,
                    durationSeconds = (m["duration"] as? Number)?.toInt(),
                    trackNumber = (m["track"] as? Number)?.toInt(),
                    discNumber = (m["discNumber"] as? Number)?.toInt(),
                    bitrate = (m["bitRate"] as? Number)?.toInt(),
                    suffix = m["suffix"] as? String,
                    contentType = m["contentType"] as? String,
                    coverArtUrl = m["coverArt"] as? String,
                    path = m["path"] as? String,
                    rgTrackGain = rg.trackGain,
                    rgAlbumGain = rg.albumGain,
                    rgTrackPeak = rg.trackPeak,
                    rgAlbumPeak = rg.albumPeak,
                ),
            )
        }
        // Malformed payload (songCount>0 but no parseable entries) — do not wipe local rows.
        if (entryEntities.isEmpty() && songCount > 0) {
            Log.w(
                "ftpmusic-playlist",
                "import abort — songCount=$songCount but entry missing/malformed playlistId=$playlistId",
            )
            return
        }

        val entity = PlaylistEntity(
            id = pl["id"] as? String ?: playlistId,
            name = pl["name"] as? String ?: "Playlist",
            comment = pl["comment"] as? String,
            owner = pl["owner"] as? String,
            isPublic = (pl["public"] as? Boolean) ?: false,
            trackCount = songCount,
            coverArt = pl["coverArt"] as? String,
            lastSyncedAt = System.currentTimeMillis(),
            fixedCoverKind = existing?.fixedCoverKind,
            fixedCoverValue = existing?.fixedCoverValue,
        )
        playlistDao.upsertAll(listOf(entity))

        val autoDownload = storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
        // Local-first: once imported, the tracks must be downloaded so the
        // playlist is always ready to play (respects the auto-download toggle,
        // mirroring PlaylistDetailViewModel.syncFromServer).
        if (autoDownload) {
            val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
            )
            for (tid in entryEntities.map { it.trackId }) {
                downloadManager.requestDownload(tid, buildStreamUrl(tid, quality), quality)
            }
        }
        if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
        if (entryEntities.isNotEmpty()) {
            playlistDao.replaceEntries(playlistId, entryEntities)
        } else {
            // True empty playlist (songCount==0).
            playlistDao.clearEntries(playlistId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "import playlistId=$playlistId tracks=${entryEntities.size} autoDownload=$autoDownload",
        )
    }

    private fun buildStreamUrl(
        trackId: String,
        quality: com.lucasdss.ftpmusic.app.data.cache.DownloadQuality =
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
            ),
    ): String {
        val base = DynamicBaseUrl.url.trimEnd('/')
        val username = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        val password = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        return auth.buildStreamUrl(base, trackId, username, password, maxBitRate = quality.maxBitRate)
    }

    /**
     * ADR-0139 / 1A: refresh already-imported playlists during metadata sync.
     * Inventory via getPlaylists; intersect with local IDs; skip pending outbound
     * and conflicted playlists. Silent refresh — no auto-download.
     */
    suspend fun refreshImportedPlaylists() {
        val params = authParams()
        val response = try {
            api.getPlaylists(params)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "refreshImportedPlaylists inventory failed: ${e.message}")
            return
        }
        if (!auth.checkResponseStatus(response)) return
        val sr = response["subsonic-response"] as? Map<*, *> ?: return
        val pls = sr["playlists"] as? Map<*, *> ?: return
        val list = pls["playlist"] as? List<*> ?: return
        val serverIds = list.mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            m["id"] as? String
        }.toSet()
        if (serverIds.isEmpty()) return

        val local = try {
            playlistDao.getAll()
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "refreshImportedPlaylists local list failed: ${e.message}")
            return
        }
        for (cached in local) {
            if (cached.id.startsWith("new-")) continue
            if (cached.id !in serverIds) continue
            if (cached.isConflicted) continue
            val pending = try {
                pendingChangeDao.pendingCountForPlaylist(cached.id)
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "pending check failed for ${cached.id}: ${e.message}")
                continue
            }
            if (pending > 0) continue
            try {
                refreshImportedPlaylistSilent(cached.id, cached)
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "refreshImported ${cached.id} failed: ${e.message}")
            }
        }
    }

    /** Persist server playlist meta + entries without enqueueing downloads. */
    private suspend fun refreshImportedPlaylistSilent(playlistId: String, cached: PlaylistEntity) {
        val params = authParams()
        val response = api.getPlaylist(params, id = playlistId)
        if (!auth.checkResponseStatus(response)) return
        val sr = response["subsonic-response"] as? Map<*, *> ?: return
        val pl = sr["playlist"] as? Map<*, *> ?: return
        val songCount = (pl["songCount"] as? Number)?.toInt()
        val entries = pl["entry"] as? List<*>

        // ADR-0139 hardening: re-check outbound pending / conflict after network
        // round-trip so a local edit during fetch is not overwritten.
        val latest = playlistDao.getById(playlistId) ?: cached
        if (latest.isConflicted) {
            Log.d("ftpmusic-playlist", "refreshImported abort — conflicted playlistId=$playlistId")
            return
        }
        val pendingAfter = try {
            pendingChangeDao.pendingCountForPlaylist(playlistId)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "pending re-check failed for $playlistId: ${e.message}")
            return
        }
        if (pendingAfter > 0) {
            Log.d("ftpmusic-playlist", "refreshImported abort — pending outbound playlistId=$playlistId")
            return
        }

        val entryEntities = mutableListOf<PlaylistEntryEntity>()
        val trackEntities = mutableListOf<TrackEntity>()
        entries?.forEachIndexed { index, e ->
            val m = e as? Map<*, *> ?: return@forEachIndexed
            val tid = m["id"] as? String ?: return@forEachIndexed
            entryEntities.add(PlaylistEntryEntity(playlistId = playlistId, trackId = tid, position = index))
            val rg = ReplayGainParse.fromSongMap(m)
            trackEntities.add(
                TrackEntity(
                    id = tid,
                    title = m["title"] as? String ?: tid,
                    artist = m["artist"] as? String,
                    albumId = m["albumId"] as? String,
                    artistId = m["artistId"] as? String,
                    durationSeconds = (m["duration"] as? Number)?.toInt(),
                    trackNumber = (m["track"] as? Number)?.toInt(),
                    discNumber = (m["discNumber"] as? Number)?.toInt(),
                    bitrate = (m["bitRate"] as? Number)?.toInt(),
                    suffix = m["suffix"] as? String,
                    contentType = m["contentType"] as? String,
                    coverArtUrl = m["coverArt"] as? String,
                    path = m["path"] as? String,
                    rgTrackGain = rg.trackGain,
                    rgAlbumGain = rg.albumGain,
                    rgTrackPeak = rg.trackPeak,
                    rgAlbumPeak = rg.albumPeak,
                ),
            )
        }
        val effectiveSongCount = songCount ?: latest.trackCount
        // Malformed: claimed tracks but nothing parseable — keep local entries.
        if (entryEntities.isEmpty() && effectiveSongCount > 0) {
            Log.w(
                "ftpmusic-playlist",
                "refreshImported abort — songCount=$effectiveSongCount but entry missing/malformed " +
                    "playlistId=$playlistId",
            )
            return
        }

        val localCount = try {
            playlistDao.getEntries(playlistId).size
        } catch (_: Exception) {
            0
        }
        // Local-ahead: do not shrink Room when server is still empty/partial after
        // a local import add (import P1 / reconcile race).
        if (entryEntities.size < localCount) {
            Log.d(
                "ftpmusic-playlist",
                "refreshImported abort — local-ahead local=$localCount server=${entryEntities.size} " +
                    "playlistId=$playlistId",
            )
            val metaOnly = latest.copy(
                name = pl["name"] as? String ?: latest.name,
                comment = pl["comment"] as? String ?: latest.comment,
                owner = pl["owner"] as? String ?: latest.owner,
                isPublic = (pl["public"] as? Boolean) ?: latest.isPublic,
                coverArt = pl["coverArt"] as? String ?: latest.coverArt,
                lastSyncedAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            playlistDao.upsertAll(listOf(metaOnly))
            return
        }

        val playlistMeta = latest.copy(
            name = pl["name"] as? String ?: latest.name,
            comment = pl["comment"] as? String ?: latest.comment,
            owner = pl["owner"] as? String ?: latest.owner,
            isPublic = (pl["public"] as? Boolean) ?: latest.isPublic,
            trackCount = songCount ?: latest.trackCount,
            coverArt = pl["coverArt"] as? String ?: latest.coverArt,
            lastSyncedAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        playlistDao.upsertAll(listOf(playlistMeta))

        if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
        if (entryEntities.isNotEmpty()) {
            playlistDao.replaceEntries(playlistId, entryEntities)
        } else {
            // True empty playlist (songCount==0) and local also empty (guard above).
            playlistDao.clearEntries(playlistId)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "refreshImported playlistId=$playlistId tracks=${entryEntities.size}",
        )
    }

    /**
     * Fetch all server playlists and return only those not yet imported.
     */
    suspend fun loadServerPlaylists(): List<PlaylistView> {
        val params = authParams()
        val response = api.getPlaylists(params)
        if (!auth.checkResponseStatus(response)) return emptyList()
        val sr = response["subsonic-response"] as? Map<*, *> ?: return emptyList()
        val pls = sr["playlists"] as? Map<*, *> ?: return emptyList()
        val list = pls["playlist"] as? List<*> ?: return emptyList()
        val localIds = playlistDao.getAll().map { it.id }.toSet()
        return list.mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"] as? String ?: return@mapNotNull null
            if (id in localIds) return@mapNotNull null
            PlaylistView(
                id = id,
                name = m["name"] as? String ?: "",
                trackCount = (m["songCount"] as? Number)?.toInt() ?: 0,
            )
        }
    }

    /**
     * Add tracks to an existing playlist and enqueue sync.
     * Deduplicates tracks already present. Pending payload = actually-added ids only
     * (contract #8 — avoids server dupes on flush).
     *
     * @return count of tracks actually added (0 when empty input or all duplicates).
     */
    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Int {
        if (trackIds.isEmpty()) return 0
        val existingIds = playlistDao.getEntries(playlistId).map { it.trackId }.toSet()
        val newTrackIds = trackIds.filter { it !in existingIds }.distinct()
        if (newTrackIds.isEmpty()) return 0
        playlistDao.addTracksToPlaylist(playlistId, newTrackIds)
        pendingChangeDao.insert(
            PendingPlaylistChangeEntity(
                playlistId = playlistId,
                changeType = "add_tracks",
                payload = newTrackIds.joinToString(","),
            ),
        )
        syncWorker.flushNow()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "addToPlaylist playlistId=$playlistId count=${newTrackIds.size}",
        )
        return newTrackIds.size
    }

    /**
     * Local-first create + add, then await sync. Returns the server playlist id
     * on success, or null when offline / sync failed (local playlist still kept).
     */
    suspend fun createPlaylistWithTracksSynced(name: String, trackIds: List<String>): String? {
        val tempId = "new-${System.currentTimeMillis()}"
        playlistDao.upsertAll(
            listOf(
                PlaylistEntity(
                    id = tempId,
                    name = name,
                    trackCount = trackIds.size,
                    coverArt = null,
                    updatedAt = System.currentTimeMillis(),
                ),
            ),
        )
        pendingChangeDao.insert(
            PendingPlaylistChangeEntity(
                playlistId = tempId,
                changeType = "create",
                payload = "name=$name",
            ),
        )
        if (trackIds.isNotEmpty()) {
            playlistDao.addTracksToPlaylist(tempId, trackIds)
            pendingChangeDao.insert(
                PendingPlaylistChangeEntity(
                    playlistId = tempId,
                    changeType = "add_tracks",
                    payload = trackIds.joinToString(","),
                ),
            )
        }
        val synced = syncWorker.flushNowAndAwait()
        val serverId = if (synced) {
            syncWorker.consumeIdRemap(tempId)
                ?: playlistDao.getById(tempId)?.id?.takeUnless { it.startsWith("new-") }
        } else {
            null
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "createPlaylistWithTracksSynced tempId=$tempId serverId=$serverId synced=$synced",
        )
        // Only return server id when the full create+add flush succeeded (audit P0).
        return if (synced && serverId != null) serverId else null
    }

    /**
     * Online-direct publish used by Share Queue (ADR-0076). Prefer
     * [setPlaylistVisibility] for owner UI toggles (ADR-0175).
     */
    suspend fun setPlaylistPublic(playlistId: String, isPublic: Boolean): Boolean {
        return try {
            val params = authParams()
            val response = api.updatePlaylist(
                params,
                playlistId = playlistId,
                publicFlag = if (isPublic) "true" else "false",
            )
            if (!auth.checkResponseStatus(response)) return false
            playlistDao.getById(playlistId)?.let {
                playlistDao.upsertAll(listOf(it.copy(isPublic = isPublic)))
            }
            true
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "setPlaylistPublic failed: ${e.message}")
            false
        }
    }

    /**
     * Local-first visibility toggle (ADR-0175): Room → pending `set_public` → flush.
     * @return updated entity, or null if playlist missing.
     */
    suspend fun setPlaylistVisibility(playlistId: String, isPublic: Boolean): PlaylistEntity? {
        val current = playlistDao.getById(playlistId) ?: return null
        val updated = current.copy(isPublic = isPublic, updatedAt = System.currentTimeMillis())
        playlistDao.upsertAll(listOf(updated))
        pendingChangeDao.insert(
            PendingPlaylistChangeEntity(
                playlistId = playlistId,
                changeType = "set_public",
                payload = "public=$isPublic",
            ),
        )
        syncWorker.flushNow()
        return updated
    }

    /**
     * Pin a local-only fixed cover (navidrome id or library-relative path).
     * Switching covers does **not** delete prior library files (ADR 0151).
     */
    suspend fun setFixedCover(playlistId: String, kind: String, value: String) {
        if (!CollectionCoverKind.isValid(kind) || value.isBlank()) return
        playlistDao.getById(playlistId) ?: return
        playlistDao.updateFixedCover(
            id = playlistId,
            kind = kind,
            value = value,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /** Clear assignment only — retained library files are kept (ADR 0151). */
    suspend fun clearFixedCover(playlistId: String) {
        playlistDao.getById(playlistId) ?: return
        playlistDao.updateFixedCover(
            id = playlistId,
            kind = null,
            value = null,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Persist a cropped bitmap into the personal cover library and pin it.
     * Recycles [bitmap]. @return library relative path or null on failure.
     */
    suspend fun setFixedCoverFromCroppedBitmap(playlistId: String, bitmap: android.graphics.Bitmap): String? =
        withContext(Dispatchers.IO) {
            val entry = userCoverLibrary.importCroppedBitmap(bitmap) ?: return@withContext null
            setFixedCover(playlistId, CollectionCoverKind.LOCAL, entry.relativePath)
            entry.relativePath
        }

    /**
     * Playlist delete no longer removes retained library images (ADR 0151).
     * Legacy entity-scoped files under `pl_{id}.*` are cleaned if present.
     * ADR-0171: also drop unresolved external-import rows.
     */
    suspend fun onPlaylistDeleted(playlistId: String) {
        coverStore.deleteForPrefix(COVER_PREFIX, playlistId)
        try {
            pendingEntryDao.deleteByPlaylistId(playlistId)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "clear pending entries failed: ${e.message}")
        }
    }

    /**
     * ADR-0171 phase 4: OAuth connector → same [importExternal] pipeline.
     */
    suspend fun importExternalFromConnector(
        name: String,
        connector: com.lucasdss.ftpmusic.app.data.playlistimport.ExternalPlaylistConnector,
        remotePlaylistId: String,
    ): ExternalImportResult {
        val rows = connector.fetchPlaylist(remotePlaylistId)
        return importExternal(name = name, rows = rows)
    }

    /**
     * ADR-0171: create local playlist from external import rows.
     * Matched → local-first entries; unmatched → [playlist_pending_entries].
     */
    suspend fun importExternal(
        name: String,
        rows: List<ImportTrackRef>,
        truncated: Boolean = false,
        skippedBlank: Int = 0,
    ): ExternalImportResult {
        val capped = rows.take(ImportParseResult.MAX_ROWS)
        val playlistId = createPlaylist(name.trim().ifBlank { "Imported playlist" })
        val matchedIds = mutableListOf<String>()
        val pending = mutableListOf<PlaylistPendingEntryEntity>()
        for (ref in capped) {
            val title = ref.title.trim()
            if (title.isEmpty()) continue
            val hit = try {
                externalMatcher.match(ref)
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "match failed pos=${ref.position}: ${e.message}")
                null
            }
            if (hit != null) {
                matchedIds.add(hit.id)
            } else {
                pending.add(
                    PlaylistPendingEntryEntity(
                        id = UUID.randomUUID().toString(),
                        playlistId = playlistId,
                        position = ref.position,
                        title = title,
                        artistName = ref.artist?.trim()?.takeIf { it.isNotEmpty() },
                        albumName = ref.album?.trim()?.takeIf { it.isNotEmpty() },
                        durationMs = ref.durationMs,
                        isrc = ref.isrc?.trim()?.takeIf { it.isNotEmpty() },
                        externalSource = ref.sourceHint.name.lowercase(),
                        externalId = ref.externalId,
                        mbid = ref.mbid?.trim()?.takeIf { it.isNotEmpty() },
                        identityKey = ref.identityKey(),
                    ),
                )
            }
        }
        if (matchedIds.isNotEmpty()) {
            // Preserve import relative order among matched ids.
            addToPlaylist(playlistId, matchedIds.distinct())
            // Await flush so detail refresh cannot wipe local matches while
            // add_tracks is still in flight / server empty (import P1).
            syncWorker.flushNowAndAwait()
        }
        if (pending.isNotEmpty()) {
            pending.chunked(200).forEach { chunk ->
                pendingEntryDao.upsertAll(chunk)
            }
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "importExternal playlistId=$playlistId matched=${matchedIds.size} " +
                "pending=${pending.size} truncated=$truncated",
        )
        return ExternalImportResult(
            playlistId = playlistId,
            matched = matchedIds.distinct().size,
            pending = pending.size,
            skippedBlank = skippedBlank,
            truncated = truncated || rows.size > ImportParseResult.MAX_ROWS,
        )
    }

    suspend fun getPendingEntries(playlistId: String): List<PlaylistPendingEntryEntity> =
        try {
            pendingEntryDao.getByPlaylist(playlistId)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "getPendingEntries failed: ${e.message}")
            emptyList()
        }

    suspend fun removePendingEntry(pendingId: String) {
        try {
            pendingEntryDao.deleteById(pendingId)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "removePendingEntry failed: ${e.message}")
        }
    }

    /**
     * ADR-0171: promote unresolved pending rows when library gains a match.
     * Append-matched policy — do not re-interleave by stale import position.
     */
    suspend fun reconcilePendingEntries(): Int {
        val unresolved = try {
            pendingEntryDao.getAllUnresolved()
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "reconcile pending list failed: ${e.message}")
            return 0
        }
        if (unresolved.isEmpty()) return 0
        var promoted = 0
        for (row in unresolved) {
            val ref = ImportTrackRef(
                position = row.position,
                title = row.title,
                artist = row.artistName,
                album = row.albumName,
                durationMs = row.durationMs,
                isrc = row.isrc,
                mbid = row.mbid,
                externalId = row.externalId,
                sourceHint = ImportTrackRef.SourceHint.entries
                    .firstOrNull { it.name.equals(row.externalSource, ignoreCase = true) }
                    ?: ImportTrackRef.SourceHint.GENERIC,
            )
            val hit = try {
                externalMatcher.match(ref)
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "reconcile match failed id=${row.id}: ${e.message}")
                null
            } ?: continue
            try {
                addToPlaylist(row.playlistId, listOf(hit.id))
                pendingEntryDao.deleteById(row.id)
                promoted++
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "reconcile promote failed id=${row.id}: ${e.message}")
            }
        }
        if (promoted > 0) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-playlist",
                "reconcilePendingEntries promoted=$promoted",
            )
        }
        return promoted
    }
}
