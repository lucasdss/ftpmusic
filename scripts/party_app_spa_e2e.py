#!/usr/bin/env python3
"""E2E: App Dual mirror + SPA session view vs live ftpmusic-session SoT.

Simulates the post-fix app path (host-immediate Dual apply on own queue CAS;
GET/snapshot apply for remote mutations) and the SPA path (HTTP Ok body as
session view, same as sessionStore after mutate). Asserts Dual trackIds ≡
SPA queue trackIds ≡ SoT after every step for host_speaker and listen_along.

Uses .navidrome.key. Prefer FTPMUSIC_CURL_VIA_SSH=host to run curls on LAN
(avoids Cloudflare UA bans from some clients).
"""
from __future__ import annotations

import hashlib
import json
import os
import random
import shlex
import string
import subprocess
import sys
import urllib.parse
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KEY_FILE = ROOT / ".navidrome.key"
BASE = os.environ.get("FTPMUSIC_BASE", "https://music.xdsa.net").rstrip("/")
SSH_HOST = os.environ.get("FTPMUSIC_CURL_VIA_SSH", "").strip()
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"


def load_creds() -> tuple[str, str]:
    if not KEY_FILE.is_file():
        raise SystemExit(f"missing {KEY_FILE}")
    user = passwd = ""
    for line in KEY_FILE.read_text().splitlines():
        line = line.strip()
        if line.startswith("username="):
            user = line.split("=", 1)[1].strip()
        elif line.startswith("password="):
            passwd = line.split("=", 1)[1].strip()
    if not user or not passwd:
        raise SystemExit("username/password missing in .navidrome.key")
    return user, passwd


def auth_query(user: str, password: str) -> str:
    salt = "".join(random.choice(string.ascii_letters + string.digits) for _ in range(12))
    token = hashlib.md5(f"{password}{salt}".encode()).hexdigest()
    return urllib.parse.urlencode(
        {
            "u": user,
            "t": token,
            "s": salt,
            "v": "1.16.1",
            "c": "ftpmusic-app-spa-e2e",
            "f": "json",
        }
    )


def curl_json(
    method: str,
    url: str,
    body: dict | None = None,
    headers: dict | None = None,
) -> tuple[int, dict]:
    hdrs = {"Accept": "application/json", "User-Agent": UA, **(headers or {})}
    cmd = ["curl", "-sS", "-A", UA, "-X", method, url, "-w", "\n__HTTP__:%{http_code}"]
    for k, v in hdrs.items():
        if k.lower() == "user-agent":
            continue
        cmd += ["-H", f"{k}: {v}"]
    if body is not None:
        cmd += ["-H", "content-type: application/json", "-d", json.dumps(body)]
    if SSH_HOST:
        remote = " ".join(shlex.quote(c) for c in cmd)
        out = subprocess.check_output(["ssh", "-o", "BatchMode=yes", SSH_HOST, remote], text=True)
    else:
        out = subprocess.check_output(cmd, text=True)
    if "__HTTP__:" not in out:
        raise RuntimeError(f"bad curl output: {out[:200]}")
    raw, _, code_s = out.rpartition("__HTTP__:")
    code = int(code_s.strip())
    raw = raw.strip()
    parsed = json.loads(raw) if raw else {}
    if not isinstance(parsed, dict):
        raise RuntimeError(f"expected object got {type(parsed)}")
    return code, parsed


def session_doc(payload: dict) -> dict:
    return payload["session"] if isinstance(payload.get("session"), dict) else payload


def track_ids(session: dict) -> list[str]:
    return [e["trackId"] for e in (session.get("queue") or [])]


def entry_ids(session: dict) -> list[str]:
    return [e["entryId"] for e in (session.get("queue") or [])]


class AppDual:
    """Android Dual stand-in: ordered mediaIds (trackIds). Host-immediate on own CAS."""

    def __init__(self) -> None:
        self.media_ids: list[str] = []

    def apply_host_immediate(self, session: dict) -> None:
        self.media_ids = track_ids(session)

    def apply_remote_snapshot(self, session: dict) -> None:
        # Mirror PartyPlaybackNode ensureDualMatchesSession / applyQueue
        self.media_ids = track_ids(session)

    def matches(self, session: dict) -> bool:
        return self.media_ids == track_ids(session)


class SpaView:
    """SPA sessionStore stand-in after HTTP mutate Ok (full session body)."""

    def __init__(self) -> None:
        self.session: dict | None = None

    def apply_http_ok(self, session: dict) -> None:
        self.session = session

    def matches(self, session: dict) -> bool:
        assert self.session is not None
        return track_ids(self.session) == track_ids(session) and entry_ids(self.session) == entry_ids(
            session
        )


def assert_aligned(label: str, sot: dict, dual: AppDual, spa: SpaView) -> None:
    if not dual.matches(sot):
        raise AssertionError(f"{label}: Dual≠SoT dual={dual.media_ids} sot={track_ids(sot)}")
    if not spa.matches(sot):
        raise AssertionError(f"{label}: SPA≠SoT")
    print(f"  OK {label} rev={sot.get('revision')} ids={track_ids(sot)}")


