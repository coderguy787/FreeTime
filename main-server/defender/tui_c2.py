#!/usr/bin/env python3
"""
C2 / defender activity console (curses, stdlib only).

A lightweight multi-panel dashboard for the data the defender writes:

  Threats   defender/logs/attacks/*.jsonl
  Blocks    defender/logs/blocks/*.jsonl  (+ durable memory summary)
  Shells    defender/logs/shells/*.jsonl
  Commands  defender/logs/shells/command_log.jsonl

Keys: Tab next panel, r refresh, q quit. Auto-refreshes once per second.

This is read-only: it never starts the defender, never talks to iptables and
never writes the memory database.
"""

import curses
import json
import os
import re
import time
from pathlib import Path

REFRESH_MS = 1000
MAX_ROWS = 500

LOG_DIR = Path(os.environ.get(
    "HONEYPOT_LOG_DIR",
    Path(__file__).resolve().parent / "logs",
))
MEMORY_DIR = Path(os.environ.get("HONEYBOOM_MEMORY_DIR", "/home/furrmin/honeypot-memory"))

IP_MAPPED = re.compile(r"^::ffff:(\d{1,3}(?:\.\d{1,3}){3})$")
PANELS = ("Threats", "Blocks", "Shells", "Commands")


def normalize_ip(value):
    if not isinstance(value, str):
        return value
    value = value.strip()
    match = IP_MAPPED.match(value)
    if match:
        return match.group(1)
    if value in ("::1", "localhost"):
        return "127.0.0.1"
    return value


def read_jsonl(path, limit=MAX_ROWS):
    rows = []
    try:
        with open(path, "rb") as fh:
            lines = fh.readlines()[-limit:]
    except OSError:
        return rows
    for raw in lines:
        try:
            obj = json.loads(raw.decode("utf-8", "replace"))
        except (ValueError, UnicodeDecodeError):
            continue
        if isinstance(obj, dict):
            rows.append(obj)
    return rows


def collect(directory, limit=MAX_ROWS):
    rows = []
    if not directory.is_dir():
        return rows
    for path in sorted(directory.glob("*.jsonl"))[-8:]:
        rows.extend(read_jsonl(path, limit))
    return rows[-limit:]


def pick(obj, *names, default=""):
    for name in names:
        if name in obj and obj[name] not in (None, ""):
            return obj[name]
    return default


def fmt_ts(value):
    text = str(value or "")
    return text.replace("T", " ")[:19]


def memory_summary():
    path = MEMORY_DIR / "state-summary.json"
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}


def threat_rows():
    out = []
    for row in collect(LOG_DIR / "attacks"):
        ip = normalize_ip(str(pick(row, "ip", "sourceIP", default="")))
        out.append((
            fmt_ts(pick(row, "timestamp", "ts")),
            ip,
            str(pick(row, "type", "attackType", default="?")),
            str(pick(row, "severity", default="")),
            str(pick(row, "service", default="")),
            str(pick(row, "data", "details", "path", default=""))[:80],
        ))
    return out


def block_rows():
    out = []
    for row in collect(LOG_DIR / "blocks"):
        ip = normalize_ip(str(pick(row, "ip", default="")))
        out.append((
            fmt_ts(pick(row, "timestamp", "ts")),
            ip,
            str(pick(row, "reason", default="")),
            str(pick(row, "event", "action", default="block")),
        ))
    return out


def shell_rows():
    out = []
    for row in collect(LOG_DIR / "shells"):
        ip = normalize_ip(str(pick(row, "ip", default="")))
        out.append((
            fmt_ts(pick(row, "timestamp", "ts", "connectedAt")),
            ip,
            str(pick(row, "hostname", default="unknown")),
            str(pick(row, "os_type", "os", default="unknown")),
        ))
    return out


def command_rows():
    out = []
    for row in read_jsonl(LOG_DIR / "shells" / "command_log.jsonl"):
        ip = normalize_ip(str(pick(row, "ip", default="")))
        out.append((
            fmt_ts(pick(row, "timestamp", "ts")),
            ip,
            str(pick(row, "command", "cmd", "line", default=""))[:100],
        ))
    return out


