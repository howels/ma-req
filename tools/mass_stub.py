#!/usr/bin/env python3
"""Minimal Music Assistant WebSocket stub for emulator UI tests."""

from __future__ import annotations

import asyncio
import json
import logging
from typing import Any

try:
    import websockets
    from websockets.asyncio.server import serve
except ImportError as exc:  # pragma: no cover
    raise SystemExit("Install websockets: pip install websockets") from exc

HOST = "0.0.0.0"
PORT = 8095
TOKEN = "test-token"
USER = "tester"
PASSWORD = "secret"

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
log = logging.getLogger("mass_stub")


def reply(message_id: str | None, result: Any) -> str:
    body: dict[str, Any] = {"result": result}
    if message_id is not None:
        body["message_id"] = message_id
    return json.dumps(body)


def error(message_id: str | None, code: str, detail: str) -> str:
    body: dict[str, Any] = {"error_code": code, "details": detail}
    if message_id is not None:
        body["message_id"] = message_id
    return json.dumps(body)


async def handler(websocket: Any) -> None:
    peer = getattr(websocket, "remote_address", None)
    log.info("client connected %s", peer)
    await websocket.send(
        json.dumps(
            {
                "server_id": "roomeq-stub",
                "server_version": "2.0.0-stub",
                "schema_version": 25,
                "min_supported_schema_version": 1,
            }
        )
    )
    authed = False
    async for raw in websocket:
        try:
            msg = json.loads(raw)
        except json.JSONDecodeError:
            continue
        mid = str(msg.get("message_id")) if msg.get("message_id") is not None else None
        command = msg.get("command", "")
        args = msg.get("args") or {}
        log.info("command %s", command)

        if command == "auth/login":
            if args.get("username") == USER and args.get("password") == PASSWORD:
                await websocket.send(
                    reply(
                        mid,
                        {
                            "success": True,
                            "access_token": TOKEN,
                            "user": {
                                "user_id": "1",
                                "username": USER,
                                "display_name": "Tester",
                                "role": "admin",
                            },
                        },
                    )
                )
            else:
                await websocket.send(
                    reply(mid, {"success": False, "error": "Invalid username or password"})
                )
            continue

        if command == "auth":
            if args.get("token") == TOKEN:
                authed = True
                await websocket.send(reply(mid, {"user": {"username": USER}}))
            else:
                await websocket.send(error(mid, "unauthorized", "Invalid token"))
            continue

        if not authed:
            await websocket.send(error(mid, "unauthorized", "Authenticate first"))
            continue

        if command == "players/all":
            await websocket.send(
                reply(
                    mid,
                    [
                        {
                            "player_id": "living_room",
                            "name": "Living Room",
                            "available": True,
                            "volume_level": 35,
                            "playback_state": "idle",
                        },
                        {
                            "player_id": "kitchen",
                            "name": "Kitchen",
                            "available": False,
                            "volume_level": 20,
                            "playback_state": "idle",
                            "hide_in_ui": False,
                        },
                    ],
                )
            )
            continue

        if command == "player_queues/play_media":
            media = args.get("media")
            log.info("play_media %s", media)
            if isinstance(media, str) and media.startswith("http://"):
                try:
                    import urllib.request

                    with urllib.request.urlopen(media, timeout=5) as response:
                        body = response.read()
                        log.info("fetched sweep %s bytes status=%s", len(body), response.status)
                except Exception as exc:  # noqa: BLE001
                    log.warning("sweep fetch failed: %s", exc)
            await websocket.send(reply(mid, None))
            continue

        if command in {
            "players/cmd/volume_set",
            "players/cmd/power",
            "players/cmd/stop",
        }:
            await websocket.send(reply(mid, None))
            continue

        if command == "config/players/dsp/get":
            await websocket.send(
                reply(
                    mid,
                    {
                        "enabled": True,
                        "filters": [
                            {
                                "type": "parametric_eq",
                                "enabled": True,
                                "bands": [{"type": "peak", "frequency": 100, "gain": -3, "q": 2}],
                            }
                        ],
                    },
                )
            )
            continue

        if command == "config/players/dsp/save":
            await websocket.send(reply(mid, None))
            continue

        await websocket.send(error(mid, "unknown_command", command))


async def main() -> None:
    log.info("Music Assistant stub on ws://%s:%s/ws (user=%s pass=%s token=%s)", HOST, PORT, USER, PASSWORD, TOKEN)
    async with serve(handler, HOST, PORT, process_request=None):
        await asyncio.Future()


if __name__ == "__main__":
    # websockets 14+ serves any path; older builds may need path handling in the handler.
    asyncio.run(main())
