# Alfred server

Private Rust server holding Dan's lists. Serves MCP and REST to the phone. Listens on loopback only; Tailscale provides the HTTPS front door.

## Build and run

```sh
cd server
cp .env.example .env     # then set ALFRED_TOKEN
chmod 600 .env
cargo run --release
```

Config comes from `.env` (git-ignored):

| Variable | Default | Meaning |
|---|---|---|
| `ALFRED_BIND` | `127.0.0.1:8787` | Listen address (keep it on loopback) |
| `ALFRED_TOKEN` | none, required | Bearer token, at least 32 characters |
| `ALFRED_DATABASE` | `data/alfred.db` | SQLite file; the folder is created if missing |

Generate a token with:

```sh
openssl rand -hex 32
```

Every route except `GET /health` needs `Authorization: Bearer <token>`. A missing or wrong token gets 401 with an empty body. The token is never logged.

Check it: `curl http://127.0.0.1:8787/health` prints `ok`.

## Check it with the MCP Inspector

With the server running:

```sh
npx @modelcontextprotocol/inspector
```

1. Set the transport to **Streamable HTTP** and the URL to `http://127.0.0.1:8787/mcp`.
2. Add the header `Authorization: Bearer <token>` (the token from `.env`).
3. Connect, open the Tools tab, and call `ping`. It returns `pong`.

Without the header, the connection is rejected with 401.

## Tailscale

1. Install Tailscale on the Mac and on the phone, and sign both into the same tailnet.
2. On the Mac, with the server running: `tailscale serve --bg 8787`.
3. The server is now at `https://<mac>.<tailnet>.ts.net` for your tailnet only, with a valid certificate. Put that URL and the token in the app's Settings.

Never use `tailscale funnel` — it makes the server public.

Use the full `<mac>.<tailnet>.ts.net` name in Alfred; the short MagicDNS name fails the HTTPS certificate check.

The server is unreachable while the Mac sleeps or Tailscale is off. The app copes with this.

## Moving to Linux

Build for Linux (or on it), then copy three things to the new machine: the `alfred-server` binary, the `.env` file and the database file (`data/alfred.db`). Run the binary from the folder holding `.env`. A systemd unit or Dockerfile can be added then.

## Tests

```sh
cargo test && cargo clippy --all-targets -- -D warnings && cargo fmt --check
```
