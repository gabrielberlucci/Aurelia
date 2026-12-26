#!/usr/bin/env python3
"""CLI helper to inject mock game events into the local Aurelia bridge mock.

Wakes up any active `GET /events/wait` long-poll connections immediately.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Inject a mock event into poc/bridge-mock/server.py")
    parser.add_argument(
        "--url",
        default="http://127.0.0.1:8765",
        help="Local mock server base URL (default: http://127.0.0.1:8765)",
    )
    parser.add_argument(
        "--api-key",
        default=os.environ.get("MUSE_API_KEY", "dev-muse-key"),
        help="X-Muse-Api-Key header value (default: $MUSE_API_KEY or 'dev-muse-key')",
    )
    parser.add_argument(
        "--type",
        default="chat_message",
        help="Event type string (default: chat_message)",
    )
    parser.add_argument(
        "--sender",
        default="Player",
        help="Sender name used when --payload is omitted (default: Player)",
    )
    parser.add_argument(
        "--message",
        default="Hey Aurelia, can you check the furnace?",
        help="Message text used when --payload is omitted",
    )
    parser.add_argument(
        "--payload",
        default=None,
        help="Optional raw JSON object payload (overrides --sender and --message)",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if args.payload is not None:
        try:
            event_payload = json.loads(args.payload)
        except json.JSONDecodeError as exc:
            print(f"Error: invalid --payload JSON: {exc}", file=sys.stderr)
            return 2
        if not isinstance(event_payload, dict):
            print("Error: --payload must be a JSON object", file=sys.stderr)
            return 2
    else:
        event_payload = {"sender": args.sender, "message": args.message}

    endpoint = args.url.rstrip("/") + "/_poc/events"
    body = json.dumps({"type": args.type, "payload": event_payload}).encode("utf-8")
    req = urllib.request.Request(
        endpoint,
        data=body,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-Muse-Api-Key": args.api_key,
        },
    )

    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            raw = resp.read().decode("utf-8")
            print(json.dumps(json.loads(raw), indent=2, ensure_ascii=False))
            return 0
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        print(f"HTTP {exc.code}: {detail}", file=sys.stderr)
        return 1
    except urllib.error.URLError as exc:
        print(f"Connection error: {exc.reason}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
