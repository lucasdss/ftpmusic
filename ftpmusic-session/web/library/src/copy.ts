export const copy = {
  uploadQueued: (filename: string) => `${filename}, queued for indexing`,
  published: (filename: string) => `Published as ${filename}`,
  unshared: 'Removed from the public library; your private copy stays',
  badFile: 'File name or type not allowed',
  unauthorized: 'Check username and password',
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
