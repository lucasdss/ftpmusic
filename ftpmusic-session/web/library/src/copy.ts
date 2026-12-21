export const copy = {
  uploadQueued: (filename: string) => `${filename}, queued for indexing`,
  published: (filename: string) => `Published as ${filename}`,
  unshared: 'Removed from the public library; your private copy stays',
  badFile: 'File name or type not allowed',
  badCode: 'That code did not work',
  sessionEnded: 'This session ended. Enter a new code from the app.',
  rateLimited: 'Too many tries. Wait a minute and try again.',
  crossDevice: 'Server could not link the file',
  tooLarge: 'File is too large',
  pipeline: 'Processing failed; nothing was stored',
  disabled: 'Uploads are turned off on this server',
  notProvisioned: 'Your private library is not set up yet',
  fallback: 'The server did not store the file',
  emptyShares: 'Nothing published yet',
  emptySessions: 'No connected sessions.',
  busy: 'Upload already in progress',
  signOutFailed: 'Could not sign out. Try again.',
  codeHint: 'XXXX-XXXX',
  pickFiles: 'Pick files or drop here',
  noAudio: 'No audio files in that selection',
  selectedCount: (n: number) => (n === 1 ? '1 file selected' : `${n} files selected`),
  uploadingOf: (index: number, count: number) => `Uploading ${index} of ${count}`,
  queueTrimmed: 'Only the first 200 audio files were queued',
  queueSummary: (ok: number, failed: number) => {
    if (failed === 0) {
      return ok === 1 ? '1 file queued for indexing' : `${ok} files queued for indexing`
    }
    if (ok === 0) {
      return failed === 1 ? '1 file failed' : `${failed} files failed`
    }
    return `${ok} queued, ${failed} failed`
  },
  sharePartial: (filename: string, err: string) => `${filename} stored; publish failed: ${err}`,
  cloudOff: 'Cloud import is turned off on this server',
  cloudConnectGoogle: 'Connect Google Drive',
  cloudConnectOneDrive: 'Connect OneDrive',
  cloudImport: 'Import this folder',
  cloudDisconnect: 'Disconnect',
  cloudUp: 'Back',
  cloudRoot: 'Drive',
  cloudEmpty: 'No folders here',
  cloudReconnect: 'Reconnect this cloud account',
  cloudNotConnected: 'Connect the cloud account first',
  cloudBadFolder: 'That folder cannot be imported',
  cloudCounts: (imported: number, skipped: number, failed: number) =>
    `${imported} imported, ${skipped} skipped, ${failed} failed`,
}

export function mapCloudMessage(status: number, error?: string): string {
  if (status === 501 || error === 'cloudDisabled') {
    return copy.cloudOff
  }
  if (status === 409 && error === 'cloudNotConnected') {
    return copy.cloudNotConnected
  }
  if (status === 409 && error === 'reconnectRequired') {
    return copy.cloudReconnect
  }
  if (status === 400 && error === 'invalidCloudFolder') {
    return copy.cloudBadFolder
  }
  return mapLibraryMessage(status, error)
}

export function mapLibraryMessage(status: number, error?: string): string {
  if (status <= 0) {
    return copy.fallback
  }
  if (status === 401) {
    return copy.sessionEnded
  }
  if (status === 400 && (error === 'invalidFilename' || error === 'unsupportedMediaType')) {
    return copy.badFile
  }
  if (status === 409) {
    return copy.crossDevice
  }
  if (status === 413) {
    return copy.tooLarge
  }
  if (status === 422) {
    return copy.pipeline
  }
  if (status === 429) {
    return copy.rateLimited
  }
  if (status === 501) {
    return copy.disabled
  }
  if (status === 503) {
    return copy.notProvisioned
  }
  return copy.fallback
}
