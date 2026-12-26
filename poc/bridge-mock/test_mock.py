"""Automated offline unit tests for poc/bridge-mock/server.py."""

from __future__ import annotations

import json
import sys
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

MOCK_DIR = Path(__file__).resolve().parent
if str(MOCK_DIR) not in sys.path:
    sys.path.insert(0, str(MOCK_DIR))

from server import create_server  # noqa: E402

TEST_API_KEY = "test-secret-key-123"


class BridgeMockServerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.server = create_server(host="127.0.0.1", port=0, api_key=TEST_API_KEY, quiet=True)
        self.port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)

    def _request(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        api_key: str | None = TEST_API_KEY,
        extra_headers: dict[str, str] | None = None,
        timeout: float = 5.0,
    ) -> tuple[int, dict[str, Any]]:
        headers: dict[str, str] = {}
        if api_key is not None:
            headers["X-Muse-Api-Key"] = api_key
        if extra_headers:
            headers.update(extra_headers)
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"

        req = urllib.request.Request(
            self.base_url + path,
            data=data,
            headers=headers,
            method=method,
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            return exc.code, json.loads(exc.read().decode("utf-8"))

    def test_health_is_unauthenticated(self) -> None:
        status, data = self._request("GET", "/health", api_key=None)
        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertEqual(data["service"], "aurelia-bridge-mock")
        self.assertFalse(data["connected"])

    def test_auth_required_on_contract_endpoints(self) -> None:
        endpoints = [
            ("POST", "/session/join", {}),
            ("POST", "/session/leave", {}),
            ("GET", "/world/state", None),
            ("POST", "/chat/send", {"message": "hello"}),
            ("GET", "/events/wait?timeout=0", None),
            ("POST", "/_poc/events", {"type": "ping"}),
        ]
        for method, path, body in endpoints:
            with self.subTest(method=method, path=path, case="missing_key"):
                status, data = self._request(method, path, body=body, api_key=None)
                self.assertEqual(status, 401)
                self.assertFalse(data["ok"])
            with self.subTest(method=method, path=path, case="wrong_key"):
                status, data = self._request(method, path, body=body, api_key="wrong-key")
                self.assertEqual(status, 401)
                self.assertFalse(data["ok"])

    def test_session_lifecycle_and_world_state(self) -> None:
        status, joined = self._request("POST", "/session/join", {"username": "Nova"})
        self.assertEqual(status, 200)
        self.assertTrue(joined["connected"])
        self.assertEqual(joined["companion"], "Nova")

        status, state = self._request("GET", "/world/state")
        self.assertEqual(status, 200)
        self.assertTrue(state["connected"])
        self.assertEqual(state["companion"]["name"], "Nova")
        self.assertGreaterEqual(state["latest_event_id"], joined["event_id"])

        status, left = self._request("POST", "/session/leave", {})
        self.assertEqual(status, 200)
        self.assertFalse(left["connected"])

        status, state_after = self._request("GET", "/world/state")
        self.assertEqual(status, 200)
        self.assertFalse(state_after["connected"])

    def test_chat_send_validation_and_delivery(self) -> None:
        status, bad = self._request("POST", "/chat/send", {"message": "   "})
        self.assertEqual(status, 400)
        self.assertFalse(bad["ok"])

        status, ok = self._request("POST", "/chat/send", {"message": "Heading to the furnace."})
        self.assertEqual(status, 200)
        self.assertTrue(ok["delivered"])
        self.assertEqual(ok["message"], "Heading to the furnace.")

        _, state = self._request("GET", "/world/state")
        self.assertEqual(state["chat_count"], 1)

    def test_events_wait_timeout_returns_opportunity_snapshot(self) -> None:
        start = time.monotonic()
        status, data = self._request("GET", "/events/wait?since_id=0&timeout=0.3", timeout=3.0)
        elapsed = time.monotonic() - start

        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertEqual(data["events"], [])
        self.assertTrue(data["timed_out"])
        self.assertEqual(data["woke_by"], "timeout")
        self.assertIn("opportunity_snapshot", data)
        self.assertGreaterEqual(elapsed, 0.25)

    def test_events_wait_wakes_immediately_on_injected_event(self) -> None:
        result_holder: dict[str, Any] = {}

        def waiter() -> None:
            t0 = time.monotonic()
            status, payload = self._request("GET", "/events/wait?since_id=0&timeout=5", timeout=8.0)
            result_holder["elapsed"] = time.monotonic() - t0
            result_holder["status"] = status
            result_holder["payload"] = payload

        t = threading.Thread(target=waiter, daemon=True)
        t.start()
        time.sleep(0.15)

        status, injected = self._request(
            "POST",
            "/_poc/events",
            {"type": "chat_message", "payload": {"sender": "Owner", "message": "wake up"}},
        )
        self.assertEqual(status, 201)
        t.join(timeout=3.0)

        self.assertEqual(result_holder["status"], 200)
        self.assertLess(result_holder["elapsed"], 2.0)
        payload = result_holder["payload"]
        self.assertFalse(payload["timed_out"])
        self.assertEqual(payload["woke_by"], "event")
        self.assertEqual(len(payload["events"]), 1)
        self.assertEqual(payload["events"][0]["id"], injected["event"]["id"])
        self.assertEqual(payload["events"][0]["payload"]["message"], "wake up")

    def test_events_wait_since_id_returns_already_available(self) -> None:
        _, ev1 = self._request("POST", "/_poc/events", {"type": "ping", "payload": {"n": 1}})
        _, ev2 = self._request("POST", "/_poc/events", {"type": "ping", "payload": {"n": 2}})

        status, data = self._request(
            "GET",
            f"/events/wait?since_id={ev1['event']['id']}&timeout=5",
            timeout=2.0,
        )
        self.assertEqual(status, 200)
        self.assertEqual(data["woke_by"], "already_available")
        self.assertFalse(data["timed_out"])
        self.assertEqual([e["id"] for e in data["events"]], [ev2["event"]["id"]])

    def test_poc_events_blocks_proxied_requests(self) -> None:
        status, data = self._request(
            "POST",
            "/_poc/events",
            {"type": "chat_message", "payload": {"message": "should fail"}},
            extra_headers={"X-Forwarded-For": "203.0.113.10"},
        )
        self.assertEqual(status, 403)
        self.assertFalse(data["ok"])

    def test_unknown_route_returns_404(self) -> None:
        status, data = self._request("GET", "/does/not/exist")
        self.assertEqual(status, 404)
        self.assertFalse(data["ok"])


if __name__ == "__main__":
    unittest.main()
