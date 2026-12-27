# Aurelia Phase 0 Bridge Mock

Zero-dependency Python 3 HTTP mock used to validate:

1. Tailscale Funnel HTTPS reachability and latency to a local server.
2. Muse Custom Connector (`muse.ai`) OpenAPI 3.0.3 import, Sentinel approval, and `X-Muse-Api-Key` auth.
3. `GET /events/wait` long-polling stability (5s, 15s, 20s, 25s) and immediate wake-up on injected events.

## Files

| File | Purpose |
|---|---|
| `server.py` | Local `ThreadingHTTPServer` implementing the minimal PoC subset |
| `openapi.yaml` | OpenAPI 3.0.3 schema for Muse Custom Connector + Sentinel import |
| `inject_event.py` | Local CLI helper that calls `POST /_poc/events` to wake `/events/wait` |
| `test_mock.py` | Automated offline `unittest` suite |

## 1. Run Offline Tests

From the repository root:

```powershell
python -I -m unittest discover -s poc/bridge-mock -p "test_*.py" -v
```

## 2. Start the Mock Server

Generate a temporary API key and start the server on `127.0.0.1:8765`:

```powershell
$env:MUSE_API_KEY = python -c "import secrets; print(secrets.token_urlsafe(24))"
Write-Host "API Key: $env:MUSE_API_KEY"
python -I poc/bridge-mock/server.py --port 8765
```

Leave this terminal open so you can watch structured JSON logs (`http_request`, `long_poll_start`, `elapsed_ms`, `client_disconnected`, `woke_by`).

## 3. Expose via Tailscale Serve (or Funnel)

In a second terminal:

```powershell
tailscale serve --bg 8765
tailscale serve status
```

*(If Muse connects from outside your tailnet instead, use `tailscale funnel --bg 8765`.)*

Copy your HTTPS URL (for example `https://your-pc.your-tailnet.ts.net`).

Verify reachability and auth enforcement:

```powershell
$BASE = "https://your-pc.your-tailnet.ts.net"
curl.exe -i "$BASE/health"
curl.exe -i "$BASE/world/state"
curl.exe -i -H "X-Muse-Api-Key: $env:MUSE_API_KEY" "$BASE/world/state"
```

Expected results:
- `GET /health` -> `200 OK`
- `GET /world/state` without key -> `401 Unauthorized`
- `GET /world/state` with `X-Muse-Api-Key` -> `200 OK`

When you finish testing, turn off the proxy:

```powershell
tailscale serve --https=443 off
```

## 4. Connect Muse Custom Connector (`muse.ai`)

1. Copy `poc/bridge-mock/openapi.yaml` and replace `https://<your-machine>.<your-tailnet>.ts.net` with your real Tailscale Funnel URL.
2. In Muse (`muse.ai`), add a **Custom Connector** using that OpenAPI 3.0.3 schema.
3. Configure header authentication:
   - Header name: `X-Muse-Api-Key`
   - Value: the `$env:MUSE_API_KEY` generated in step 2.
4. Confirm whether Sentinel approves the connector cleanly and note any schema or auth adjustments required.

## 5. Live Test Checklist

Ask Muse to call the connector endpoints in sequence while watching `server.py` logs:

1. `joinSession` (`POST /session/join`) — record latency.
2. `getWorldState` (`GET /world/state`) — record latency.
3. `sendChatMessage` (`POST /chat/send`) — record latency.
4. `waitForEvents` (`GET /events/wait`) timeout sweep:
   - `since_id=0, timeout=5`
   - `since_id=0, timeout=15`
   - `since_id=0, timeout=20`
   - `since_id=0, timeout=25`
   Note whether each completes cleanly with `timed_out: true` or drops/times out early.
5. `waitForEvents` wake-up test:
   - Ask Muse to call `waitForEvents` with `since_id=<latest_event_id>` and `timeout=25`.
   - As soon as `long_poll_start` appears in the server log, run in another terminal:

   ```powershell
   python -I poc/bridge-mock/inject_event.py --type chat_message --sender Owner --message "Live wake-up test"
   ```

   - Confirm `server.py` logs `woke_by: "event"` and Muse receives the message immediately.

Record all measurements in `poc/results.md`.
