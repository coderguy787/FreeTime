# Memory contract (schema v2)

This document is the authoritative behavioural contract between the defender,
the importer and the durable database. Changes that violate it are bugs.

## 1. Location and ownership

- Data lives only in `HONEYBOOM_MEMORY_DIR` (default
  `/home/furrmin/honeypot-memory`), **outside** the code tree.
- The code tree stores tooling and logs only. It must remain safe to delete and
  re-deploy without losing state.
- The importer never auto-creates a missing database. `sync` fails loudly if
  the DB is absent; `init` is the only command that creates one, and it is for
  fresh installs.
- `sync`, `backup`, `unblock`, `archive-log` and schema writes preserve the
  owner/group of the durable directory even when run as root.

## 2. Schema v2

| Table | Meaning |
|-------|---------|
| `meta` | Schema and importer metadata. `PRAGMA user_version` mirrors it. |
| `files` | One row per log file: kind, offset, fingerprint, archived state. |
| `events` | Append-only imported log events (`UNIQUE(source_file,line_no,kind)`). |
| `blocks` | Immutable block history (`UNIQUE(source_file,line_no)`). |
| `unblocks` | Durable operator/expiry decisions. Never deleted by `sync`. |
| `ips` | Derived per-IP summary and `active` flag (safe to rebuild). |
| `active_ips` | Read-only view of `ips WHERE active = 1`. |

Schema upgrades are in-place and additive. A database written by newer tooling
is refused: the importer and the defender exit/skip rather than downgrade it.

### 2.1 Legacy (pre-v2) databases

A pre-v2 database is migrated in place by `sync`/`init`/`rebuild`/`unblock`/
`archive-log`; it is never recreated, truncated or dropped.

- Detection is by **shape**: `blocks` without a `ts` column, or no `ips` table
  while `blocked_ips`/`connections`/`attacks`/`source_files` exist.
- Before any DDL the migrator writes
  `backups/honeypot-pre-migration-<stamp>.db` with the SQLite backup API and
  aborts unless `PRAGMA integrity_check` returns `ok`.
- Colliding tables are renamed (`blocks` -> `legacy_blocks`,
  `unblocks` -> `legacy_unblocks`). Every legacy table is retained.
- History is copied into `blocks`, `unblocks`, `events` and `files`; legacy
  `source_files` offsets are preserved so the next `sync` only reads new bytes.
- Legacy `blocked_ips.active` is authoritative. Inactive IPs receive a durable
  unblock; an active IP is never activated against a newer durable unblock
  (a clearly-marked synthetic `legacy-state` block is used instead).
- `meta.legacy_v2_migrated_at` plus `PRAGMA user_version=2` make the migration
  idempotent; re-running `sync` does not migrate or copy twice.
- `meta.legacy_v2_expected_active` records the legacy active count so `verify`
  can warn if the rebuilt active set ever diverges.

## 3. Port scope

The only ports that may ever be firewalled are:

```
443,2121,2222,3001,3002,3003,3004,3005,3307,4444,6380,8080,8443,8888,9080
```

- Rules are limited to the `HONEYBOOM_DEFENDER` chain with a **single** INPUT
  jump.
- Every per-IP drop uses `-p tcp -m multiport --dports <scope>`.
- `25565/tcp` (Minecraft), `19132/udp` (Bedrock) and `24454/udp` (voice) are
  never filtered by the defender.
- The defender must not bind or reserve application ports. Protected ports are
  observed passively through `ss`/`netstat`.

## 4. Block / unblock semantics

1. A block is recorded in `blocks` and summarized in `ips`.
2. `active` is derived, never hand-edited: a block is active unless an unblock
   is at least as new as the newest block for that IP.
3. `unblocks` is durable across restarts and re-syncs.
4. An explicit unblock is never re-applied. Both `sync` and the defender check
   `state.json.unblocked_ips` before resurrecting a block.
5. Expiry removes the live rule **and** records a durable unblock with reason
   `block expired`.
6. Shutdown teardown removes rules without recording unblocks.

## 5. Log ingestion

- Ingestion is byte-offset based and idempotent. Re-running `sync` imports
  nothing twice.
- IPs are normalized before storage: IPv4-mapped IPv6 (`::ffff:1.2.3.4`)
  becomes `1.2.3.4`; `::1`/`localhost` become `127.0.0.1`.
- A replaced or truncated file is detected by `(dev, inode, size, mtime,
  first-4KiB fingerprint)`. Existing rows are re-keyed to
  `<name>-archived-<stamp><ext>`, `files.archived = 1`, and the new file is
  imported from line 1. No duplicate rows are produced.
- `defender.log` is intentionally skipped (it is a human console log and
  duplicates structured JSONL).

## 6. Derived files

`sync` atomically writes (temp file + rename):

- `state.json` — schema version, counts, active IPs, **unblocked IPs**, ports,
  sync metadata. The defender hydrates from this file.
- `state-summary.json` — compact status (ports, counts, last sync).
- `active_blocks.txt` — one active IP per line.
- `active_blocks.iptables` — reviewable rule list for the 15-port scope.

These files are regenerable. They are not the source of truth.

## 7. Verification

`verify` must exit 0 on a healthy DB and check at least:

- schema version compatibility;
- `unblocks` integrity and active-state agreement;
- file offsets do not exceed file size;
- no duplicate `(source_file, line_no, kind)` events;
- state files agree with the database.

`upgrade-check.sh` is read-only with respect to the DB and must never create or
modify it. It fails (exit 1) on contract violations and warns on
environment-only gaps (no nginx/iptables in a dev sandbox).
