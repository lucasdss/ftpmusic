# Login / server setup — review and remediation

Status: implementing (login deep review plan)  
Scope: Android Compose first-run Connect + Settings Server / Advanced headers

## Verdict

Core Subsonic/Navidrome login (URL + user + password, token auth, EncryptedSharedPreferences) is sound for direct Navidrome. Reverse-proxy setups fail because custom headers are missing from probe, stream/cover/download/Coil, and first-run Connect.

## Competitive snapshot

| Capability | ftpmusic | Substreamer | Symfonium |
|------------|----------|-------------|-----------|
| Token auth | Yes | Default | Default |
| Legacy `p=` | No (intentional) | Yes | Yes |
| Custom headers | Advanced (gaps) | No | Proxy auth |
| Headers on first login | Gap → fix | N/A | Yes |
| Headers on media | Gap → fix | N/A | Yes |
| SSL trust UI | System/user CA | In-app | Mature |
| Multi-server | No | Multi | Multi-provider |

## Gap catalog (validated)

### Shipping

| ID | Gap | Sev | Fix |
|----|-----|-----|-----|
| G02 | Media/Coil omit headers | P0 | Interceptor on DownloadManager, CoverArtBitmapLoader, TrackFileExporter; dedicated Coil OkHttp |
| G03 | First-run no headers | P0 | Collapsed Advanced on Connect; shared CustomHeadersSection |
| G01 | ServerProbe omits headers | P0 | `ping(..., headers)` |
| G10a | CRLF injection | P0 | Reject in `updateHeaders` |
| G06 | Double onConnected | P1 | LaunchedEffect only |
| G05 | isConfigured ignores password | P1 | Require password |
| G11 | LibraryViewModel.connect dead/unvalidated | P1 | Remove |
| AG-01 | No IME | P1 | Next/Done chain |
| AG-03 | Raw exceptions | P1 | mapConnectException |
| AG-04 | Auto-connect races edits | P1 | Cancel on edit |
| G07 | No Disconnect | P1 | Confirm sheet |
| G10b | Unsafe `\|\|` encoding | P2 | JSON + legacy parse |
| AG-02 | Hard-coded strings | P2 | strings.xml |
| UX-01/02/03 | Chrome, warn color, Test-first + headers nav | P1/P2 | Brand chrome redesign |

### Deferred / rejected

- G08 legacy `p=` — intentional
- G09 proxy Basic Auth — P3
- G04 force ping on Save — intentional Save/Test split
- G12 auto-trim password — do not trim
- Multi-server, SSL trust dialog, API keys — out of scope

## UX (locked)

- Connect: BrandBg, SectionCard fields, Advanced accordion, IME, StatusWarn cleartext
- Server settings: Test then Save; Custom headers nav row; Disconnect
- Shared `CustomHeadersSection`; persist headers only after successful probe with credentials

## Edge cases (validation matrix)

Empty headers; >5 cap; blank/CRLF keys; probe fail does not persist draft; atomic first-run persist; Settings Test with headers; auto-connect after hydrate; media with/without headers; single onConnected; blank password → connect; Disconnect clears; legacy `||` encoding loads; Save without Test allowed.

## Validation round (completed)

- Unit/Compose: `NetworkInterceptorsTest`, `ServerProbeTest`, `PreferenceBootstrapTest`, `ServerConnectViewModelTest`, `ServerConnectionInputTest`, `ServerConnectScreenComposeTest`, `ServerSettingsScreenComposeTest`, `SettingsViewModelTest` (headers + disconnect), `StoredServerConfigurationTest` (`isConfigured`), `LibraryViewModelTest` (removed bypass connect).
- Security-audit (diff review): no confirmed in-scope findings; CRLF sanitize, probe isolation, disconnect clear, media header wiring verified.
