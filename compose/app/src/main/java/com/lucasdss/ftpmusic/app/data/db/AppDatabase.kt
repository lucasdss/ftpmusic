package com.lucasdss.ftpmusic.app.data.db

import androidx.room.Database
import androidx.room.Index
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
@Database(
    entities = [
        ServerEntity::class,
        ArtistEntity::class,
        AlbumEntity::class,
        TrackEntity::class,
        GenreEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        PlaylistPendingEntryEntity::class,
        PendingPlaylistChangeEntity::class,
        CachedAlbumEntity::class,
        CachedArtistEntity::class,
        CachedAlbumTrackEntity::class,
        CacheQueueItemEntity::class,
        SessionStateEntity::class,
        QueueItemEntity::class,
        QueueStateEntity::class,
        LyricsCacheEntity::class,
        QueueJournalEntity::class,
        CachedGenreEntity::class,
        CachedGenreSongEntity::class,
        DailyMixEntity::class,
        DailyMixTrackEntity::class,
        CustomMixEntity::class,
        CustomMixCacheTrackEntity::class,
        CustomMixStateEntity::class,
        TrackWaveformEntity::class,
        RadioFavoriteEntity::class,
        ListenEventEntity::class,
        DesiredItemEntity::class,
        SyncSkipAlbumEntity::class,
        UserCoverImageEntity::class,
        GenreCoverEntity::class,
        ArtPaletteCacheEntity::class,
        // search_fts is FTS5 managed outside Room entities (ADR 0084) — see FTS5_CALLBACK
    ],
    version = 77,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun genreDao(): GenreDao

    // abstract fun sessionStateDao(): SessionStateDao
    abstract fun cacheQueueDao(): CacheQueueDao
    abstract fun queueDao(): QueueDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playlistPendingEntryDao(): PlaylistPendingEntryDao
    abstract fun pendingPlaylistChangeDao(): PendingPlaylistChangeDao
    abstract fun cachedMetadataDao(): CachedMetadataDao
    abstract fun lyricsCacheDao(): LyricsCacheDao
    abstract fun queueJournalDao(): QueueJournalDao
    abstract fun genreMixDao(): GenreMixDao
    abstract fun customMixDao(): CustomMixDao
    abstract fun trackWaveformDao(): TrackWaveformDao
    abstract fun radioFavoriteDao(): RadioFavoriteDao
    abstract fun listenEventDao(): ListenEventDao
    abstract fun desiredItemDao(): DesiredItemDao
    abstract fun syncSkipAlbumDao(): SyncSkipAlbumDao
    abstract fun userCoverImageDao(): UserCoverImageDao
    abstract fun genreCoverDao(): GenreCoverDao
    abstract fun artPaletteCacheDao(): ArtPaletteCacheDao
    // search_fts via SearchFtsDao @Singleton (not Room @Dao) — ADR 0084

    companion object {
        /** Keep in sync with `@Database(version = …)`. Used by config backup/restore. */
        const val VERSION = 77

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_scrobbles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `track_id` TEXT NOT NULL, `listened_at` INTEGER NOT NULL, `duration_seconds` INTEGER NOT NULL, `flushed` INTEGER NOT NULL DEFAULT 0)",
                )
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT PRIMARY KEY NOT NULL, `server_id` TEXT NOT NULL, `name` TEXT NOT NULL, `comment` TEXT, `owner` TEXT, `is_public` INTEGER NOT NULL, `track_count` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `is_conflicted` INTEGER NOT NULL DEFAULT 0, `conflict_message` TEXT)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `playlist_id` TEXT NOT NULL, `track_id` TEXT NOT NULL, `position` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_playlist_changes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `playlist_id` TEXT NOT NULL, `change_type` TEXT NOT NULL, `payload` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `flushed` INTEGER NOT NULL DEFAULT 0)",
                )
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `last_played_at` INTEGER")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `play_count` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `cached_at` INTEGER")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cache_queue_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `track_id` TEXT NOT NULL, `remote_url` TEXT NOT NULL, `priority` INTEGER NOT NULL DEFAULT 2, `status` TEXT NOT NULL DEFAULT 'pending', `created_at` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cache_queue_items_track_id` ON `cache_queue_items` (`track_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cache_queue_items_status` ON `cache_queue_items` (`status`)",
                )
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `session_state` (`id` INTEGER PRIMARY KEY NOT NULL, `queue_json` TEXT NOT NULL, `current_index` INTEGER NOT NULL DEFAULT 0, `position_ms` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL)",
                )
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // positionMs Kotlin type changed Int→Long; SQLite INTEGER unchanged
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `queue_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `track_id` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT, `album` TEXT, `cover_art_id` TEXT, `url` TEXT NOT NULL, `position` INTEGER NOT NULL, `duration_seconds` INTEGER, `added_at` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_queue_items_position` ON `queue_items` (`position`)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Drop and recreate to fix schema validation (AUTOINCREMENT nullability)
                db.execSQL("DROP TABLE IF EXISTS `queue_items`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `queue_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `track_id` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT, `album` TEXT, `cover_art_id` TEXT, `url` TEXT NOT NULL, `position` INTEGER NOT NULL, `duration_seconds` INTEGER, `added_at` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_queue_items_position` ON `queue_items` (`position`)")
                db.execSQL("ALTER TABLE `cache_queue_items` ADD COLUMN `downloaded_bytes` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `cache_queue_items` ADD COLUMN `total_bytes` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
        )
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE queue_items ADD COLUMN artist_id TEXT")
                db.execSQL("ALTER TABLE queue_items ADD COLUMN album_id TEXT")
            }
        }
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE session_state ADD COLUMN is_casting INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE session_state ADD COLUMN cast_device_name TEXT")
            }
        }
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN artist TEXT")
            }
        }
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN genre TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS genres (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, song_count INTEGER NOT NULL DEFAULT 0, album_count INTEGER NOT NULL DEFAULT 0)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_genres_name ON genres (name)")
            }
        }
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cache_queue_items ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN coverArt TEXT")
            }
        }
        val ALL_MIGRATIONS_10 = ALL_MIGRATIONS + MIGRATION_9_10
        val ALL_MIGRATIONS_11 = ALL_MIGRATIONS_10 + MIGRATION_10_11
        val ALL_MIGRATIONS_12 = ALL_MIGRATIONS_11 + MIGRATION_11_12
        val ALL_MIGRATIONS_13 = ALL_MIGRATIONS_12 + MIGRATION_12_13
        val ALL_MIGRATIONS_14 = ALL_MIGRATIONS_13 + MIGRATION_13_14
        val ALL_MIGRATIONS_15 = ALL_MIGRATIONS_14 + MIGRATION_14_15
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playback_state` (`id` INTEGER PRIMARY KEY NOT NULL, `trackId` TEXT, `title` TEXT, `artist` TEXT, `album` TEXT, `albumId` TEXT, `artistId` TEXT, `coverArtId` TEXT, `durationMs` INTEGER NOT NULL DEFAULT 0, `positionMs` INTEGER NOT NULL DEFAULT 0, `isPlaying` INTEGER NOT NULL DEFAULT 0, `isCasting` INTEGER NOT NULL DEFAULT 0, `castDeviceName` TEXT, `repeatMode` INTEGER NOT NULL DEFAULT 0, `shuffleEnabled` INTEGER NOT NULL DEFAULT 0, `updatedAt` INTEGER NOT NULL)",
                )
            }
        }
        val ALL_MIGRATIONS_16 = ALL_MIGRATIONS_15 + MIGRATION_15_16

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS lyrics_cache (trackId TEXT NOT NULL PRIMARY KEY, artist TEXT, title TEXT, syncedLinesJson TEXT, unstructuredText TEXT, fetchedAt INTEGER NOT NULL)",
                )
            }
        }
        val ALL_MIGRATIONS_17 = ALL_MIGRATIONS_16 + MIGRATION_16_17

        // Migration 17→18: add cacheVersion column to lyrics_cache for schema version tracking
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Old caches default to version 0 — they'll be invalidated on next read
                database.execSQL("ALTER TABLE lyrics_cache ADD COLUMN cacheVersion INTEGER NOT NULL DEFAULT 0")
            }
        }
        val ALL_MIGRATIONS_18 = ALL_MIGRATIONS_17 + MIGRATION_17_18

        // Migration 18→19: add rawJson column for raw API response preservation
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE lyrics_cache ADD COLUMN rawJson TEXT")
            }
        }
        val ALL_MIGRATIONS_19 = ALL_MIGRATIONS_18 + MIGRATION_18_19

        // Migration 19→20: add index on playlist_entries.playlist_id for query performance
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // IF NOT EXISTS makes this idempotent — works for both upgrade and fresh install
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_playlist_entries_playlist_id ON playlist_entries (playlist_id)",
                )
            }
        }
        val ALL_MIGRATIONS_20 = ALL_MIGRATIONS_19 + MIGRATION_19_20

        // Migration 20→21: add cached_albums and cached_artists tables for offline metadata
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cached_albums (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        artist TEXT,
                        artist_id TEXT,
                        year INTEGER,
                        cover_art TEXT,
                        song_count INTEGER,
                        duration INTEGER,
                        genre TEXT,
                        cached_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cached_artists (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        cover_art TEXT,
                        album_count INTEGER,
                        cached_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_21 = ALL_MIGRATIONS_20 + MIGRATION_20_21

        // Migration 21→22: add index on pending_playlist_changes for flush queries
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_pending_playlist_changes_flushed_created_at ON pending_playlist_changes (flushed, created_at)",
                )
            }
        }
        val ALL_MIGRATIONS_22 = ALL_MIGRATIONS_21 + MIGRATION_21_22

        // Migration 22→23: add cached_album_tracks for offline album detail
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cached_album_tracks (
                        id TEXT NOT NULL PRIMARY KEY,
                        album_id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        artist TEXT,
                        duration INTEGER,
                        track_number INTEGER,
                        cover_art TEXT,
                        suffix TEXT,
                        content_type TEXT
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_cached_album_tracks_album_id ON cached_album_tracks (album_id)",
                )
            }
        }
        val ALL_MIGRATIONS_23 = ALL_MIGRATIONS_22 + MIGRATION_22_23

        // Migration 23→24: add queue_journal for source-based playback history
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS queue_journal (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        source_type TEXT NOT NULL,
                        source_id TEXT NOT NULL,
                        source_name TEXT,
                        track_ids_json TEXT NOT NULL,
                        position INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_queue_journal_source ON queue_journal (source_type, source_id)",
                )
            }
        }
        val ALL_MIGRATIONS_24 = ALL_MIGRATIONS_23 + MIGRATION_23_24

        // Migration 24→25: add cached_genres and cached_genre_songs for Genre Mixes
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_genres (name TEXT PRIMARY KEY NOT NULL, song_count INTEGER NOT NULL DEFAULT 0, album_count INTEGER NOT NULL DEFAULT 0, cached_at INTEGER NOT NULL)",
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_genre_songs (id TEXT PRIMARY KEY NOT NULL, genre TEXT NOT NULL, title TEXT NOT NULL, artist TEXT, album_id TEXT, artist_id TEXT, duration INTEGER, track_number INTEGER, cover_art TEXT, suffix TEXT, content_type TEXT)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_genre_songs_genre ON cached_genre_songs (genre)",
                )
            }
        }
        val ALL_MIGRATIONS_25 = ALL_MIGRATIONS_24 + MIGRATION_24_25

        // Migration 25→26: add daily_mix table for once-daily genre mix persistence
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS daily_mix (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, genre TEXT NOT NULL, track_ids_json TEXT NOT NULL, created_at INTEGER NOT NULL)",
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_daily_mix_date_genre ON daily_mix (date, genre)",
                )
            }
        }
        val ALL_MIGRATIONS_26 = ALL_MIGRATIONS_25 + MIGRATION_25_26

        // Migration 26→27: add user_rating column to tracks
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN user_rating INTEGER")
            }
        }
        val ALL_MIGRATIONS_27 = ALL_MIGRATIONS_26 + MIGRATION_26_27

        // Migration 27→28: add genre, year, artist_id, disc_number, bitrate, size to cached_album_tracks
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN genre TEXT")
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN year INTEGER")
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN artist_id TEXT")
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN disc_number INTEGER")
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN bitrate INTEGER")
                database.execSQL("ALTER TABLE cached_album_tracks ADD COLUMN size INTEGER")
            }
        }
        val ALL_MIGRATIONS_28 = ALL_MIGRATIONS_27 + MIGRATION_27_28

        // Migration 28→29: daily_mix_tracks join table, drop track_ids_json from daily_mix
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create join table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS daily_mix_tracks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        mix_id INTEGER NOT NULL,
                        track_id TEXT NOT NULL,
                        position INTEGER NOT NULL,
                        FOREIGN KEY (mix_id) REFERENCES daily_mix(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS idx_daily_mix_tracks_mix_id ON daily_mix_tracks (mix_id)")

                // Migrate existing JSON data into join table (idempotent — skips if already migrated)
                val cursor = database.query("SELECT id, track_ids_json FROM daily_mix")
                cursor.use { c ->
                    while (c.moveToNext()) {
                        val mixId = c.getLong(0)
                        val json = c.getString(1)
                        if (json != null && json.startsWith("[")) {
                            // Check if tracks for this mix already migrated
                            val existing = database.query(
                                "SELECT COUNT(*) FROM daily_mix_tracks WHERE mix_id = ?",
                                arrayOf(mixId),
                            )
                            val alreadyMigrated = existing.use { it.moveToFirst() && it.getInt(0) > 0 }
                            if (!alreadyMigrated) {
                                try {
                                    val cleaned = json.trim().removeSurrounding("[", "]")
                                    val ids = cleaned.split(",").map {
                                        it.trim().removeSurrounding("\"")
                                    }.filter { it.isNotEmpty() }
                                    ids.forEachIndexed { index, trackId ->
                                        database.execSQL(
                                            "INSERT INTO daily_mix_tracks (mix_id, track_id, position) VALUES (?, ?, ?)",
                                            arrayOf(mixId, trackId, index),
                                        )
                                    }
                                } catch (_: Exception) { /* skip corrupted JSON */ }
                            }
                        }
                    }
                }
                // Drop track_ids_json from daily_mix (safe across all API levels via table recreation)
                database.execSQL(
                    """
                    CREATE TABLE daily_mix_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        date TEXT NOT NULL,
                        genre TEXT NOT NULL,
                        created_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "INSERT INTO daily_mix_new (id, date, genre, created_at) SELECT id, date, genre, created_at FROM daily_mix",
                )
                database.execSQL("DROP TABLE daily_mix")
                database.execSQL("ALTER TABLE daily_mix_new RENAME TO daily_mix")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_daily_mix_date_genre ON daily_mix (date, genre)",
                )
            }
        }
        val ALL_MIGRATIONS_29 = ALL_MIGRATIONS_28 + MIGRATION_28_29

        // Migration 29→30: queue_state table for playback state (replaces SharedPreferences)
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS queue_state (
                        id INTEGER PRIMARY KEY NOT NULL DEFAULT 1,
                        current_index INTEGER NOT NULL DEFAULT 0,
                        position_ms INTEGER NOT NULL DEFAULT 0,
                        is_casting INTEGER NOT NULL DEFAULT 0,
                        cast_device_name TEXT,
                        updated_at INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_30 = ALL_MIGRATIONS_29 + MIGRATION_29_30
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE albums ADD COLUMN user_rating INTEGER DEFAULT NULL")
            }
        }
        val ALL_MIGRATIONS_31 = ALL_MIGRATIONS_30 + MIGRATION_30_31

        // Migration 31→32: explicit is_download flag on cache queue items so a
        // download request can't silently degrade to auto-cache
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE cache_queue_items ADD COLUMN is_download INTEGER NOT NULL DEFAULT 0")
                // Historical backfill (do NOT repeat in future migrations): at the
                // time, priority 1 was assumed to mean user Download. ADR-0022 also
                // uses pri 1 for play-queue remainder — runtime now passes
                // isDownload=false for that path (ADR-0117 2026-10-19 amendment).
                // Existing rows already backfilled stay pinned; leave as-is.
                database.execSQL("UPDATE cache_queue_items SET is_download = 1 WHERE priority = 1")
            }
        }
        val ALL_MIGRATIONS_32 = ALL_MIGRATIONS_31 + MIGRATION_31_32

        // Migration 32→33: drop dead pending_scrobbles table
        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("DROP TABLE IF EXISTS pending_scrobbles")
            }
        }
        val ALL_MIGRATIONS_33 = ALL_MIGRATIONS_32 + MIGRATION_32_33

        // Migration 33→34: add last_synced_at to playlists for per-playlist sync badge
        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE playlists ADD COLUMN last_synced_at INTEGER DEFAULT NULL")
            }
        }
        val ALL_MIGRATIONS_34 = ALL_MIGRATIONS_33 + MIGRATION_33_34

        // Migration 34→35: add sleep_timer_end_ms to playback_state for sleep timer persistence
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE playback_state ADD COLUMN sleepTimerEndMs INTEGER NOT NULL DEFAULT 0")
            }
        }
        val ALL_MIGRATIONS_35 = ALL_MIGRATIONS_34 + MIGRATION_34_35

        // Migration 35→36: add track_waveforms table for waveform scrubber
        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS track_waveforms (
                        track_id TEXT PRIMARY KEY NOT NULL,
                        bars_json TEXT NOT NULL,
                        cached_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_36 = ALL_MIGRATIONS_35 + MIGRATION_35_36

        // Migration 36→37: add artist_id index on tracks for getOfflineArtists() JOIN
        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_artist_id ON tracks (artist_id)")
            }
        }
        val ALL_MIGRATIONS_37 = ALL_MIGRATIONS_36 + MIGRATION_36_37

        // Migration 37→38: MusicBrainz public ratings + MBID cache
        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN public_rating REAL DEFAULT NULL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN public_rating_votes INTEGER DEFAULT NULL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN musicbrainz_id TEXT DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_albums ADD COLUMN public_rating REAL DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_albums ADD COLUMN public_rating_votes INTEGER DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_albums ADD COLUMN musicbrainz_id TEXT DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN public_rating REAL DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN public_rating_votes INTEGER DEFAULT NULL")
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN musicbrainz_id TEXT DEFAULT NULL")
            }
        }
        val ALL_MIGRATIONS_38 = ALL_MIGRATIONS_37 + MIGRATION_37_38

        // Migration 38→39: similar artists (last.fm) as JSON on cached_artists
        val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN similar_artists_json TEXT DEFAULT NULL")
            }
        }
        val ALL_MIGRATIONS_39 = ALL_MIGRATIONS_38 + MIGRATION_38_39

        // Migration 39→40: persist the dual-queue context/priority split so a
        // Cast disconnect/reconnect restores the structure instead of absorbing
        // priority tracks into the context section. -1 = legacy (all context).
        val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE queue_state ADD COLUMN context_size INTEGER NOT NULL DEFAULT -1")
            }
        }
        val ALL_MIGRATIONS_40 = ALL_MIGRATIONS_39 + MIGRATION_39_40

        // Migration 40→41: local dislike flag (thumbs down). Like == starred_at
        // (already persisted); dislike is local-only and mutually exclusive.
        val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN is_disliked INTEGER NOT NULL DEFAULT 0")
            }
        }
        val ALL_MIGRATIONS_41 = ALL_MIGRATIONS_40 + MIGRATION_40_41

        // Migration 41→42: single-row Daily Mix genre selection settings.
        val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `daily_mix_settings` (`id` INTEGER NOT NULL, `genre_names_json` TEXT NOT NULL, `is_custom` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }
        val ALL_MIGRATIONS_42 = ALL_MIGRATIONS_41 + MIGRATION_41_42

        // Migration 42→43: entity-level favorites.
        // - radio_favorites: local-only bookmarked internet radio stations.
        // - is_disliked on albums/artists: local thumbs-down, mutually exclusive
        //   with like (= starred_at), mirroring the track-level v41 semantics.
        // - albums.artist: display name carried by the favorites ledger.
        val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS radio_favorites (
                        station_id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        stream_url TEXT NOT NULL,
                        home_page_url TEXT,
                        bookmarked_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                database.execSQL("ALTER TABLE albums ADD COLUMN artist TEXT")
                database.execSQL("ALTER TABLE albums ADD COLUMN is_disliked INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE artists ADD COLUMN is_disliked INTEGER NOT NULL DEFAULT 0")
            }
        }
        val ALL_MIGRATIONS_43 = ALL_MIGRATIONS_42 + MIGRATION_42_43

        // Migration 43→44: local-first intent markers (pending_unstar_at).
        // Set when the user unstars/dislikes while offline; the star mirror
        // skips re-starring these rows and pushes the unstar to the server.
        val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN pending_unstar_at INTEGER")
                database.execSQL("ALTER TABLE albums ADD COLUMN pending_unstar_at INTEGER")
                database.execSQL("ALTER TABLE artists ADD COLUMN pending_unstar_at INTEGER")
            }
        }
        val ALL_MIGRATIONS_44 = ALL_MIGRATIONS_43 + MIGRATION_43_44

        // Migration 44→45 (local-first hardening):
        // 1. UNIQUE index on cache_queue_items.track_id — makes enqueue atomic.
        //    Pre-existing duplicates (the bug this fixes) are deduped first.
        // 2. Hot-path indexes for Favorites / Recently Played / genre mixes /
        //    ratings and cached-metadata joins.
        //
        // NOTE: the CREATE UNIQUE INDEX is a silent NO-OP on real devices — the
        // v44 schema already had a non-unique index with the same auto-generated
        // name (index_cache_queue_items_track_id from Index(value=["track_id"])),
        // so IF NOT EXISTS skipped it. MIGRATION_45_46 repairs the index.
        val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "DELETE FROM cache_queue_items WHERE id NOT IN " +
                        "(SELECT MAX(id) FROM cache_queue_items GROUP BY track_id)",
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_cache_queue_items_track_id` " +
                        "ON `cache_queue_items` (`track_id`)",
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_starred_at` ON `tracks` (`starred_at`)")
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracks_last_played_at` ON `tracks` (`last_played_at`)",
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_genre` ON `tracks` (`genre`)")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_user_rating` ON `tracks` (`user_rating`)")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_is_disliked` ON `tracks` (`is_disliked`)")
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cached_albums_artist_id` ON `cached_albums` (`artist_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cached_albums_artist` ON `cached_albums` (`artist`)",
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_albums_name` ON `cached_albums` (`name`)")
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cached_album_tracks_artist_id` ON `cached_album_tracks` (`artist_id`)",
                )
            }
        }
        val ALL_MIGRATIONS_45 = ALL_MIGRATIONS_44 + MIGRATION_44_45

        // Migration 45→46 (hotfix): 44→45's CREATE UNIQUE INDEX IF NOT EXISTS was
        // a silent no-op for existing databases — the v44 schema already had a
        // NON-unique index under the same auto-generated name, so devices that
        // migrated to 45 kept the non-unique index and Room's schema validation
        // crashed on every open ("Migration didn't properly handle:
        // cache_queue_items"). Drop the stale non-unique index and recreate it
        // as UNIQUE (dedupe first for safety on any device that skipped 44→45).
        val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "DELETE FROM cache_queue_items WHERE id NOT IN " +
                        "(SELECT MAX(id) FROM cache_queue_items GROUP BY track_id)",
                )
                database.execSQL("DROP INDEX IF EXISTS `index_cache_queue_items_track_id`")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_cache_queue_items_track_id` " +
                        "ON `cache_queue_items` (`track_id`)",
                )
            }
        }
        val ALL_MIGRATIONS_46 = ALL_MIGRATIONS_45 + MIGRATION_45_46

        // Migration 46→47: Custom Daily Mixes.
        // - `custom_mixes` recipe table + `custom_mix_cache_tracks` ownership +
        //   `custom_mix_state` seed marker.
        // - `daily_mix` rekeyed from genre to mix_id (unique per date+mix).
        //   Existing generated rows are transient (today/yesterday) and are
        //   dropped; Home lazy generation rebuilds them on next open.
        // - Legacy `daily_mix_settings` selection is mapped to one mix per
        //   selected genre (is_default = !isCustom) so user picks survive.
        val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `custom_mixes` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`source_kind` TEXT NOT NULL, " +
                        "`genres_json` TEXT NOT NULL, " +
                        "`decades_json` TEXT NOT NULL, " +
                        "`auto_cache` INTEGER NOT NULL, " +
                        "`is_default` INTEGER NOT NULL, " +
                        "`created_at` INTEGER NOT NULL)",
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `custom_mix_cache_tracks` (" +
                        "`custom_mix_id` INTEGER NOT NULL, " +
                        "`track_id` TEXT NOT NULL, " +
                        "`cached_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`custom_mix_id`, `track_id`), " +
                        "FOREIGN KEY(`custom_mix_id`) REFERENCES `custom_mixes`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_custom_mix_cache_tracks_track_id` " +
                        "ON `custom_mix_cache_tracks` (`track_id`)",
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `custom_mix_state` (" +
                        "`id` INTEGER NOT NULL, " +
                        "`seeded_at` INTEGER, " +
                        "PRIMARY KEY(`id`))",
                )

                // Map the legacy selection to mixes before dropping the table.
                database.query(
                    "SELECT genre_names_json, is_custom FROM daily_mix_settings WHERE id = 1",
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val names = cursor.getString(0)
                            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }.take(20)
                        val isCustom = cursor.getInt(1) == 1
                        val now = System.currentTimeMillis()
                        names.forEach { name ->
                            database.execSQL(
                                "INSERT INTO custom_mixes " +
                                    "(name, source_kind, genres_json, decades_json, " +
                                    "auto_cache, is_default, created_at) " +
                                    "VALUES (?, 'genres', ?, '', 0, ?, ?)",
                                arrayOf("$name Mix", name, if (isCustom) 0 else 1, now),
                            )
                        }
                        if (names.isNotEmpty()) {
                            database.execSQL(
                                "INSERT OR REPLACE INTO custom_mix_state (id, seeded_at) VALUES (1, ?)",
                                arrayOf(now),
                            )
                        }
                    }
                }

                // Rebuild daily_mix keyed by mix_id (old generated rows dropped).
                database.execSQL("DROP TABLE IF EXISTS `daily_mix_tracks`")
                database.execSQL("DROP TABLE IF EXISTS `daily_mix`")
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `daily_mix` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`date` TEXT NOT NULL, " +
                        "`mix_id` INTEGER NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`mix_id`) REFERENCES `custom_mixes`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `idx_daily_mix_date_mix_id` " +
                        "ON `daily_mix` (`date`, `mix_id`)",
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `daily_mix_tracks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`mix_id` INTEGER NOT NULL, " +
                        "`track_id` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`mix_id`) REFERENCES `daily_mix`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_daily_mix_tracks_mix_id` ON `daily_mix_tracks` (`mix_id`)",
                )
                database.execSQL("DROP TABLE IF EXISTS `daily_mix_settings`")
            }
        }
        val ALL_MIGRATIONS_47 = ALL_MIGRATIONS_46 + MIGRATION_46_47

        // Migration 47→48: composite Custom Daily Mix filters + searchable
        // artists. Adds an explicit artist-id list and a dynamic "all favorite
        // artists" flag. Legacy favoriteArtists mixes keep their dynamic
        // behavior via the backfill.
        val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE custom_mixes ADD COLUMN artists_json TEXT NOT NULL DEFAULT ''")
                database.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN include_favorite_artists INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "UPDATE custom_mixes SET include_favorite_artists = 1 WHERE source_kind = 'favoriteArtists'",
                )
            }
        }
        val ALL_MIGRATIONS_48 = ALL_MIGRATIONS_47 + MIGRATION_47_48

        // Migration 48→49: per-row queue origin (industry dual-queue).
        val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE queue_items ADD COLUMN is_priority INTEGER NOT NULL DEFAULT 0",
                )
                // Legacy leading-context layout: mark trailing rows as priority when
                // context_size is a valid split. -1 / missing → leave all context.
                database.execSQL(
                    """
                    UPDATE queue_items
                    SET is_priority = 1
                    WHERE EXISTS (
                        SELECT 1 FROM queue_state
                        WHERE id = 1 AND context_size >= 0
                    )
                    AND position >= (
                        SELECT context_size FROM queue_state WHERE id = 1
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_49 = ALL_MIGRATIONS_48 + MIGRATION_48_49

        // Migration 49→50: monotonic queue entry id (Cast itemId / Compose key).
        val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE queue_items ADD COLUMN entry_id INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "UPDATE queue_items SET entry_id = position + 1 WHERE entry_id = 0",
                )
                database.execSQL(
                    "ALTER TABLE queue_state ADD COLUMN next_entry_id INTEGER NOT NULL DEFAULT 1",
                )
                database.execSQL(
                    """
                    UPDATE queue_state
                    SET next_entry_id = COALESCE(
                        (SELECT MAX(entry_id) + 1 FROM queue_items),
                        1
                    )
                    WHERE id = 1
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_50 = ALL_MIGRATIONS_49 + MIGRATION_49_50

        // Migration 50→51: per-mix cross-mix fill flag (default off = shrink).
        val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN allow_cross_mix_fill INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
        val ALL_MIGRATIONS_51 = ALL_MIGRATIONS_50 + MIGRATION_50_51

        // Migration 51→52: indexes for Daily Mix parent-dislike lookups.
        val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_albums_is_disliked` ON `albums` (`is_disliked`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_artists_is_disliked` ON `artists` (`is_disliked`)",
                )
            }
        }
        val ALL_MIGRATIONS_52 = ALL_MIGRATIONS_51 + MIGRATION_51_52

        // Migration 52→53: listen_events + backfill from tracks.play_count (ADR-0046).
        val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `listen_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `track_id` TEXT NOT NULL,
                        `listened_at` INTEGER NOT NULL,
                        `listened_seconds` INTEGER NOT NULL,
                        `artist_id` TEXT,
                        `artist_name` TEXT,
                        `album_id` TEXT,
                        `album_name` TEXT,
                        `genre` TEXT,
                        `track_title` TEXT
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_listened_at` ON `listen_events` (`listened_at`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_track_id` ON `listen_events` (`track_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_artist_id` ON `listen_events` (`artist_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_album_id` ON `listen_events` (`album_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_genre` ON `listen_events` (`genre`)",
                )
                // Expand play_count into N rows so All-time / tops are non-empty post-upgrade.
                database.execSQL(
                    """
                    INSERT INTO listen_events (
                        track_id, listened_at, listened_seconds,
                        artist_id, artist_name, album_id, album_name, genre, track_title
                    )
                    WITH RECURSIVE expand AS (
                        SELECT
                            id AS track_id,
                            play_count AS n,
                            COALESCE(last_played_at, 0) AS listened_at,
                            COALESCE(duration_seconds, 180) AS listened_seconds,
                            artist_id,
                            artist AS artist_name,
                            album_id,
                            genre,
                            title AS track_title
                        FROM tracks
                        WHERE play_count > 0
                        UNION ALL
                        SELECT
                            track_id, n - 1, listened_at, listened_seconds,
                            artist_id, artist_name, album_id, genre, track_title
                        FROM expand
                        WHERE n > 1
                    )
                    SELECT
                        track_id, listened_at, listened_seconds,
                        artist_id, artist_name, album_id, NULL, genre, track_title
                    FROM expand
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_53 = ALL_MIGRATIONS_52 + MIGRATION_52_53

        // Migration 53→54: is_backfill — mark all existing as synthetic (ADR-0047).
        val MIGRATION_53_54 = object : Migration(53, 54) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE listen_events ADD COLUMN is_backfill INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL("UPDATE listen_events SET is_backfill = 1")
            }
        }
        val ALL_MIGRATIONS_54 = ALL_MIGRATIONS_53 + MIGRATION_53_54

        // Migration 54→55: disliked_at on tracks/albums/artists for Favorites
        // Disliked segment (newest-first, mirrors starred_at).
        val MIGRATION_54_55 = object : Migration(54, 55) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN disliked_at INTEGER")
                database.execSQL("ALTER TABLE albums ADD COLUMN disliked_at INTEGER")
                database.execSQL("ALTER TABLE artists ADD COLUMN disliked_at INTEGER")
                // Backfill existing dislikes so they appear on the Disliked list.
                database.execSQL(
                    "UPDATE tracks SET disliked_at = CAST(strftime('%s','now') AS INTEGER) * 1000 WHERE is_disliked = 1",
                )
                database.execSQL(
                    "UPDATE albums SET disliked_at = CAST(strftime('%s','now') AS INTEGER) * 1000 WHERE is_disliked = 1",
                )
                database.execSQL(
                    "UPDATE artists SET disliked_at = CAST(strftime('%s','now') AS INTEGER) * 1000 WHERE is_disliked = 1",
                )
            }
        }
        val ALL_MIGRATIONS_55 = ALL_MIGRATIONS_54 + MIGRATION_54_55

        // Migration 55→56: persist Continuous Play Autoplay stamps (ADR-0053).
        val MIGRATION_55_56 = object : Migration(55, 56) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE queue_items ADD COLUMN is_autoplay INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
        val ALL_MIGRATIONS_56 = ALL_MIGRATIONS_55 + MIGRATION_55_56

        // Migration 56→57: merge playback_state into queue_state (ADR-0074 PR #3).
        val MIGRATION_56_57 = object : Migration(56, 57) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE queue_state ADD COLUMN sleep_timer_end_ms INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "ALTER TABLE queue_state ADD COLUMN is_playing INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "ALTER TABLE queue_state ADD COLUMN repeat_mode INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "ALTER TABLE queue_state ADD COLUMN shuffle_enabled INTEGER NOT NULL DEFAULT 0",
                )
                // Ensure a queue_state row exists before copy (fresh installs may lack it).
                database.execSQL(
                    """
                    INSERT OR IGNORE INTO queue_state (
                        id, current_index, position_ms, is_casting, cast_device_name,
                        context_size, next_entry_id, sleep_timer_end_ms, is_playing,
                        repeat_mode, shuffle_enabled, updated_at
                    ) VALUES (1, 0, 0, 0, NULL, -1, 1, 0, 0, 0, 0, 0)
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    UPDATE queue_state SET
                        sleep_timer_end_ms = COALESCE(
                            (SELECT sleepTimerEndMs FROM playback_state WHERE id = 1),
                            sleep_timer_end_ms
                        ),
                        is_playing = COALESCE(
                            (SELECT isPlaying FROM playback_state WHERE id = 1),
                            is_playing
                        ),
                        repeat_mode = COALESCE(
                            (SELECT repeatMode FROM playback_state WHERE id = 1),
                            repeat_mode
                        ),
                        shuffle_enabled = COALESCE(
                            (SELECT shuffleEnabled FROM playback_state WHERE id = 1),
                            shuffle_enabled
                        )
                    WHERE id = 1 AND EXISTS (SELECT 1 FROM playback_state WHERE id = 1)
                    """.trimIndent(),
                )
                database.execSQL("DROP TABLE IF EXISTS playback_state")
            }
        }
        val ALL_MIGRATIONS_57 = ALL_MIGRATIONS_56 + MIGRATION_56_57

        // Migration 57→58: multi-field search — tracks.album + artist name index.
        val MIGRATION_57_58 = object : Migration(57, 58) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN album TEXT")
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracks_album` ON `tracks` (`album`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cached_artists_name` ON `cached_artists` (`name`)",
                )
                // Backfill album display name from cached_albums when album_id known.
                database.execSQL(
                    """
                    UPDATE tracks SET album = (
                        SELECT ca.name FROM cached_albums ca WHERE ca.id = tracks.album_id
                    ) WHERE album IS NULL AND album_id IS NOT NULL
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_58 = ALL_MIGRATIONS_57 + MIGRATION_57_58

        // Migration 58→59: FTS search index + enrichment columns (ADR 0080).
        val MIGRATION_58_59 = object : Migration(58, 59) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN biography TEXT")
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN search_aliases TEXT")
                database.execSQL("ALTER TABLE cached_albums ADD COLUMN notes TEXT")
                database.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `search_fts`
                    USING FTS4(`entity_type`, `entity_id`, `body`, tokenize=unicode61)
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_59 = ALL_MIGRATIONS_58 + MIGRATION_58_59

        // Migration 59→60: artist search_tags for Last.fm / multi-tag FTS (Phase-3).
        val MIGRATION_59_60 = object : Migration(59, 60) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE cached_artists ADD COLUMN search_tags TEXT")
            }
        }
        val ALL_MIGRATIONS_60 = ALL_MIGRATIONS_59 + MIGRATION_59_60

        // Migration 60→61: FTS4 → FTS5 + bm25 (ADR 0084). Index rebuilt after sync.
        val MIGRATION_60_61 = object : Migration(60, 61) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(SearchFtsSchema.DROP)
                try {
                    database.execSQL(SearchFtsSchema.CREATE_FTS5)
                } catch (_: Exception) {
                    // No FTS5 on this SQLite — LIKE fallback until device supports it.
                }
            }
        }
        val ALL_MIGRATIONS_61 = ALL_MIGRATIONS_60 + MIGRATION_60_61

        // Migration 61→62: local fixed covers for custom mixes + playlists (ADR 0115).
        val MIGRATION_61_62 = object : Migration(61, 62) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE custom_mixes ADD COLUMN fixed_cover_kind TEXT")
                database.execSQL("ALTER TABLE custom_mixes ADD COLUMN fixed_cover_value TEXT")
                database.execSQL("ALTER TABLE playlists ADD COLUMN fixed_cover_kind TEXT")
                database.execSQL("ALTER TABLE playlists ADD COLUMN fixed_cover_value TEXT")
            }
        }
        val ALL_MIGRATIONS_62 = ALL_MIGRATIONS_61 + MIGRATION_61_62

        // Migration 62→63: repair null listen_events.album_name from tracks (ADR-0128).
        val MIGRATION_62_63 = object : Migration(62, 63) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    UPDATE listen_events
                    SET album_name = (
                        SELECT album FROM tracks WHERE tracks.id = listen_events.track_id
                    )
                    WHERE album_name IS NULL
                      AND EXISTS (
                        SELECT 1 FROM tracks
                        WHERE tracks.id = listen_events.track_id
                          AND tracks.album IS NOT NULL
                          AND tracks.album != ''
                      )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_63 = ALL_MIGRATIONS_62 + MIGRATION_62_63

        /** ADR-0129: local Desired wishlist table. */
        val MIGRATION_63_64 = object : Migration(63, 64) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `desired_items` (
                        `id` TEXT NOT NULL,
                        `identity_key` TEXT NOT NULL,
                        `entity_type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist_name` TEXT,
                        `album_name` TEXT,
                        `musicbrainz_id` TEXT,
                        `deezer_id` TEXT,
                        `source` TEXT NOT NULL,
                        `desired_at` INTEGER NOT NULL,
                        `matched_local_id` TEXT,
                        `note` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_desired_items_identity_key` ON `desired_items` (`identity_key`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_desired_items_entity_type_desired_at` ON `desired_items` (`entity_type`, `desired_at`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_desired_items_musicbrainz_id` ON `desired_items` (`musicbrainz_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_desired_items_deezer_id` ON `desired_items` (`deezer_id`)",
                )
            }
        }
        val ALL_MIGRATIONS_64 = ALL_MIGRATIONS_63 + MIGRATION_63_64

        /** ADR-0135: LATE band flag for session_end Add to Queue. */
        val MIGRATION_64_65 = object : Migration(64, 65) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE queue_items ADD COLUMN is_late INTEGER NOT NULL DEFAULT 0",
                )
            }
        }
        val ALL_MIGRATIONS_65 = ALL_MIGRATIONS_64 + MIGRATION_64_65

        /** ADR-0139: durable failed-album skip queue for uncapped track drain. */
        val MIGRATION_65_66 = object : Migration(65, 66) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_skip_albums` (
                        `album_id` TEXT NOT NULL,
                        `failed_at` INTEGER NOT NULL,
                        `reason` TEXT NOT NULL,
                        PRIMARY KEY(`album_id`)
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_66 = ALL_MIGRATIONS_65 + MIGRATION_65_66

        /** ADR-0139 hardening: skip-queue fail_count for eviction. */
        val MIGRATION_66_67 = object : Migration(66, 67) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE sync_skip_albums ADD COLUMN fail_count INTEGER NOT NULL DEFAULT 1",
                )
            }
        }
        val ALL_MIGRATIONS_67 = ALL_MIGRATIONS_66 + MIGRATION_66_67

        /** ADR-0144: Desired wishlist enrichment (image, description, extra_json). */
        val MIGRATION_67_68 = object : Migration(67, 68) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE desired_items ADD COLUMN image_url TEXT")
                database.execSQL("ALTER TABLE desired_items ADD COLUMN description TEXT")
                database.execSQL("ALTER TABLE desired_items ADD COLUMN extra_json TEXT")
            }
        }
        val ALL_MIGRATIONS_68 = ALL_MIGRATIONS_67 + MIGRATION_67_68

        /**
         * DM-16: sticky Daily Mix versions.
         * - `daily_mix.version` / `status` (`building`|`ready`|`superseded`)
         * - unique `(mix_id, version)`; date index no longer unique
         * - `custom_mixes.active_daily_mix_id` / `pending_daily_mix_id` pointers
         */
        val MIGRATION_68_69 = object : Migration(68, 69) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN active_daily_mix_id INTEGER",
                )
                database.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN pending_daily_mix_id INTEGER",
                )
                database.execSQL(
                    "ALTER TABLE daily_mix ADD COLUMN version INTEGER NOT NULL DEFAULT 1",
                )
                database.execSQL(
                    "ALTER TABLE daily_mix ADD COLUMN status TEXT NOT NULL DEFAULT 'ready'",
                )
                // Assign increasing versions per mix by date/created_at/id.
                database.execSQL(
                    """
                    UPDATE daily_mix
                    SET version = (
                      SELECT COUNT(*) FROM daily_mix d2
                      WHERE d2.mix_id = daily_mix.mix_id
                        AND (
                          d2.date < daily_mix.date
                          OR (d2.date = daily_mix.date AND d2.created_at < daily_mix.created_at)
                          OR (d2.date = daily_mix.date AND d2.created_at = daily_mix.created_at AND d2.id <= daily_mix.id)
                        )
                    )
                    """.trimIndent(),
                )
                // Point each recipe at its newest row (highest version).
                database.execSQL(
                    """
                    UPDATE custom_mixes
                    SET active_daily_mix_id = (
                      SELECT d.id FROM daily_mix d
                      WHERE d.mix_id = custom_mixes.id
                      ORDER BY d.version DESC
                      LIMIT 1
                    )
                    """.trimIndent(),
                )
                // Non-active rows become superseded.
                database.execSQL(
                    """
                    UPDATE daily_mix
                    SET status = 'superseded'
                    WHERE id NOT IN (
                      SELECT active_daily_mix_id FROM custom_mixes
                      WHERE active_daily_mix_id IS NOT NULL
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    UPDATE daily_mix
                    SET status = 'ready'
                    WHERE id IN (
                      SELECT active_daily_mix_id FROM custom_mixes
                      WHERE active_daily_mix_id IS NOT NULL
                    )
                    """.trimIndent(),
                )
                database.execSQL("DROP INDEX IF EXISTS idx_daily_mix_date_mix_id")
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_daily_mix_date_mix_id ON daily_mix(date, mix_id)",
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_daily_mix_mix_version ON daily_mix(mix_id, version)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_daily_mix_mix_status ON daily_mix(mix_id, status)",
                )
            }
        }
        val ALL_MIGRATIONS_69 = ALL_MIGRATIONS_68 + MIGRATION_68_69

        /**
         * ADR 0151: retained personal cover library + per-genre fixed covers.
         */
        val MIGRATION_69_70 = object : Migration(69, 70) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_cover_images` (
                      `id` TEXT NOT NULL,
                      `relative_path` TEXT NOT NULL,
                      `created_at_ms` INTEGER NOT NULL,
                      `last_used_at_ms` INTEGER NOT NULL,
                      PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_cover_images_created_at_ms` " +
                        "ON `user_cover_images` (`created_at_ms`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `genre_covers` (
                      `genre_name` TEXT NOT NULL,
                      `fixed_cover_kind` TEXT,
                      `fixed_cover_value` TEXT,
                      `updated_at_ms` INTEGER NOT NULL,
                      PRIMARY KEY(`genre_name`)
                    )
                    """.trimIndent(),
                )
            }
        }
        val ALL_MIGRATIONS_70 = ALL_MIGRATIONS_69 + MIGRATION_69_70

        /** Cover-reactive backdrop seed cache (process-death persistence). */
        val MIGRATION_70_71 = object : Migration(70, 71) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `art_palette_cache` (
                      `server_scope` TEXT NOT NULL,
                      `art_key` TEXT NOT NULL,
                      `source_version` TEXT NOT NULL,
                      `algorithm_version` INTEGER NOT NULL,
                      `argb` INTEGER,
                      `updated_at` INTEGER NOT NULL,
                      PRIMARY KEY(`server_scope`, `art_key`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_art_palette_cache_updated_at` " +
                        "ON `art_palette_cache` (`updated_at`)",
                )
            }
        }
        val ALL_MIGRATIONS_71 = ALL_MIGRATIONS_70 + MIGRATION_70_71

        /**
         * ADR-0166: listen_events server outbox columns. Grandfather existing
         * rows as synced so pre-feature history is not blindly re-pushed.
         */
        val MIGRATION_71_72 = object : Migration(71, 72) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE listen_events ADD COLUMN server_synced_at INTEGER",
                )
                database.execSQL(
                    "ALTER TABLE listen_events ADD COLUMN sync_attempts INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    "UPDATE listen_events SET server_synced_at = listened_at " +
                        "WHERE server_synced_at IS NULL",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_listen_events_server_synced_at` " +
                        "ON `listen_events` (`server_synced_at`)",
                )
            }
        }
        val ALL_MIGRATIONS_72 = ALL_MIGRATIONS_71 + MIGRATION_71_72

        /**
         * ADR-0171: external playlist import unresolved rows (local-only pending).
         */
        val MIGRATION_72_73 = object : Migration(72, 73) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_pending_entries` (
                      `id` TEXT NOT NULL,
                      `playlist_id` TEXT NOT NULL,
                      `position` INTEGER NOT NULL,
                      `title` TEXT NOT NULL,
                      `artist_name` TEXT,
                      `album_name` TEXT,
                      `duration_ms` INTEGER,
                      `isrc` TEXT,
                      `external_source` TEXT,
                      `external_id` TEXT,
                      `mbid` TEXT,
                      `identity_key` TEXT NOT NULL,
                      `created_at` INTEGER NOT NULL,
                      `matched_local_id` TEXT,
                      PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_playlist_pending_playlist_id` " +
                        "ON `playlist_pending_entries` (`playlist_id`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_playlist_pending_identity` " +
                        "ON `playlist_pending_entries` (`identity_key`)",
                )
            }
        }
        val ALL_MIGRATIONS_73 = ALL_MIGRATIONS_72 + MIGRATION_72_73

        /**
         * Custom Daily Mix Home shelf order: sort_order backfilled from id so
         * existing installs keep the previous ORDER BY id ASC order.
         */
        val MIGRATION_73_74 = object : Migration(73, 74) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL("UPDATE custom_mixes SET sort_order = id")
            }
        }
        val ALL_MIGRATIONS_74 = ALL_MIGRATIONS_73 + MIGRATION_73_74

        /** OpenSubsonic ReplayGain columns on tracks. */
        val MIGRATION_74_75 = object : Migration(74, 75) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_track_gain REAL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_album_gain REAL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_track_peak REAL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_album_peak REAL")
            }
        }
        val ALL_MIGRATIONS_75 = ALL_MIGRATIONS_74 + MIGRATION_74_75

        /** Optional on-device LUFS fill columns (untagged local files only). */
        val MIGRATION_75_76 = object : Migration(75, 76) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_local_gain REAL")
                database.execSQL("ALTER TABLE tracks ADD COLUMN rg_local_peak REAL")
            }
        }
        val ALL_MIGRATIONS_76 = ALL_MIGRATIONS_75 + MIGRATION_75_76

        /** ADR-0197: download quality level, detected codec and in-flight requested level. */
        val MIGRATION_76_77 = object : Migration(76, 77) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tracks ADD COLUMN download_quality TEXT")
                database.execSQL("ALTER TABLE tracks ADD COLUMN cached_format TEXT")
                database.execSQL("ALTER TABLE cache_queue_items ADD COLUMN requested_quality TEXT")
            }
        }
        val ALL_MIGRATIONS_77 = ALL_MIGRATIONS_76 + MIGRATION_76_77

        /**
         * Fresh installs + repair: create FTS5 (not a Room entity).
         * try/catch — devices without FTS5 fall back to LIKE search.
         */
        val FTS5_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                ensureFts5(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                ensureFts5(db)
            }

            private fun ensureFts5(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL(SearchFtsSchema.CREATE_FTS5)
                } catch (_: Exception) {
                    // Framework SQLite without FTS5 — LocalSearch LIKE fallback.
                }
            }
        }
    }
}
