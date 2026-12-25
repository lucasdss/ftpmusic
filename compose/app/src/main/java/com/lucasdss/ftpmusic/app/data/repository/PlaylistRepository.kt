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
    private val dbTransaction: DbTransactionRunner = object : DbTransactionRunner {
        override suspend fun <T> run(block: suspend () -> T): T = block()
    },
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
        val tempId = "new-${UUID.randomUUID()}"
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
        withContext(Dispatchers.IO) { importPlaylistInternal(playlistId) }
    }

    private suspend fun importPlaylistInternal(playlistId: String) {
        val preexisting = try {
            playlistDao.getById(playlistId)
        } catch (_: Exception) {
            null
        }
        val beforeEntities = if (preexisting?.id == playlistId) {
            try {
                playlistDao.getEntries(playlistId)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val beforeEntries = beforeEntities?.entrySnapshot()
        val params = authParams()
        val response = api.getPlaylist(params, id = playlistId)
        if (!auth.checkResponseStatus(response)) return
        val parsed = ServerPlaylistParser.parsePlaylist(response, playlistId) ?: return
        val canonicalId = parsed.id
        val existing = playlistDao.getById(canonicalId) ?: preexisting
        val alreadyImported = existing?.id == canonicalId
        if (alreadyImported) {
            if (existing!!.isConflicted) {
                Log.d("ftpmusic-playlist", "import abort — conflicted playlistId=$canonicalId")
                return
            }
            val pendingAfter = try {
                pendingChangeDao.pendingCountForPlaylist(canonicalId)
            } catch (e: Exception) {
                Log.w("ftpmusic-playlist", "pending re-check failed for $canonicalId: ${e.message}")
                return
            }
            if (pendingAfter > 0) {
                Log.d("ftpmusic-playlist", "import abort — pending outbound playlistId=$canonicalId")
                return
            }
        }
        val existingEntries = try {
            playlistDao.getEntries(canonicalId)
        } catch (_: Exception) {
            emptyList()
        }
        val claimedCount = parsed.songCount
            ?: maxOf(existing?.trackCount ?: 0, existingEntries.size)
        if (parsed.songs.isEmpty() && claimedCount > 0) {
            Log.w(
                "ftpmusic-playlist",
                "import abort — songCount=$claimedCount but entry missing/malformed playlistId=$playlistId",
            )
            return
        }
        val entryEntities = parsed.songs.mapIndexed { index, song ->
            PlaylistEntryEntity(playlistId = canonicalId, trackId = song.id, position = index)
        }
        val trackEntities = parsed.songs.map { it.toTrackEntity() }
        val normalizedCount = parsed.songCount ?: entryEntities.size
        val serverMeta = ServerPlaylistMeta(
            name = parsed.name,
            comment = parsed.comment,
            owner = parsed.owner,
            isPublic = parsed.isPublic,
            coverArt = parsed.coverArt,
        )
        val pendingTypes = try {
            pendingChangeDao.pendingTypesForPlaylist(canonicalId).toSet()
        } catch (_: Exception) {
            null
        }
        suspend fun mergedMeta(trackCount: Int): PlaylistEntity {
            val fetched = try {
                playlistDao.getById(canonicalId)
            } catch (_: Exception) {
                null
            }
            val latest = fetched?.takeIf { it.id == canonicalId }
                ?: existing?.takeIf { it.id == canonicalId }
                ?: PlaylistEntity(
                    id = canonicalId,
                    name = parsed.name ?: "Playlist",
                    trackCount = 0,
                )
            val baseline = (preexisting ?: existing)?.takeIf { it.id == canonicalId }
            val pendingEntryTotal = try {
                pendingEntryDao.countForPlaylist(canonicalId)
            } catch (_: Exception) {
                0
            }
            return mergePlaylistMetadata(
                baseline = baseline,
                latest = latest,
                server = serverMeta,
                pendingTypes = pendingTypes,
                trackCount = trackCount + pendingEntryTotal,
                clearConflict = false,
            )
        }

        // Persist tracks first, then playlist + entries atomically. Downloads are
        // queued only after the playlist is committed so workers never race a
        // half-imported playlist / never download tracks that were not applied.
        var entriesCommitted = false
        if (alreadyImported) {
            val afterEntriesRaw = try {
                playlistDao.getEntries(canonicalId)
            } catch (_: Exception) {
                Log.w("ftpmusic-playlist", "entry re-check failed for $canonicalId")
                return
            }
            val afterEntries = afterEntriesRaw.entrySnapshot()
            if (beforeEntries == null || afterEntries != beforeEntries) {
                Log.d(
                    "ftpmusic-playlist",
                    "import local_changed_during_fetch playlistId=$canonicalId",
                )
                // Entries stay local; keep trackCount aligned with those entries
                // and merge server metadata onto the latest Room row.
                dbTransaction.run {
                    playlistDao.upsertAll(listOf(mergedMeta(afterEntries.size)))
                }
            } else {
                if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
                entriesCommitted = dbTransaction.run {
                    val merged = mergedMeta(normalizedCount)
                    val ok = playlistDao.upsertImportedPlaylistIfUnchanged(
                        merged,
                        entryEntities,
                        beforeEntities ?: emptyList(),
                    )
                    if (!ok) {
                        playlistDao.upsertAll(listOf(mergedMeta(afterEntries.size)))
                    }
                    ok
                }
                if (!entriesCommitted) {
                    Log.d(
                        "ftpmusic-playlist",
                        "import local_changed_during_commit playlistId=$canonicalId",
                    )
                }
            }
        } else {
            if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
            entriesCommitted = dbTransaction.run {
                val merged = mergedMeta(normalizedCount)
                val ok = playlistDao.upsertImportedPlaylistIfUnchanged(
                    merged,
                    entryEntities,
                    emptyList(),
                )
                if (!ok) {
                    val localCount = try {
                        playlistDao.getEntries(canonicalId).size
                    } catch (_: Exception) {
                        existing?.trackCount ?: 0
                    }
                    playlistDao.upsertAll(listOf(mergedMeta(localCount)))
                }
                ok
            }
            if (!entriesCommitted) {
                Log.d(
                    "ftpmusic-playlist",
                    "import local_changed_during_commit playlistId=$canonicalId",
                )
            }
        }

        val autoDownload = storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
        if (autoDownload && entriesCommitted) {
            val quality = com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.fromKey(
                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
            )
            for (tid in entryEntities.map { it.trackId }.distinct()) {
                try {
                    downloadManager.requestDownload(tid, buildStreamUrl(tid, quality), quality)
                } catch (e: Exception) {
                    Log.w("ftpmusic-playlist", "autoDownload enqueue failed trackId=$tid: ${e.message}")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playlist",
                        "autoDownload failed trackId=$tid",
                        e,
                    )
                }
            }
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "import playlistId=$playlistId canonicalId=$canonicalId tracks=${entryEntities.size} " +
                "autoDownload=${autoDownload && entriesCommitted} committed=$entriesCommitted",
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
        val serverIds = ServerPlaylistParser.parseInventory(response).map { it.id }.toSet()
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
        val beforeEntities = try {
            playlistDao.getEntries(playlistId)
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "entry snapshot failed for $playlistId: ${e.message}")
            return
        }
        val beforeEntries = beforeEntities.entrySnapshot()
        val params = authParams()
        val response = api.getPlaylist(params, id = playlistId)
        if (!auth.checkResponseStatus(response)) return
        val parsed = ServerPlaylistParser.parsePlaylist(response, playlistId) ?: return

        // ADR-0139 hardening: re-check outbound pending / conflict after network
        // round-trip so a local edit during fetch is not overwritten.
        val latest = try {
            playlistDao.getById(playlistId)
        } catch (_: Exception) {
            null
        } ?: return // locally removed during fetch — never resurrect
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

        val effectiveSongCount = parsed.songCount
            ?: maxOf(latest.trackCount, beforeEntries.size)
        // Malformed: claimed tracks but nothing parseable — keep local entries.
        if (parsed.songs.isEmpty() && effectiveSongCount > 0) {
            Log.w(
                "ftpmusic-playlist",
                "refreshImported abort — songCount=$effectiveSongCount but entry missing/malformed " +
                    "playlistId=$playlistId",
            )
            return
        }

        val entryEntities = parsed.songs.mapIndexed { index, song ->
            PlaylistEntryEntity(playlistId = latest.id, trackId = song.id, position = index)
        }
        val serverMeta = ServerPlaylistMeta(
            name = parsed.name,
            comment = parsed.comment,
            owner = parsed.owner,
            isPublic = parsed.isPublic,
            coverArt = parsed.coverArt,
        )
        val pendingTypes = pendingChangeDao.pendingTypesOrNull(playlistId)
        suspend fun mergedMeta(trackCount: Int): PlaylistEntity {
            val fetched = try {
                playlistDao.getById(playlistId)
            } catch (_: Exception) {
                null
            }
            val current = fetched?.takeIf { it.id == playlistId } ?: latest
            val pendingEntryTotal = try {
                pendingEntryDao.countForPlaylist(playlistId)
            } catch (_: Exception) {
                0
            }
            return mergePlaylistMetadata(
                baseline = cached,
                latest = current,
                server = serverMeta,
                pendingTypes = pendingTypes,
                trackCount = trackCount + pendingEntryTotal,
                clearConflict = false,
            )
        }
        // When entries are committed and the server omits songCount, the parsed
        // entry list is the real count (legitimate shrink must update it).
        val serverCount = parsed.songCount ?: entryEntities.size

        val afterEntries = try {
            playlistDao.getEntries(playlistId).entrySnapshot()
        } catch (e: Exception) {
            Log.w("ftpmusic-playlist", "entry re-check failed for $playlistId: ${e.message}")
            return
        }
        // Local mutation during the network round-trip (including an in-flight
        // add flush): keep local entries AND their count, but still refresh the
        // other metadata. Do NOT use a size comparison — a legitimate server
        // shrink must apply.
        if (afterEntries != beforeEntries) {
            Log.d(
                "ftpmusic-playlist",
                "refreshImported local_changed_during_fetch playlistId=$playlistId",
            )
            dbTransaction.run {
                playlistDao.upsertAll(listOf(mergedMeta(afterEntries.size)))
            }
            return
        }

        val trackEntities = parsed.songs.map { it.toTrackEntity() }
        if (trackEntities.isNotEmpty()) trackDao.upsertTracksPreserveCache(trackEntities)
        val committed = dbTransaction.run {
            val ok = playlistDao.upsertImportedPlaylistIfUnchanged(
                mergedMeta(serverCount),
                entryEntities,
                beforeEntities,
            )
            if (!ok) {
                playlistDao.upsertAll(listOf(mergedMeta(afterEntries.size)))
            }
            ok
        }
        if (!committed) {
            Log.d(
                "ftpmusic-playlist",
                "refreshImported local_changed_during_commit playlistId=$playlistId",
            )
            return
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
        val localIds = playlistDao.getAll().map { it.id }.toSet()
        return ServerPlaylistParser.toPlaylistViews(response).filter { it.id !in localIds }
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
        val addedIds = dbTransaction.run {
            // Reject dead targets: playlist_entries has no FK, so adding to a
            // missing playlist would orphan entries and enqueue a doomed flush.
            if (playlistDao.getById(playlistId) == null) return@run emptyList()
            val existingIds = playlistDao.getEntries(playlistId).map { it.trackId }.toSet()
            val newTrackIds = trackIds.filter { it !in existingIds }.distinct()
            if (newTrackIds.isEmpty()) return@run emptyList()
            playlistDao.addTracksToPlaylist(playlistId, newTrackIds)
            pendingChangeDao.insert(
                PendingPlaylistChangeEntity(
                    playlistId = playlistId,
                    changeType = "add_tracks",
                    payload = newTrackIds.joinToString(","),
                ),
            )
            newTrackIds
        }
        if (addedIds.isEmpty()) return 0
        syncWorker.flushNow()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "addToPlaylist playlistId=$playlistId count=${addedIds.size}",
        )
        return addedIds.size
    }

    /** Resolve a process-scoped temp→server id alias recorded by the sync worker. */
    suspend fun resolvePlaylistId(requestedId: String): String? {
        if (playlistDao.getById(requestedId) != null) return requestedId
        val alias = syncWorker.resolveIdAlias(requestedId) ?: return null
        return if (playlistDao.getById(alias) != null) alias else null
    }

    /**
     * Local-first create + add, then await sync. Returns the server playlist id
     * on success, or null when offline / sync failed (local playlist still kept).
     */
    suspend fun createPlaylistWithTracksSynced(name: String, trackIds: List<String>): String? {
        val tempId = "new-${UUID.randomUUID()}"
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
        dbTransaction.run {
            playlistDao.upsertAll(listOf(updated))
            pendingChangeDao.insert(
                PendingPlaylistChangeEntity(
                    playlistId = playlistId,
                    changeType = "set_public",
                    payload = "public=$isPublic",
                ),
            )
        }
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
        // A flush during addToPlaylist may have remapped the temp playlist id to
        // the server id; pending rows and the count must follow the live row.
        val resolvedPlaylistId = if (playlistDao.getById(playlistId) != null) {
            playlistId
        } else {
            syncWorker.resolveIdAlias(playlistId) ?: playlistId
        }
        val pendingForPlaylist = if (resolvedPlaylistId == playlistId) {
            pending
        } else {
            pending.map { it.copy(playlistId = resolvedPlaylistId) }
        }
        dbTransaction.run {
            if (pendingForPlaylist.isNotEmpty()) {
                pendingForPlaylist.chunked(200).forEach { chunk ->
                    pendingEntryDao.upsertAll(chunk)
                }
            }
            val resolvedCount = try {
                val fromDb = playlistDao.getEntries(resolvedPlaylistId).size
                if (fromDb > 0) fromDb else matchedIds.distinct().size
            } catch (_: Exception) {
                matchedIds.distinct().size
            }
            if (pendingForPlaylist.isNotEmpty() || matchedIds.isNotEmpty()) {
                playlistDao.setTrackCount(
                    resolvedPlaylistId,
                    resolvedCount + pendingForPlaylist.size,
                    System.currentTimeMillis(),
                )
            }
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playlist",
            "importExternal playlistId=$resolvedPlaylistId matched=${matchedIds.size} " +
                "pending=${pendingForPlaylist.size} truncated=$truncated",
        )
        return ExternalImportResult(
            playlistId = resolvedPlaylistId,
            matched = matchedIds.distinct().size,
            pending = pendingForPlaylist.size,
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
            val row = pendingEntryDao.getById(pendingId)
            pendingEntryDao.deleteById(pendingId)
            if (row != null) {
                playlistDao.recomputeTrackCount(row.playlistId)
            }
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
                playlistDao.recomputeTrackCount(row.playlistId)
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
