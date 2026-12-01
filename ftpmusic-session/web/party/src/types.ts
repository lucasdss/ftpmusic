export type Role = 'host' | 'guest'

export type Band = 'CONTEXT' | 'PRIORITY' | 'LATE'

export type TransportState = 'playing' | 'paused' | 'stopped'

export type ListeningMode = 'host_speaker' | 'listen_along'

export interface Permissions {
  guestsCanControlPlayback: boolean
  guestsCanReorder: boolean
  guestsCanSkip: boolean
}

export interface Member {
  memberId: string
  username: string
  displayName: string
  role: Role
  joinedAt: string
}

export interface QueueEntry {
  entryId: string
  trackId: string
  title?: string
  artist?: string
  coverId?: string
  duration?: number
  queuedBy: string
  band?: Band
}

export interface Transport {
  state: TransportState
  trackId?: string
  entryId?: string
  positionMs?: number
  /** Host playback gain 0..1 when set via setVolume. */
  volume?: number
  updatedAt: string
}

export interface PlaybackNode {
  deviceId: string
  lastSeen: string
}

export interface SessionDocument {
  id: string
  joinCode: string
  hostUser: string
  revision: number
  listeningMode?: ListeningMode
  permissions: Permissions
  members: Member[]
  queue: QueueEntry[]
  transport: Transport
  playbackNode?: PlaybackNode
  pinRequired: boolean
  createdAt: string
  expiresAt: string
  lastActivityAt: string
}

export interface JoinResponse {
  session: SessionDocument
  memberToken: string
  memberId: string
  eventsUrl: string
}

export interface ResolveResponse {
  sessionId: string
  eventsUrl: string
  spaUrl: string
  pinRequired: boolean
}

export interface LibrarySong {
  id: string
  title: string
  artist: string
  album: string
  coverId: string
  duration: number
}

export interface LibraryAlbum {
  id: string
  name: string
  artist: string
  coverId: string
}

export interface LibraryArtist {
  id: string
  name: string
  coverId?: string
}

export interface LibrarySearchResult {
  artists: LibraryArtist[]
  albums: LibraryAlbum[]
  songs: LibrarySong[]
}

export interface LibraryAlbumDetail extends LibraryAlbum {
  tracks: LibrarySong[]
}

export interface LibraryArtistDetail {
  artist: LibraryArtist
  albums: LibraryAlbum[]
}

export type Tab = 'now' | 'queue' | 'search'
