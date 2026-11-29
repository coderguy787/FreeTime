# Upgrading / replacing the code tree

Goal: replace `/home/furrmin/master-server` with this tree **without** losing
`/home/furrmin/honeypot-memory/honeypot.db`, and without resurrecting IPs that
were explicitly unblocked.

> Never delete, move, truncate or recreate `/home/furrmin/honeypot-memory`.
> Never run `init` on that directory unless it is a genuinely fresh install.

## 0. Deployment-specific files (do not overwrite)

When copying this tree over a live deployment, preserve these files from the
running box:

```
defender/config.js                 # operator thresholds/whitelist
defender/honeypot_log_config.json  # log retention
start-all.sh, stop-all.sh          # process management
config/.env                        # ports/secrets
config.js                          # app ports
nginx-freetime-api.conf            # only if locally customised
```

The shipped `defender/config.js` must keep the real ports: API `8443`, admin
`3001`, websocket `8080`, peer `9080`, call `3002`, messaging `3003`, polling
`3004`, peerManager `3005`, plus public `443`.

## 1. Pre-flight snapshot (while the old tree still exists)

```bash
cd /home/furrmin/master-server

# Refuses to run while the defender is up.
./honeypot-memory/snapshot-before-update.sh

# Optional: a tar of the tooling with checksums.
./honeypot-memory/make-code-snapshot.sh
```

`snapshot-before-update.sh` performs a read-mostly `sync`, a consistent DB
backup under `honeypot-memory/backups/`, and archives oversized/rotated logs.
It does not drop or recreate the database.

## 2. Stop only the defender

```bash
sudo ./defender.sh --stop          # or: sudo defender/stop.sh
# Leave the application processes untouched.
```

Do not stop or restart the app to migrate memory.

## 3. Replace the tree

```bash
sudo rsync -a --delete \
  --exclude 'honeypot-memory/' \
  --exclude 'defender/logs/' \
  --exclude 'defender/config.js' \
  --exclude 'defender/honeypot_log_config.json' \
  --exclude 'start-all.sh' --exclude 'stop-all.sh' \
  --exclude 'config/.env' --exclude 'config.js' \
  /path/to/new/master-server/ /home/furrmin/master-server/
```

If you are replacing by delete-and-copy instead of rsync, keep the excludes
above and **never** include `/home/furrmin/honeypot-memory` in the delete set.

## 4. Ensure schema + tooling

```bash
cd /home/furrmin/master-server

# Only on a fresh install:
# python3 honeypot-memory/honeypot_memory.py init

# Existing install: migrate in place (legacy/v1 -> v2), import new log lines.
python3 honeypot-memory/honeypot_memory.py sync
python3 honeypot-memory/honeypot_memory.py verify; echo exit=$?
```

`sync` refuses a database newer than the tooling and never creates a missing DB.
If it reports a missing database, restore the backup — do not `init`.

### Automatic legacy -> v2 migration

`sync` (and `rebuild`, `unblock`, `archive-log`) call `_ensure_schema()`, which
detects the pre-v2 layout by **table/column shape**, not only by
`meta.schema_version`. It treats a DB as legacy when either:

- `blocks` exists but has no `ts` column, or
- `ips` is absent and any of `blocked_ips` / `connections` / `attacks` /
  `source_files` exist.

Before any schema change the migrator writes a consistent SQLite backup to

```
/home/furrmin/honeypot-memory/backups/honeypot-pre-migration-<stamp>.db
```

and runs `PRAGMA integrity_check` on it. If the check fails, the migration
aborts and the live DB is left untouched. After a successful copy the migrator
sets `PRAGMA user_version=2`, `meta.schema_version='2'` and
`meta.legacy_v2_migrated_at`, then rebuilds `ips` and rewrites the state files.
Running `sync` again is a no-op (idempotent) because of that marker.

What is preserved:

- every legacy table is **renamed**, never dropped: `blocks` -> `legacy_blocks`,
  `unblocks` -> `legacy_unblocks`, and all other legacy tables stay as-is;
- block/unblock/event history is copied into the v2 tables (see
  `MEMORY_CONTRACT.md`);
- the legacy `blocked_ips.active` set is authoritative: active IPs stay active
  and explicitly inactive IPs get a durable unblock so a later re-import cannot
  resurrect them.

Inspect the backup and marker after migrating:

```bash
ls -la /home/furrmin/honeypot-memory/backups/honeypot-pre-migration-*.db
python3 honeypot-memory/honeypot_memory.py stats
python3 - <<'PY'
import sqlite3
c = sqlite3.connect('/home/furrmin/honeypot-memory/honeypot.db')
print(c.execute("select value from meta where key='legacy_v2_migrated_at'").fetchone())
print(c.execute("pragma integrity_check").fetchone()[0])
PY
```

## 5. Pre-flight check

```bash
HONEYPOT_SERVER_DIR=/home/furrmin/master-server \
  ./honeypot-memory/upgrade-check.sh; echo exit=$?
```

Expected: `SAFE TO START` and `exit=0`.

- `WARN` for missing nginx/iptables on a dev box is acceptable.
- `FAIL` means do not start; fix the item first.
- To repair tooling drift only: `./honeypot-memory/upgrade-check.sh --fix`
  (restores files from `tooling-v2/`; it never touches the DB).
  `--fix` refuses to copy a `tooling-v2/honeypot_memory.py` that does not
  advertise `LEGACY_MIGRATION_VERSION`, so an old importer can never overwrite
  the live one and silently skip the legacy migration.

The check can be run either from the code tree
(`/home/furrmin/master-server/honeypot-memory/`) or from the durable folder
(`/home/furrmin/honeypot-memory/`). When it runs from the durable folder it
derives the code tree from `../master-server`; a directory is only treated as
the memory dir when it actually contains `honeypot.db`. Override either with
`HONEYPOT_SERVER_DIR` / `HONEYBOOM_MEMORY_DIR`.

## 6. Start and confirm

```bash
sudo ./defender.sh --start
sudo ./defender.sh --status
```

The defender will:

1. read the DB schema and refuse a newer one;
2. `sync` new log lines;
3. hydrate `state.json` (active + durably unblocked IPs);
4. rebuild only `HONEYBOOM_DEFENDER` from `active = 1`, scoped to the 15 ports.

Confirm the scope (root):

```bash
sudo iptables -S HONEYBOOM_DEFENDER | head
sudo iptables -S OUTPUT | grep DROP || echo "no OUTPUT drops"
```

Check that a durable unblock survived:

```bash
python3 honeypot-memory/honeypot_memory.py list-active
# the unblocked IP must NOT be listed
```

## 7. Rollback

1. Stop the defender.
2. Restore the code tree from the previous snapshot.
3. Restore the DB backup only if the new tooling migrated it and you must
   downgrade: `honeypot_memory.py` refuses newer schemas by design.
4. Start the old defender, then run `verify`.

## Environment-specific items verified on the live server only

These cannot be exercised in a sandbox and must be checked on the box:

- real `iptables`/`ip6tables` rules and persistence in `/etc/iptables/`;
- UFW/fail2ban interaction (the defender owns `HONEYBOOM_DEFENDER` only);
- `/etc/nginx/sites-available/freetime-api` (shipped template is checked, the
  installed copy may be customised);
- the live `/home/furrmin/honeypot-memory/honeypot.db` contents and ownership;
- actual application listeners on `443`, `8443`, `3001-3005`, `8080`, `9080`.

`upgrade-check.sh` runs the same checks read-only against the live paths when
executed there.
