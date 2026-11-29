# FreeTime

FreeTime is a self-hosted messaging and file sharing platform. Each person keeps
their own files on their own device; the master server only coordinates accounts,
groups and message delivery. Nothing is stored centrally unless you choose to
host it there.

## How it works

### Your files stay yours

Instead of uploading everything to a server, FreeTime treats each client as the
source of truth for the files that belong to that user. The master server stores
account data, group membership and message metadata, but the actual media lives
on the device that created it. When someone opens a file, it is fetched from the
owner's client over the peer network, not from a central store.

### Groups

A group is a shared space between members. The server keeps the member list and
the message history for the group, while files shared inside the group are still
served from the member who posted them. Invites work through short codes or
links, and a group can be joined from the Android app or the Linux desktop
client.

### What changed in v1.3

Version 1.2 was the first public release. v1.3 focuses on stability and safety:

- Cleaner open source layout, with secrets and local data removed from the tree.
- Example configuration files (`.env.example`, Firebase and Google services
  templates) so a new deployment can be set up without leaking private keys.
- Refreshed Android and Linux clients, shipped as `FreeTimeAPP1.3.apk`,
  `FreeTime1.3.AppImage` and `FreeTime1.3.exe`.
- Tighter handling of account data and group invites.

## Repository layout

- `main-server/` - the master server (Node.js).
- `linux/` - the Linux desktop client (Python/TUI).
- `android/` - the Android app (Kotlin).
- `release/` - prebuilt client binaries for v1.3.

## Getting started

1. Copy `main-server/config/.env.example` to `main-server/config/.env` and
   fill in your own values.
2. Install MongoDB and create the application user.
3. Run `npm install` inside `main-server/`, then start the server.
4. Build or run the clients from `linux/` and `android/`.

See the guides inside `main-server/` for deployment details.
