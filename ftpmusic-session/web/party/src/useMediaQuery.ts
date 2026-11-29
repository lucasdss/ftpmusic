import { useEffect, useState } from 'react'

/** Reactive matchMedia subscription (SSR-safe default false). */
export function useMediaQuery(query: string): boolean {
  const [matches, setMatches] = useState(() => {
    if (typeof window === 'undefined' || !window.matchMedia) return false
    return window.matchMedia(query).matches
  })

  useEffect(() => {
    if (typeof window === 'undefined' || !window.matchMedia) return
    const mql = window.matchMedia(query)
    const onChange = () => setMatches(mql.matches)
    onChange()
    mql.addEventListener('change', onChange)
    return () => mql.removeEventListener('change', onChange)
  }, [query])

  return matches
}

export const DESKTOP_MQ = '(min-width: 768px)'

/** Pane visibility rules for mobile tabs vs desktop two-pane. */
export function paneVisible(
  pane: 'now' | 'queue' | 'search',
  tab: 'now' | 'queue' | 'search',
  isDesktop: boolean,
): boolean {
  if (isDesktop) return true
  return tab === pane
}
