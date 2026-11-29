# Honeypot memory (schema v2)

Durable attacker and block memory for the FreeTime server defender.

The database lives **outside the code tree**:

```
/home/furrmin/honeypot-memory/honeypot.db          # authoritative data
/home/furrmin/honeypot-memory/state.json           # hydrated view for the defender
/home/furrmin/honeypot-memory/state-summary.json   # small status view
/home/furrmin/honeypot-memory/active_blocks.iptables
/home/furrmin/honeypot-memory/backups/             # `backup` snapshots
```

The code tree (`/home/furrmin/master-server`) contains only tooling and logs.
Deleting and re-deploying the code tree must never destroy block history, and
must never resurrect an IP that an operator explicitly unblocked.

## Files

| File | Purpose |
|------|---------|
| `honeypot_memory.py` | Schema v2 importer, verifier and CLI (authoritative). |
| `restore-firewall.sh` | Rebuild `HONEYBOOM_DEFENDER` from `active = 1` rows. |
| `upgrade-check.sh` | Read-only pre-flight check (7 sections). `--fix` restores tooling drift. |
| `snapshot-before-update.sh` | Sync + backup + archive logs before replacing the code tree. |
| `make-code-snapshot.sh` | Tar the tooling into `honeypot-code-<stamp>.tar.gz` + checksums. |
| `schema.sql` | Generated schema v2 SQL (`emit-schema`). |
| `tooling-v2/` | Canonical copies used by `upgrade-check.sh --fix`. |
| `README.md`, `MEMORY_CONTRACT.md`, `UPGRADE.md` | This documentation set. |

## Quick start

```bash
# Fresh install only: create the database. Never run this to "fix" an
# existing DB and never let a missing DB be auto-created.
sudo -u furrmin python3 honeypot-memory/honeypot_memory.py init

# Import new log lines and rebuild derived state (safe to re-run).
python3 honeypot-memory/honeypot_memory.py sync

# Read-only health check.
python3 honeypot-memory/honeypot_memory.py verify

# Pre-flight before starting the defender.
HONEYPOT_SERVER_DIR=/home/furrmin/master-server \
  ./honeypot-memory/upgrade-check.sh
```

The defender runs `initialize()` on startup: schema check → `sync` → hydrate
`state.json` → `restore-firewall.sh`. It never creates, truncates or drops the
database.

## Environment variables

| Variable | Default | Meaning |
|----------|---------|---------|
| `HONEYBOOM_MEMORY_DIR` | `/home/furrmin/honeypot-memory` | Durable directory (DB + state). |
| `HONEYPOT_DB` | `$HONEYBOOM_MEMORY_DIR/honeypot.db` | Explicit DB path override. |
| `HONEYPOT_SERVER_DIR` | parent of `honeypot-memory/` | Code tree containing `defender/logs`. |
| `HONEYPOT_LOG_DIR` | `$HONEYPOT_SERVER_DIR/defender/logs` | Log directory to import. |
| `HONEYBOOM_PORTS` | 15-port contract list | Multiport scope (max 15, game/voice refused). |

Use `HONEYBOOM_MEMORY_DIR=/tmp/test-mem` for dry runs and tests. Do not point it
at the live directory while the defender is running.

## CLI

| Command | Effect |
|---------|--------|
| `init` | Create (fresh install only) or migrate the schema in place (legacy/v1 → v2, no data loss). |
| `sync [--quiet]` | Migrate legacy/v1 in place if needed, import new log bytes, rebuild `ips`/state files. |
| `rebuild` | Recompute `ips.active` from `blocks`/`unblocks` only. |
| `verify` | Read-only integrity and consistency check. Exit 1 on failure. |
| `stats` | JSON summary (counts, ports, DB path). |
| `status` | Human-readable summary. |
| `ports` | Print the multiport scope. |
| `list-active` | Print active IPs, one per line. |
| `check-files` | Report replaced/truncated/unimported log files. |
| `unblock <ip> [--reason TEXT]` | Record a durable unblock. |
| `archive-log <file>` | Import then move a log out of the scan path. |
| `backup [--out FILE] [--label TEXT]` | Consistent SQLite backup (online backup API). |
| `schema-version` | Print the database schema version. |
| `emit-schema [--write]` | Print or write `schema.sql`. |

## Firewall scope

Blocking is per-attacker and scoped to exactly these 15 TCP ports:

```
443,2121,2222,3001,3002,3003,3004,3005,3307,4444,6380,8080,8443,8888,9080
```

Rules are always:

```
-A HONEYBOOM_DEFENDER -s <ip> -p tcp -m multiport --dports <15 ports> -j DROP
```

Never `-s <ip> -j DROP`, never `OUTPUT -d <ip> -j DROP`, and never the
game/voice ports `25565/tcp`, `19132/udp`, `24454/udp`.

## Safety rules

1. Never drop, truncate or recreate `honeypot.db`.
2. Never create an empty DB to silence a "missing database" error.
3. A restart is **not** an unblock. An explicit unblock is durable.
4. `sync` is append-only; re-running it is safe and idempotent. A legacy DB is
   migrated automatically after a verified backup; legacy tables are retained.
5. Keep the durable directory out of the code tree and back it up.
6. Run the defender as root, but never let it bind application ports.

See `MEMORY_CONTRACT.md` for the invariants and `UPGRADE.md` for the
delete-and-replace procedure.
