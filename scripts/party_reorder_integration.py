#!/usr/bin/env python3
"""Live party queue reorder smoke against the real ftpmusic-session gateway.

Uses local .navidrome.key (never print secrets). Verifies CAS move bumps
revision and reorders entryIds — control-plane proof for C7 apply path.
"""
from __future__ import annotations

import hashlib
import json
import os
import random
import string
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KEY_FILE = ROOT / ".navidrome.key"
BASE = os.environ.get("FTPMUSIC_BASE", "https://music.xdsa.net").rstrip("/")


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
        {"u": user, "t": token, "s": salt, "v": "1.16.1", "c": "ftpmusic-reorder-it", "f": "json"}
    )


UA = (
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)


def http_json(method: str, url: str, body: dict | None = None, headers: dict | None = None) -> tuple[int, dict | list | None, str]:
    """Prefer curl + browser UA — raw urllib is often CF Error 1010 off-LAN."""
    import subprocess

    cmd = ["curl", "-sS", "-A", UA, "-X", method, url, "-w", "\n__HTTP__:%{http_code}"]
    hdrs = {"Accept": "application/json", **(headers or {})}
    for k, v in hdrs.items():
        cmd += ["-H", f"{k}: {v}"]
    if body is not None:
        cmd += ["-H", "content-type: application/json; charset=utf-8", "-d", json.dumps(body)]
    try:
        out = subprocess.check_output(cmd, text=True, timeout=45)
    except subprocess.CalledProcessError as e:
        return e.returncode or 1, None, (e.output or "")[:400]
    if "__HTTP__:" not in out:
        return 0, None, out[:400]
    raw, _, code_s = out.rpartition("__HTTP__:")
    raw = raw.strip()
    try:
        code = int(code_s.strip())
    except ValueError:
        return 0, None, out[:400]
    try:
        parsed = json.loads(raw) if raw else None
    except json.JSONDecodeError:
        parsed = None
    return code, parsed, raw


def main() -> int:
    user, password = load_creds()
    aq = auth_query(user, password)

    code, health, raw = http_json("GET", f"{BASE}/rest/ext/party/health")
    if code != 200 or not isinstance(health, dict) or not health.get("ok"):
        print(f"FAIL health code={code} body={raw[:200]}")
        return 1
    print(f"OK health ndReachable={health.get('ndReachable')}")

    # Resolve seed track ids via newest albums (more reliable than short search queries).
    ids: list[str] = []
    alq = urllib.parse.urlencode({"type": "newest", "size": 3})
    alcode, albody, _ = http_json("GET", f"{BASE}/rest/getAlbumList2.view?{aq}&{alq}")
    albums = []
    if alcode == 200 and isinstance(albody, dict):
        albums = (
            albody.get("subsonic-response", {})
            .get("albumList2", {})
            .get("album", [])
        )
        if isinstance(albums, dict):
            albums = [albums]
    for album in albums:
        aid = album.get("id") if isinstance(album, dict) else None
        if not aid:
            continue
        gq = urllib.parse.urlencode({"id": aid})
        gcode, gbody, _ = http_json("GET", f"{BASE}/rest/getAlbum.view?{aq}&{gq}")
        if gcode != 200 or not isinstance(gbody, dict):
            continue
        songs = gbody.get("subsonic-response", {}).get("album", {}).get("song", [])
        if isinstance(songs, dict):
            songs = [songs]
        for s in songs:
            if isinstance(s, dict) and s.get("id"):
                ids.append(s["id"])
        if len(ids) >= 2:
            break
    if len(ids) < 2:
        print(f"FAIL need >=2 songs from albums got={len(ids)}")
        return 1
    # Include a duplicate trackId to exercise entryId-unique move.
    seed = [ids[0], ids[0], ids[1]]
    print(f"OK seed tracks n={len(seed)} (dup first id)")

    create_body = {
        "displayName": "reorder-it",
        "seedTrackIds": seed,
        "seedStartIndex": 0,
        "seedPositionMs": 0,
        "seedPlaying": False,
        "listeningMode": "host_speaker",
    }
    ccode, cbody, craw = http_json(
        "POST", f"{BASE}/rest/ext/party/sessions?{aq}", body=create_body
    )
    if ccode not in (200, 201) or not isinstance(cbody, dict):
        print(f"FAIL create code={ccode} body={craw[:300]}")
        return 1
    session = cbody.get("session") or {}
    token = cbody.get("memberToken") or ""
    sid = session.get("id") or ""
    rev = int(session.get("revision") or 0)
    queue = session.get("queue") or []
    entry_ids = [e.get("entryId") for e in queue]
    if not sid or not token or len(entry_ids) < 3:
        print(f"FAIL create payload sid={bool(sid)} token={bool(token)} q={len(entry_ids)}")
        return 1
    print(f"OK create session rev={rev} queue={len(entry_ids)}")

    # Move first entry to index 1 (swap first two duplicates).
    move_body = {
        "op": "move",
        "entryId": entry_ids[0],
        "toIndex": 1,
        "expectedRevision": rev,
        "clientTag": f"reorder-it-{random.randrange(1 << 30)}",
    }
    mcode, mbody, mraw = http_json(
        "POST",
        f"{BASE}/rest/ext/party/sessions/{sid}/queue",
        body=move_body,
        headers={"Authorization": f"Bearer {token}"},
    )
    # Some gateways use X-Party-Token — try alternate if unauthorized.
    if mcode in (401, 403):
        mcode, mbody, mraw = http_json(
            "POST",
            f"{BASE}/rest/ext/party/sessions/{sid}/queue?{aq}",
            body=move_body,
            headers={"X-Party-Member-Token": token},
        )
    if mcode != 200 or not isinstance(mbody, dict):
        print(f"FAIL move code={mcode} body={mraw[:400]}")
        # cleanup best-effort
        http_json(
            "DELETE",
            f"{BASE}/rest/ext/party/sessions/{sid}?{aq}",
            headers={"Authorization": f"Bearer {token}", "X-Party-Member-Token": token},
        )
        return 1

    # Queue CAS returns the session document directly (not {session:...}).
    new_session = mbody.get("session") if isinstance(mbody.get("session"), dict) else mbody
    new_rev = int(new_session.get("revision") or 0)
    new_queue = new_session.get("queue") or []
    new_entry_ids = [e.get("entryId") for e in new_queue]
    expected = [entry_ids[1], entry_ids[0], *entry_ids[2:]]
    ok_order = new_entry_ids == expected
    ok_rev = new_rev > rev
    print(f"OK move rev {rev}->{new_rev} order_ok={ok_order}")
    if not ok_order:
        print(f"FAIL entry order got={new_entry_ids} expected={expected}")
    if not ok_rev:
        print(f"FAIL revision did not bump")

    # End session
    http_json(
        "DELETE",
        f"{BASE}/rest/ext/party/sessions/{sid}",
        headers={"Authorization": f"Bearer {token}"},
    )
    print("OK cleanup delete")

    if ok_order and ok_rev:
        print("PASS party reorder integration")
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
