const ADJECTIVES = [
  'Amber',
  'Brave',
  'Calm',
  'Cosmic',
  'Bright',
  'Gentle',
  'Lucky',
  'Quiet',
  'Rapid',
  'Silver',
  'Sunny',
  'Swift',
  'Velvet',
  'Vivid',
  'Wild',
] as const

const NOUNS = [
  'Fox',
  'River',
  'Owl',
  'Cedar',
  'Falcon',
  'Harbor',
  'Lotus',
  'Maple',
  'Nova',
  'Orbit',
  'Pine',
  'Sparrow',
  'Tide',
  'Willow',
  'Zephyr',
] as const

function pickIndex(max: number): number {
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    const buf = new Uint32Array(1)
    crypto.getRandomValues(buf)
    return buf[0]! % max
  }
  return Math.floor(Math.random() * max)
}

/** Random guest label like "Swift Fox". */
export function randomGuestDisplayName(): string {
  const adj = ADJECTIVES[pickIndex(ADJECTIVES.length)]!
  const noun = NOUNS[pickIndex(NOUNS.length)]!
  return `${adj} ${noun}`
}

const storageKey = (joinCode: string) => `party.guestName.${joinCode}`

/** Stable suggestion per join code. Empty when there is no party link. */
export function suggestedGuestDisplayName(joinCode: string): string {
  const code = joinCode.trim()
  if (!code) return ''
  try {
    const existing = sessionStorage.getItem(storageKey(code))
    if (existing && existing.trim()) return existing.trim()
    const next = randomGuestDisplayName()
    sessionStorage.setItem(storageKey(code), next)
    return next
  } catch {
    return randomGuestDisplayName()
  }
}
