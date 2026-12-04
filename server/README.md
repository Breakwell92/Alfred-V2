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
| `GOOGLE_CLIENT_ID` | none | Gmail (optional): OAuth client ID, see [Gmail](#gmail) |
| `GOOGLE_CLIENT_SECRET` | none | Gmail (optional): OAuth client secret |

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

## Tools

Alfred reaches these over MCP at `/mcp`:

- System: `ping`
- Lists: `list_lists`, `create_list`, `add_item`, `list_items`, `complete_item`, `remove_item`
- People: `add_person`, `update_person`, `find_person`, `list_people`, `add_gift_idea`, `list_gift_ideas`, `mark_gift_bought`
- Facts: `remember_fact`, `recall_fact`, `forget_fact`, `list_facts`
- Reminders: `add_reminder`, `list_reminders`, `cancel_reminder`, `snooze_reminder`, `upcoming_birthdays`
- Gmail: `list_emails`, `read_email`, `reply_email`, `send_email`, and the hidden `preview_email`. The two send tools are marked `_meta: {"alfred/requiresConfirmation": true}`, so the phone reads the email back and sends only after Dan says yes. `preview_email` (marked `"alfred/hidden": true`) is never offered to Claude; the phone calls it to build that read-back.

## Gmail

Alfred reads and sends Dan's Gmail through the server. Until it is set up, the Gmail tools answer "Gmail isn't connected. Run google-login on the Mac."

### Google Cloud (once)

1. In [Google Cloud Console](https://console.cloud.google.com/), create a project (e.g. "Alfred") and turn on the **Gmail API** (APIs & Services → Library → Gmail API → Enable).
2. Google Auth Platform → **Branding**: fill in the app name and your email. **Audience**: user type **External**, then **Publish app** so its status is **In production**. (In "Testing" the sign-in expires after 7 days. There's no need to submit for verification.)
3. Google Auth Platform → **Data Access** → Add or remove scopes: add `https://www.googleapis.com/auth/gmail.readonly` and `https://www.googleapis.com/auth/gmail.send`.
4. Google Auth Platform → **Clients** → Create client → Application type **Desktop app**. Copy the client ID and secret.
5. Put them in `server/.env`:

   ```sh
   GOOGLE_CLIENT_ID=<client id>
   GOOGLE_CLIENT_SECRET=<client secret>
   ```

### Sign in (once, and again if Google ever drops the sign-in)

Build the release binary, then from `server/`:

```sh
./target/release/alfred-server google-login
```

A browser window opens on the Mac. Choose your Google account. Google warns "Google hasn't verified this app": click **Advanced** → **Go to Alfred (unsafe)** (it's your own app), then allow both Gmail permissions. The terminal prints "Gmail connected as <your address>." The refresh token is stored in the server's database (never synced to the phone, never logged). Running `google-login` again replaces it.

Restart the server after setting the `.env` keys (the sign-in itself doesn't need a restart).

What Alfred can do:

- `list_emails`: unread mail in the Primary inbox from the last 3 days (at most 10), or any Gmail search ("from:kate", "subject:invoice").
- `read_email`: one email as plain text, cut to about 2,000 characters.
- `reply_email` / `send_email`: plain text from your address, only after you say yes to the read-back. A reply stays in the same thread. `send_email` needs an email address; Alfred gets one from your contacts or from an email it has read.

## Updating the server

1. Stop the running server.
2. `git pull`
3. `cd server && cargo run --release`

Migrations run on start, and `data/alfred.db` is kept, so your lists, people and facts survive. M3 adds new tables, so an M2 server must be updated before the app can sync people or facts.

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
