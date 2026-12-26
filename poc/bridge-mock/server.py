#!/usr/bin/env python3
"""Minimal zero-dependency HTTP mock for the Aurelia Muse Bridge (Phase 0 PoC).

Implements the minimal endpoint subset from `_shared/api-contract.md`:
  - GET  /health           (unauthenticated health probe)
  - POST /session/join     (auth required)
  - POST /session/leave    (auth required)
  - GET  /world/state      (auth required)
  - POST /chat/send        (auth required)
  - GET  /events/wait      (auth required, real Condition long-polling)
  - POST /_poc/events      (auth required + rejects proxied Funnel requests)

Logs structured JSON lines including request latency and client disconnects
to surface Tailscale Funnel or Muse Custom Connector timeouts before 20-25s.
"""

from __future__ import annotations

import argparse
import hmac
import json
import os
import sys
import threading
import time
import urllib.parse
from dataclasses import dataclass, field
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8765
DEFAULT_API_KEY = "dev-muse-key"
DEFAULT_WAIT_TIMEOUT_S = 20.0
MAX_WAIT_TIMEOUT_S = 60.0
MAX_BODY_BYTES = 1024 * 1024  # 1 MiB
MAX_HISTORY = 500


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def log_json(event: str, **fields: Any) -> None:
    record = {"ts": utc_now_iso(), "event": event, **fields}
    print(json.dumps(record, ensure_ascii=False), flush=True)


@dataclass
class MockState:
    """Thread-safe in-memory state for the Phase 0 bridge mock."""

    connected: bool = False
    companion_name: str = "Aurelia"
    autonomy_mode: str = "partner"
    position: dict[str, float] = field(default_factory=lambda: {"x": 12.5, "y": 64.0, "z": -8.25})
    dimension: str = "minecraft:overworld"
    health: float = 20.0
    food: int = 20
    day_time: int = 6000
    weather: str = "clear"
    next_event_id: int = 1
    events: list[dict[str, Any]] = field(default_factory=list)
    chat_log: list[dict[str, Any]] = field(default_factory=list)
    cond: threading.Condition = field(default_factory=threading.Condition)

    def join(self, username: str | None = None) -> dict[str, Any]:
        with self.cond:
            self.connected = True
            if username:
                self.companion_name = username
            event = self._append_event_locked(
                "session_joined",
                {"companion": self.companion_name, "dimension": self.dimension},
            )
            return {
                "ok": True,
                "connected": self.connected,
                "companion": self.companion_name,
                "event_id": event["id"],
                "timestamp": event["timestamp"],
            }

    def leave(self) -> dict[str, Any]:
        with self.cond:
            self.connected = False
            event = self._append_event_locked(
                "session_left",
                {"companion": self.companion_name},
            )
            return {
                "ok": True,
                "connected": self.connected,
                "companion": self.companion_name,
                "event_id": event["id"],
                "timestamp": event["timestamp"],
            }

    def world_state(self) -> dict[str, Any]:
        with self.cond:
            return {
                "ok": True,
                "connected": self.connected,
                "companion": {
                    "name": self.companion_name,
                    "autonomy": self.autonomy_mode,
                    "position": dict(self.position),
                    "dimension": self.dimension,
                    "health": self.health,
                    "food": self.food,
                },
                "world": {
                    "dimension": self.dimension,
                    "day_time": self.day_time,
                    "weather": self.weather,
                },
                "latest_event_id": self.next_event_id - 1,
                "chat_count": len(self.chat_log),
                "server_time": utc_now_iso(),
            }

    def send_chat(self, message: str) -> dict[str, Any]:
        with self.cond:
            entry = {
                "timestamp": utc_now_iso(),
                "sender": self.companion_name,
                "message": message,
            }
            self.chat_log.append(entry)
            if len(self.chat_log) > MAX_HISTORY:
                del self.chat_log[:-MAX_HISTORY]
            return {
                "ok": True,
                "delivered": True,
                "sender": self.companion_name,
                "message": message,
                "timestamp": entry["timestamp"],
            }

    def inject_event(self, event_type: str, payload: dict[str, Any]) -> dict[str, Any]:
        with self.cond:
            return self._append_event_locked(event_type, payload)

    def wait_for_events(
        self,
        since_id: int,
        timeout_s: float,
    ) -> tuple[list[dict[str, Any]], int, bool, str]:
        """Block until events with id > since_id exist or timeout_s expires.

        Returns (events, latest_event_id, timed_out, woke_by).
        """
        deadline = time.monotonic() + timeout_s
        with self.cond:
            available = [ev for ev in self.events if ev["id"] > since_id]
            if available:
                return available, self.next_event_id - 1, False, "already_available"

            if timeout_s <= 0:
                return [], self.next_event_id - 1, True, "timeout"

            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return [], self.next_event_id - 1, True, "timeout"
                self.cond.wait(timeout=remaining)
                available = [ev for ev in self.events if ev["id"] > since_id]
                if available:
                    return available, self.next_event_id - 1, False, "event"

    def opportunity_snapshot(self) -> dict[str, Any]:
        with self.cond:
            return {
                "autonomy": self.autonomy_mode,
                "idle": True,
                "suggested_tasks": [
                    "Check nearby storage chests for smelting inputs",
                    "Review open quests in the current chapter",
                ],
                "nearby_entities": ["player:Owner", "chest:storage_main"],
            }

    def health_summary(self) -> dict[str, Any]:
        with self.cond:
            return {
                "ok": True,
                "service": "aurelia-bridge-mock",
                "version": "0.1.0",
                "connected": self.connected,
                "pending_events": len(self.events),
                "latest_event_id": self.next_event_id - 1,
                "server_time": utc_now_iso(),
            }

    def _append_event_locked(self, event_type: str, payload: dict[str, Any]) -> dict[str, Any]:
        event = {
            "id": self.next_event_id,
            "type": event_type,
            "timestamp": utc_now_iso(),
            "payload": payload,
        }
        self.next_event_id += 1
        self.events.append(event)
        if len(self.events) > MAX_HISTORY:
            del self.events[:-MAX_HISTORY]
        self.cond.notify_all()
        return event


class BridgeMockServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(
        self,
        server_address: tuple[str, int],
        api_key: str,
        state: MockState | None = None,
        quiet: bool = False,
    ) -> None:
        self.api_key = api_key
        self.state = state if state is not None else MockState()
        self.quiet = quiet
        super().__init__(server_address, BridgeMockHandler)


class BridgeMockHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server: BridgeMockServer

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        # Suppress default stderr access logs; we emit structured JSON logs instead.
        return

    def _emit(self, event: str, **fields: Any) -> None:
        if not self.server.quiet:
            log_json(event, **fields)

    def _client_label(self) -> str:
        forwarded = self.headers.get("X-Forwarded-For")
        if forwarded:
            return f"{self.client_address[0]} (xff:{forwarded})"
        return str(self.client_address[0])

    def _is_proxied(self) -> bool:
        return bool(
            self.headers.get("X-Forwarded-For")
            or self.headers.get("Tailscale-Funnel-Request")
            or self.headers.get("Tailscale-User-Login")
        )

    def _check_auth(self) -> bool:
        provided = self.headers.get("X-Muse-Api-Key")
        if not provided:
            return False
        return hmac.compare_digest(provided, self.server.api_key)

    def _read_json_body(self) -> tuple[dict[str, Any] | None, str | None]:
        raw_len = self.headers.get("Content-Length")
        if raw_len is None or raw_len.strip() == "":
            return {}, None
        try:
            length = int(raw_len)
        except ValueError:
            return None, "Invalid Content-Length header"
        if length < 0 or length > MAX_BODY_BYTES:
            return None, f"Request body exceeds {MAX_BODY_BYTES} bytes"
        if length == 0:
            return {}, None
        raw = self.rfile.read(length)
        try:
            parsed = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            return None, f"Invalid JSON body: {exc}"
        if not isinstance(parsed, dict):
            return None, "JSON body must be an object"
        return parsed, None

    def _send_json(
        self,
        status: int,
        payload: dict[str, Any],
        started: float,
        extra_log: dict[str, Any] | None = None,
    ) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        disconnected = False
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            disconnected = True
        finally:
            self.close_connection = True

        elapsed_ms = round((time.monotonic() - started) * 1000.0, 2)
        log_fields: dict[str, Any] = {
            "method": self.command,
            "path": self.path,
            "status": status,
            "elapsed_ms": elapsed_ms,
            "client": self._client_label(),
            "client_disconnected": disconnected,
        }
        if extra_log:
            log_fields.update(extra_log)
        self._emit("http_request", **log_fields)

    def _reject_unauthorized(self, started: float) -> None:
        self._send_json(
            HTTPStatus.UNAUTHORIZED,
            {"ok": False, "error": "Missing or invalid X-Muse-Api-Key header"},
            started,
            {"auth": "failed"},
        )

    def do_GET(self) -> None:  # noqa: N802
        started = time.monotonic()
        parsed = urllib.parse.urlsplit(self.path)
        route = parsed.path

        if route == "/health":
            self._send_json(HTTPStatus.OK, self.server.state.health_summary(), started)
            return

        if not self._check_auth():
            self._reject_unauthorized(started)
            return

        if route == "/world/state":
            self._send_json(HTTPStatus.OK, self.server.state.world_state(), started)
            return

        if route == "/events/wait":
            params = urllib.parse.parse_qs(parsed.query)
            try:
                since_id = int(params.get("since_id", ["0"])[0])
                if since_id < 0:
                    raise ValueError("since_id must be >= 0")
            except ValueError as exc:
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": f"Invalid since_id: {exc}"},
                    started,
                )
                return

            try:
                timeout_s = float(params.get("timeout", [str(DEFAULT_WAIT_TIMEOUT_S)])[0])
                if timeout_s < 0 or timeout_s > MAX_WAIT_TIMEOUT_S:
                    raise ValueError(f"timeout must be between 0 and {MAX_WAIT_TIMEOUT_S}")
            except ValueError as exc:
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": f"Invalid timeout: {exc}"},
                    started,
                )
                return

            self._emit(
                "long_poll_start",
                since_id=since_id,
                timeout_s=timeout_s,
                client=self._client_label(),
            )
            events, latest_id, timed_out, woke_by = self.server.state.wait_for_events(
                since_id=since_id,
                timeout_s=timeout_s,
            )
            payload: dict[str, Any] = {
                "ok": True,
                "events": events,
                "latest_event_id": latest_id,
                "timed_out": timed_out,
                "woke_by": woke_by,
                "server_time": utc_now_iso(),
            }
            if timed_out:
                payload["opportunity_snapshot"] = self.server.state.opportunity_snapshot()
            self._send_json(
                HTTPStatus.OK,
                payload,
                started,
                {
                    "since_id": since_id,
                    "timeout_s": timeout_s,
                    "events_returned": len(events),
                    "woke_by": woke_by,
                },
            )
            return

        self._send_json(
            HTTPStatus.NOT_FOUND,
            {"ok": False, "error": f"Unknown route: {route}"},
            started,
        )

    def do_POST(self) -> None:  # noqa: N802
        started = time.monotonic()
        parsed = urllib.parse.urlsplit(self.path)
        route = parsed.path

        if not self._check_auth():
            self._reject_unauthorized(started)
            return

        body, err = self._read_json_body()
        if err is not None or body is None:
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {"ok": False, "error": err or "Invalid request body"},
                started,
            )
            return

        if route == "/session/join":
            username = body.get("username")
            if username is not None and not isinstance(username, str):
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": "username must be a string"},
                    started,
                )
                return
            result = self.server.state.join(username=username)
            self._send_json(HTTPStatus.OK, result, started)
            return

        if route == "/session/leave":
            result = self.server.state.leave()
            self._send_json(HTTPStatus.OK, result, started)
            return

        if route == "/chat/send":
            message = body.get("message")
            if not isinstance(message, str) or not message.strip():
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": "message must be a non-empty string"},
                    started,
                )
                return
            result = self.server.state.send_chat(message.strip())
            self._send_json(HTTPStatus.OK, result, started)
            return

        if route == "/_poc/events":
            if self._is_proxied():
                self._send_json(
                    HTTPStatus.FORBIDDEN,
                    {"ok": False, "error": "/_poc/events is disabled for proxied requests"},
                    started,
                    {"proxied_blocked": True},
                )
                return
            event_type = body.get("type", "chat_message")
            if not isinstance(event_type, str) or not event_type.strip():
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": "type must be a non-empty string"},
                    started,
                )
                return
            event_payload = body.get("payload", {})
            if not isinstance(event_payload, dict):
                self._send_json(
                    HTTPStatus.BAD_REQUEST,
                    {"ok": False, "error": "payload must be a JSON object"},
                    started,
                )
                return
            event = self.server.state.inject_event(event_type.strip(), event_payload)
            self._send_json(
                HTTPStatus.CREATED,
                {"ok": True, "event": event},
                started,
                {"injected_event_id": event["id"], "injected_type": event["type"]},
            )
            return

        self._send_json(
            HTTPStatus.NOT_FOUND,
            {"ok": False, "error": f"Unknown route: {route}"},
            started,
        )


def create_server(
    host: str = DEFAULT_HOST,
    port: int = DEFAULT_PORT,
    api_key: str = DEFAULT_API_KEY,
    quiet: bool = False,
) -> BridgeMockServer:
    return BridgeMockServer((host, port), api_key=api_key, quiet=quiet)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Aurelia Phase 0 Muse Bridge Mock Server")
    parser.add_argument("--host", default=DEFAULT_HOST, help=f"Bind address (default: {DEFAULT_HOST})")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help=f"Bind port (default: {DEFAULT_PORT})")
    parser.add_argument(
        "--api-key",
        default=os.environ.get("MUSE_API_KEY", DEFAULT_API_KEY),
        help="Expected X-Muse-Api-Key value (default: $MUSE_API_KEY or 'dev-muse-key')",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    server = create_server(host=args.host, port=args.port, api_key=args.api_key)
    bound_host, bound_port = server.server_address[:2]
    log_json(
        "server_started",
        host=bound_host,
        port=bound_port,
        api_key_source="env/cli" if args.api_key != DEFAULT_API_KEY else "default",
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log_json("server_stopping", reason="keyboard_interrupt")
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
