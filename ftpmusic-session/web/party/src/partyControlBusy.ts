/** Mutation scopes for SPA hang-free busy: queue must not freeze transport. */
export type MutationScope = 'queue' | 'transport'

export type BusyFlag = 'queueBusy' | 'transportBusy'

/** Play/skip/volume stay live unless a transport mutation is in flight or the node is offline. */
export function transportControlsEnabled(
  transportBusy: boolean,
  nodeOffline: boolean,
): boolean {
  return !transportBusy && !nodeOffline
}

/** Maps withMutation scope to which busy flag it owns. */
export function busySetterForScope(scope: MutationScope): BusyFlag {
  return scope === 'transport' ? 'transportBusy' : 'queueBusy'
}