class Console:
    def __init__(self):
        self.panel = 0
        self.running = True
        self.scroll = 0

    def draw(self, stdscr):
        stdscr.erase()
        height, width = stdscr.getmaxyx()
        if height < 8 or width < 40:
            stdscr.addstr(0, 0, "Terminal too small")
            stdscr.refresh()
            return

        mem = memory_summary()
        title = " C2 / DEFENDER CONSOLE "
        stdscr.addstr(0, max(0, (width - len(title)) // 2), title,
                      curses.A_BOLD | curses.color_pair(1))

        status = (
            f" tracked={mem.get('tracked_ips', '?')}"
            f" active={mem.get('active', '?')}"
            f" events={mem.get('events', '?')}"
            f" unblocks={mem.get('unblocks', '?')}"
            f" schema=v{mem.get('schema_version', '?')}"
        )
        stdscr.addstr(1, 0, status[:width - 1], curses.color_pair(2))

        x = 0
        for i, name in enumerate(PANELS):
            label = f" {name} "
            attr = curses.A_REVERSE if i == self.panel else curses.A_DIM
            if x + len(label) < width:
                stdscr.addstr(2, x, label, attr)
            x += len(label) + 1

        rows = self.rows()
        header_y = 3
        body_y = 4
        stdscr.addstr(header_y, 1, self.header()[:width - 2], curses.A_BOLD)

        visible = max(1, height - body_y - 2)
        if self.scroll > max(0, len(rows) - visible):
            self.scroll = max(0, len(rows) - visible)

        for offset in range(visible):
            index = self.scroll + offset
            if index >= len(rows):
                break
            line = self.format_row(rows[index])[:width - 2]
            attr = curses.A_NORMAL
            if self.panel == 0 and "critical" in line.lower():
                attr = curses.color_pair(3)
            stdscr.addstr(body_y + offset, 1, line, attr)

        footer = (
            f" {len(rows)} rows | app 8443,3001-3005,8080,9080"
            " | honeypot ports scoped; game/voice never filtered"
            " | Tab: next | j/k: scroll | r: refresh | q: quit "
        )
        stdscr.addstr(height - 1, 0, footer[:width - 1], curses.A_REVERSE)
        stdscr.refresh()

    def rows(self):
        if self.panel == 0:
            return threat_rows()[::-1]
        if self.panel == 1:
            return block_rows()[::-1]
        if self.panel == 2:
            return shell_rows()[::-1]
        return command_rows()[::-1]

    def header(self):
        return {
            0: f"{'TIME':<19} {'IP':<15} {'TYPE':<18} {'SEV':<9} {'SVC':<14} DETAIL",
            1: f"{'TIME':<19} {'IP':<15} {'REASON':<30} EVENT",
            2: f"{'TIME':<19} {'IP':<15} {'HOSTNAME':<24} OS",
            3: f"{'TIME':<19} {'IP':<15} COMMAND",
        }[self.panel]

    def format_row(self, row):
        parts = [str(cell) for cell in row]
        if self.panel == 0:
            return f"{parts[0]:<19} {parts[1]:<15} {parts[2]:<18} {parts[3]:<9} {parts[4]:<14} {parts[5]}"
        if self.panel == 1:
            return f"{parts[0]:<19} {parts[1]:<15} {parts[2]:<30} {parts[3]}"
        if self.panel == 2:
            return f"{parts[0]:<19} {parts[1]:<15} {parts[2]:<24} {parts[3]}"
        return f"{parts[0]:<19} {parts[1]:<15} {parts[2]}"

    def key(self, ch):
        if ch in (ord("q"), ord("Q"), 27):
            self.running = False
        elif ch == 9:
            self.panel = (self.panel + 1) % len(PANELS)
            self.scroll = 0
        elif ch in (ord("j"), curses.KEY_DOWN):
            self.scroll += 1
        elif ch in (ord("k"), curses.KEY_UP):
            self.scroll = max(0, self.scroll - 1)
        elif ch in (ord("g"), curses.KEY_HOME):
            self.scroll = 0
        elif ch in (ord("G"), curses.KEY_END):
            self.scroll = 10 ** 9
        elif ch in (ord("r"), ord("R")):
            pass

    def run(self, stdscr):
        curses.curs_set(0)
        curses.start_color()
        curses.use_default_colors()
        curses.init_pair(1, curses.COLOR_CYAN, -1)
        curses.init_pair(2, curses.COLOR_GREEN, -1)
        curses.init_pair(3, curses.COLOR_RED, -1)
        stdscr.nodelay(True)
        stdscr.timeout(250)
        last = 0.0
        while self.running:
            now = time.time()
            if now - last >= REFRESH_MS / 1000.0:
                self.draw(stdscr)
                last = now
            try:
                ch = stdscr.getch()
            except curses.error:
                ch = -1
            if ch != -1:
                self.key(ch)


def main():
    try:
        curses.wrapper(Console().run)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
