# FreeTime for Linux

A Tkinter desktop client for FreeTime, styled after the Android app and the
original `comunicator.py` reference client. It talks to the same master server
and implements the same account, chat, group, friend, call and synchronisation
features as the phone app.

## Requirements

- Python 3.10 or newer (developed on 3.13)
- Tkinter (`sudo apt install python3-tk` on Debian/Ubuntu)
- A running FreeTime master server

Install the Python dependencies:

```bash
cd PC/linux
python3 -m pip install -r requirements.txt
```

## Running

```bash
python3 run.py
```

The client always connects to `https://freetime.publicvm.com`; the endpoint is
built in and there is no server field on the login screen.

Other useful options:

| Option | Meaning |
| --- | --- |
| `--reset` | Forget saved tokens and return to the login screen |
| `--log-level DEBUG` | Verbose logging on stderr |
| `--log-file PATH` | Append logs to a file instead |
| `--doctor` | Reserved for the shared diagnostics entry point |

`FREETIME_HOME` relocates all client data (`~/.freetime` by default), which is
handy for a separate test profile.

## Sections

- **Chats** — friends list, search, presence, unread counts, private
  conversations. The composer supports replies, reactions, file sharing and
  the three-dot menu (clear history, report, call, file requests).
- **Groups** — clickable group cards, group chat, create group, join by admin
  code, and admin-only group settings (identity, invitations, members, votes).
- **Friends** — search people and send requests, plus incoming/outgoing
  request tabs.
- **Calls** — a single call-history page with outgoing, incoming, missed and
  completed calls, plus the call and incoming-call dialogs.
- **Settings** — Profile, Options, Security and Synchronization tabs.

## Encryption

Message content is encrypted at rest with **AES-256-GCM**. The key is kept in
the OS keyring through `keyring`, with a permission-restricted file fallback
when no keyring is available. Every row is bound to its conversation and
sender with associated data (`conversation_id:sender_id`), matching the
Android `EncryptionManager` convention, so a row copied to another
conversation fails authentication instead of decrypting.

Shared media uses **AES-256-CBC** with a random IV prepended, matching
Android's `MediaEncryption`. Files can be sent in two modes:

- **Public** — visible inline and still end-to-end encrypted in transit.
- **Protected** — double-encrypted; the recipient must request a download and
  the sender approves it.

## Synchronization with Android

The phone is the code generator, the desktop is the code enterer:

1. On Android open **Settings → Synchronization**. It shows a changing
   six-digit one-time code and waits.
2. On Linux open **Settings → Synchronization**, type the code and press
   **Import from phone**.
3. The desktop claims the code; the phone notices, builds a bundle from its
   locally stored messages, and uploads it.
4. The desktop imports the bundle and re-encrypts every message with its own
   at-rest key.

Codes are single-use, expire after five minutes, and are scoped to the signed
in account on the server. Nothing is uploaded until a device claims the code.
The same tab can also download the server's `/api/sync/export` copy of the
account, and can generate a code for another device to pair with this
computer.

Imported history is merged into the normal conversation views: messages that
only exist locally (because they came from the phone or another device) appear
alongside the server copy, de-duplicated by message id and sorted by time.
Deleting a message or clearing a conversation removes the local row too, so a
reload cannot resurrect it.

## Layout

```
PC/linux/
  run.py                 launcher
  requirements.txt
  assets/freetime_logo.png
  freetime/
    api.py               REST client
    config.py            ~/.freetime config, fixed server endpoint, tokens
    crypto.py            AES-256-GCM envelope
    local_db.py          encrypted SQLite message store
    media_crypto.py      AES-256-CBC media encryption
    models.py            dataclasses for users, messages, groups, calls
    socket_client.py     socket.io event bus
    state.py             in-memory caches shared by screens
    sync.py              device-to-device bundle export/import
    totp.py              authenticator helpers
    ui/
      app.py             root window and screen switching
      auth.py            login, TOTP, password recovery
      main_window.py     navigation rail and five sections
      chats.py           conversation list
      conversation.py    private/group chat panel
      groups.py          group list and creation/join
      group_settings.py  group administration and votes
      friends.py         search and requests
      calls.py           call history and dialogs
      settings.py        profile, options, security, sync
```

`comunicator.py` is kept as the original reference client and is not the
launcher.

## Notes

- The client does not require a browser or a web view.
- Local history survives server outages; the server is a sync layer, not the
  source of truth.
- Local history is stored per account (`messages-<account>.db`), so signing
  into a different account never exposes the previous user's conversations.
- Logging never writes tokens or message contents.
