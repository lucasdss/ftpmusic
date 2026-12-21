# Plan: Private-library cloud ingest

Spec: [cloud-library-ingest-spec.md](cloud-library-ingest-spec.md).

Uno-reverse cuts applied: no goqite, no `.cloud-staging`, no
`CLOUD_SYNC_INTERVAL`, no `library.cloud` health token, no fourth
`error` status. Chesterton keeps: second SQLite file, OAuth PKCE,
AES-GCM grants, library auth, path jail, sniff, both providers.

Platform skills: none. Interface: library SPA. Hero stays upload.
Go: `gofmt`, `go vet`, `go test` (godoctor CLI is not installed).

## Models

`internal/cloud` owns grants, OAuth state, folder listing, download, and
the import worker.

Connection: `id`, `username`, `provider`, sealed token, `folder_id`,
`folder_name`, `generation`, `status`, counters, `last_error`, `updated_at`.
Ledger: `connection_id`, `remote_id`, `fingerprint`, `basename`.
OAuth state: `state`, `username`, `provider`, `verifier`, `expires_at`.

## Store

`cloud.db` beside `KV_PATH`, WAL, `busy_timeout` 5000, `MaxOpenConns` 1.
AES-GCM nonce prepended to ciphertext.

## HTTP

Cloud routes in `server.go` before the `/rest/` catch-all. Handlers in
`library_cloud.go`. `httpserver.New` stays. `main` calls `SetCloud`.
A nil cloud service returns `501` `cloudDisabled`. `GET .../cloud`
returns configured providers plus this user's connections.

## Worker

`main` opens `cloud.db` when cloud ingest is enabled, starts `Run` on the
process context, and the 15 minute ticker plus folder-pick wake import
due connections one at a time. Status writes and token writes match the
pass generation. Reconnect bumps that generation.

Tests inject a fake provider. Production providers are Drive v3 and Graph.
Download streams into `library.Upload`.

## Config

Env keys from the spec go into `config.Load`, `.env.example`, compose
comments, and config tests.

## UI

`client.ts`, `App.tsx`, `copy.ts`, `client.test.ts`. Docker builds dist.

## ADR

`docs/adr/0196-private-library-cloud-ingest.md`.

## Verify

`gofmt`, `go vet ./...`, `go test ./... -count=1` in `ftpmusic-session`.
`oxlint src`, `vitest --run`, `npm run build` in `web/library`.
Then separate implementation and test reviews, then security diff review.