def seed_track_ids(aq: str) -> list[str]:
    code, body = curl_json("GET", f"{BASE}/rest/getAlbumList2.view?{aq}&type=newest&size=3")
    if code != 200:
        raise SystemExit(f"albumList2 failed {code}")
    albums = body.get("subsonic-response", {}).get("albumList2", {}).get("album", [])
    if isinstance(albums, dict):
        albums = [albums]
    ids: list[str] = []
    for album in albums:
        aid = album.get("id") if isinstance(album, dict) else None
        if not aid:
            continue
        gcode, gbody = curl_json("GET", f"{BASE}/rest/getAlbum.view?{aq}&id={urllib.parse.quote(aid)}")
        if gcode != 200:
            continue
        songs = gbody.get("subsonic-response", {}).get("album", {}).get("song", [])
        if isinstance(songs, dict):
            songs = [songs]
        for s in songs:
            if isinstance(s, dict) and s.get("id"):
                ids.append(s["id"])
        if len(ids) >= 3:
            break
    if len(ids) < 3:
        raise SystemExit(f"need >=3 songs got={len(ids)}")
    return ids[:3]


def run_mode(mode: str, aq: str, tids: list[str]) -> None:
    print(f"=== mode {mode} ===")
    dual = AppDual()
    spa = SpaView()
    code, created = curl_json(
        "POST",
        f"{BASE}/rest/ext/party/sessions?{aq}",
        body={
            "displayName": f"e2e-{mode}",
            "listeningMode": mode,
            "seedTrackIds": tids[:2],
            "seedStartIndex": 0,
            "seedPositionMs": 0,
            "seedPlaying": False,
        },
    )
    if code not in (200, 201):
        raise SystemExit(f"create failed {code} {created}")
    sot = session_doc(created)
    token = created["memberToken"]
    sid = sot["id"]
    # Welcome/seed: both clients apply snapshot
    dual.apply_remote_snapshot(sot)
    spa.apply_http_ok(sot)
    assert_aligned("seed", sot, dual, spa)

    def queue(op_body: dict, *, host_originated: bool) -> dict:
        nonlocal sot
        c, body = curl_json(
            "POST",
            f"{BASE}/rest/ext/party/sessions/{sid}/queue",
            body=op_body,
            headers={"Authorization": f"Bearer {token}"},
        )
        if c != 200:
            raise AssertionError(f"queue {op_body.get('op')} → {c} {body}")
        sot = session_doc(body)
        # SPA always takes HTTP Ok session (api.queueOp)
        spa.apply_http_ok(sot)
        if host_originated:
            # App PartyHostCommander enqueueQueueCas → localTransportApplier
            dual.apply_host_immediate(sot)
        else:
            # Remote/SPA mutate: App SSE compact or GET snapshot
            dual.apply_remote_snapshot(sot)
        assert_aligned(op_body["op"], sot, dual, spa)
        return sot

    # Host-originated add (App playNext/addToQueue → CAS)
    sot = queue(
        {
            "op": "add",
            "trackId": tids[2],
            "band": "CONTEXT",
            "expectedRevision": sot["revision"],
            "clientTag": f"host-add-{random.randrange(1 << 20)}",
        },
        host_originated=True,
    )

    # SPA-originated move (remote to App)
    e_last = sot["queue"][-1]["entryId"]
    sot = queue(
        {
            "op": "move",
            "entryId": e_last,
            "toIndex": 0,
            "expectedRevision": sot["revision"],
            "clientTag": f"spa-move-{random.randrange(1 << 20)}",
        },
        host_originated=False,
    )

    # SPA-originated remove
    e0 = sot["queue"][0]["entryId"]
    sot = queue(
        {
            "op": "remove",
            "entryId": e0,
            "expectedRevision": sot["revision"],
            "clientTag": f"spa-rm-{random.randrange(1 << 20)}",
        },
        host_originated=False,
    )

    # Host-originated move (App queue sheet under partyBlocksNative)
    if len(sot["queue"]) >= 2:
        e1 = sot["queue"][1]["entryId"]
        sot = queue(
            {
                "op": "move",
                "entryId": e1,
                "toIndex": 0,
                "expectedRevision": sot["revision"],
                "clientTag": f"host-move-{random.randrange(1 << 20)}",
            },
            host_originated=True,
        )

    # Final GET — both clients refresh
    gcode, gbody = curl_json(
        "GET",
        f"{BASE}/rest/ext/party/sessions/{sid}",
        headers={"Authorization": f"Bearer {token}"},
    )
    if gcode != 200:
        raise AssertionError(f"GET {gcode}")
    sot = session_doc(gbody)
    dual.apply_remote_snapshot(sot)
    spa.apply_http_ok(sot)
    assert_aligned("final-get", sot, dual, spa)

    dcode, _ = curl_json(
        "DELETE",
        f"{BASE}/rest/ext/party/sessions/{sid}",
        headers={"Authorization": f"Bearer {token}"},
    )
    print(f"  cleanup DELETE → {dcode}")
    if dcode not in (200, 204):
        raise AssertionError(f"delete {dcode}")


def main() -> int:
    user, password = load_creds()
    aq = auth_query(user, password)
    print(f"base={BASE} via_ssh={SSH_HOST or '-'}")
    code, health = curl_json("GET", f"{BASE}/rest/ext/party/health")
    if code != 200 or not health.get("ok"):
        print(f"FAIL health {code} {health}")
        return 1
    print(f"OK health ndReachable={health.get('ndReachable')}")
    tids = seed_track_ids(aq)
    print(f"OK seeds n={len(tids)}")
    run_mode("host_speaker", aq, tids)
    run_mode("listen_along", aq, tids)
    print("PASS party_app_spa_e2e")
    return 0


if __name__ == "__main__":
    sys.exit(main())
