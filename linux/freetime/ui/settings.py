"""Settings: profile, options, security and device synchronisation.

The page mirrors the Android settings screen but keeps the desktop client's
purple/grey/black visual language.  Four tabs:

    Profile         display name, bio, pronouns and profile picture
    Options         local appearance/notification preferences plus privacy
    Security        password change with an authenticator code, logout,
                    account deletion
    Synchronization pairing with the Android app through a one-time code,
                    importing phone history, and pulling the server backup

Synchronisation is deliberately explicit: the phone shows a short-lived code,
the user types it here, and only then does the phone upload its local message
history.  Nothing is transferred merely because both devices are online.
"""

from __future__ import annotations

import time
import tkinter as tk
from tkinter import filedialog
from typing import Any, Dict, List, Optional, Tuple

from .. import config, media_markers, offline
from ..api import api
from ..local_db import local_db
from ..models import Message
from ..state import store
from ..sync import sync_manager
from . import theme
from .widgets import (
    Avatar,
    Card,
    EntryField,
    HoverButton,
    ScrollFrame,
    SectionTitle,
    ToggleRow,
    confirm,
    show_error,
    toast,
)

TABS = (
    ("profile", "Profile"),
    ("options", "Options"),
    ("security", "Security"),
    ("sync", "Synchronization"),
)
TAB_KEYS = tuple(key for key, _label in TABS)

# Canonical server fields. `profilePhoto` was the old name for `avatar` and
# was silently ignored by the API, which is why the toggles had no effect.
PRIVACY_KEYS = (
    ("lastSeen", "Share last seen"),
    ("onlineStatus", "Share online status"),
    ("bio", "Share bio"),
    ("aboutBio", "Share about"),
    ("calls", "Allow calls"),
    ("groups", "Show group membership"),
    ("avatar", "Share profile photo"),
    ("banner", "Share profile banner"),
    ("badges", "Show badges"),
    ("tags", "Show tags"),
    ("status", "Share status"),
)


def _error_text(data: Any, fallback: str) -> str:
    if isinstance(data, dict):
        return str(data.get("error") or data.get("message") or fallback)
    if isinstance(data, str) and data.strip():
        return data
    return fallback


def _stamp(value: Any) -> int:
    try:
        stamp = int(value or 0)
    except (TypeError, ValueError):
        return 0
    if 0 < stamp < 10_000_000_000:
        stamp *= 1000
    return stamp


class SettingsView(tk.Frame):
    """The five-section shell's Settings tab."""

    def __init__(self, master, shell) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.shell = shell
        self.app = shell.app
        self._tab = "profile"
        self._pages: Dict[str, ScrollFrame] = {}
        self._built: set = set()
        self._tab_buttons: Dict[str, HoverButton] = {}
        self._privacy_loaded = False
        self._privacy_values: Dict[str, str] = {}
        self._share_generation = 0
        self._build()

    # ------------------------------------------------------------------
    # layout
    # ------------------------------------------------------------------
    def _build(self) -> None:
        self.grid_rowconfigure(1, weight=1)
        self.grid_columnconfigure(0, weight=1)

        header = tk.Frame(self, bg=theme.BACKGROUND)
        header.grid(row=0, column=0, sticky="ew", padx=24, pady=(20, 10))
        tk.Label(
            header,
            text="Settings",
            bg=theme.BACKGROUND,
            fg=theme.TEXT,
            font=("DejaVu Sans", 20, "bold"),
            anchor="w",
        ).pack(fill="x")
        tk.Label(
            header,
            text="Your account, privacy, security and devices.",
            bg=theme.BACKGROUND,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        ).pack(fill="x", pady=(2, 12))

        tabs = tk.Frame(header, bg=theme.BACKGROUND)
        tabs.pack(fill="x")
        for key, label in TABS:
            button = HoverButton(
                tabs,
                text=label,
                command=lambda k=key: self._show_tab(k),
                variant="nav",
                padx=14,
                pady=6,
                size=9,
                bold=True,
            )
            button.pack(side="left", padx=(0, 6))
            self._tab_buttons[key] = button

        self.content = tk.Frame(self, bg=theme.BACKGROUND)
        self.content.grid(row=1, column=0, sticky="nsew", padx=24, pady=(0, 8))
        self.content.grid_rowconfigure(0, weight=1)
        self.content.grid_columnconfigure(0, weight=1)

        # Pages are created on first use. Tk lays out and draws every mapped
        # widget, and with four full settings pages stacked in the same cell
        # the first visit used to build all of them before anything appeared.
        # Now only the visible tab exists until another one is opened.
        self._show_tab("profile")

        self.status = tk.Label(
            self,
            text="",
            bg=theme.BACKGROUND,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.status.grid(row=2, column=0, sticky="ew", padx=24, pady=(0, 12))

    def _ensure_page(self, key: str) -> Optional[ScrollFrame]:
        if key not in TAB_KEYS:
            return None
        page = self._pages.get(key)
        if page is None:
            page = ScrollFrame(self.content, bg=theme.BACKGROUND)
            page.grid(row=0, column=0, sticky="nsew")
            page.grid_remove()
            self._pages[key] = page
        if key not in self._built:
            self._built.add(key)
            builder = {
                "profile": self._build_profile,
                "options": self._build_options,
                "security": self._build_security,
                "sync": self._build_sync,
            }.get(key)
            if builder is not None:
                builder(page.body)
        return page

    def _show_tab(self, key: str) -> None:
        page = self._ensure_page(key)
        if page is None:
            return
        self._tab = key
        for name, button in self._tab_buttons.items():
            button.set_selected(name == key)
        for name, other in self._pages.items():
            if name == key:
                other.grid()
            else:
                other.grid_remove()
        if key == "sync":
            self._refresh_sync_stats()
        if key == "options" and not self._privacy_loaded:
            self._load_privacy()

    def _card(self, parent, title: str = "", subtitle: str = "") -> tk.Frame:
        card = Card(parent, padding=16, bg=theme.SURFACE)
        card.pack(fill="x", pady=(0, 12))
        if title:
            tk.Label(
                card.inner,
                text=title,
                bg=theme.SURFACE,
                fg=theme.TEXT,
                font=("DejaVu Sans", 12, "bold"),
                anchor="w",
            ).pack(fill="x")
        if subtitle:
            tk.Label(
                card.inner,
                text=subtitle,
                bg=theme.SURFACE,
                fg=theme.TEXT_MUTED,
                font=("DejaVu Sans", 9),
                anchor="w",
                justify="left",
                wraplength=720,
            ).pack(fill="x", pady=(2, 10))
        return card.inner

    # ------------------------------------------------------------------
    # profile
    # ------------------------------------------------------------------
    def _build_profile(self, body: tk.Frame) -> None:
        SectionTitle(
            body,
            "Profile",
            "How you appear to friends and group members.",
        ).pack(fill="x", pady=(4, 12))

        card = self._card(body)
        top = tk.Frame(card, bg=theme.SURFACE)
        top.pack(fill="x", pady=(0, 12))

        self.profile_avatar = Avatar(top, name="?", size=76, bg=theme.SURFACE)
        self.profile_avatar.pack(side="left", padx=(0, 16))

        info = tk.Frame(top, bg=theme.SURFACE)
        info.pack(side="left", fill="x", expand=True)
        self.profile_name = tk.Label(
            info,
            text="",
            bg=theme.SURFACE,
            fg=theme.TEXT,
            font=("DejaVu Sans", 14, "bold"),
            anchor="w",
        )
        self.profile_name.pack(fill="x")
        self.profile_username = tk.Label(
            info,
            text="",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.profile_username.pack(fill="x", pady=(2, 0))
        self.profile_role = tk.Label(
            info,
            text="",
            bg=theme.SURFACE,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8),
            anchor="w",
        )
        self.profile_role.pack(fill="x", pady=(2, 0))

        HoverButton(
            top,
            text="Change picture",
            command=self._change_picture,
            variant="secondary",
            padx=12,
            pady=6,
            size=8,
        ).pack(side="right", padx=(12, 0))

        self.display_name_field = EntryField(
            card, label="Display name", bg=theme.SURFACE, width=42
        )
        self.display_name_field.pack(fill="x", pady=(0, 10))

        self.bio_field = EntryField(card, label="Bio", bg=theme.SURFACE, width=42)
        self.bio_field.pack(fill="x", pady=(0, 10))

        self.pronouns_field = EntryField(
            card, label="Pronouns", bg=theme.SURFACE, width=42
        )
        self.pronouns_field.pack(fill="x", pady=(0, 12))

        row = tk.Frame(card, bg=theme.SURFACE)
        row.pack(fill="x")
        HoverButton(
            row,
            text="Save profile",
            command=self._save_profile,
            variant="primary",
        ).pack(side="left")
        tk.Label(
            row,
            text="Your username is permanent; the display name is what friends see.",
            bg=theme.SURFACE,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8),
            anchor="w",
        ).pack(side="left", padx=(12, 0))

    # ------------------------------------------------------------------
    # options
    # ------------------------------------------------------------------
    def _build_options(self, body: tk.Frame) -> None:
        SectionTitle(
            body,
            "Options",
            "Local display preferences and what other people may see.",
        ).pack(fill="x", pady=(4, 12))

        appearance = self._card(
            body,
            "Appearance & notifications",
            "These preferences are stored on this computer.",
        )
        self.opt_sound = ToggleRow(
            appearance,
            "Notification sound",
            "Play a short sound for incoming messages.",
            bool(config.get("notif_sound", True)),
            bg=theme.SURFACE,
        )
        self.opt_sound.pack(fill="x", pady=4)
        self.opt_avatars = ToggleRow(
            appearance,
            "Show profile pictures",
            "Load friends' avatars from the server.",
            bool(config.get("show_avatars", True)),
            bg=theme.SURFACE,
        )
        self.opt_avatars.pack(fill="x", pady=4)
        self.opt_media = ToggleRow(
            appearance,
            "Show media previews",
            "Render public images inline in conversations.",
            bool(config.get("show_media_previews", True)),
            bg=theme.SURFACE,
        )
        self.opt_media.pack(fill="x", pady=4)
        self.opt_compact = ToggleRow(
            appearance,
            "Compact conversations",
            "Use tighter spacing in message lists.",
            bool(config.get("compact_mode", False)),
            bg=theme.SURFACE,
        )
        self.opt_compact.pack(fill="x", pady=4)
        HoverButton(
            appearance,
            text="Save options",
            command=self._save_options,
            variant="primary",
        ).pack(anchor="w", pady=(10, 0))

        privacy = self._card(
            body,
            "Privacy",
            "Control what friends can see on your profile. Saved to your account.",
        )
        self.privacy_toggles: Dict[str, ToggleRow] = {}
        for key, label in PRIVACY_KEYS:
            toggle = ToggleRow(
                privacy,
                label,
                "",
                True,
                bg=theme.SURFACE,
            )
            toggle.pack(fill="x", pady=3)
            self.privacy_toggles[key] = toggle
        row = tk.Frame(privacy, bg=theme.SURFACE)
        row.pack(fill="x", pady=(10, 0))
        HoverButton(
            row,
            text="Save privacy",
            command=self._save_privacy,
            variant="primary",
        ).pack(side="left")
        HoverButton(
            row,
            text="Reload",
            command=self._load_privacy,
            variant="secondary",
        ).pack(side="left", padx=(8, 0))

    # ------------------------------------------------------------------
    # security
    # ------------------------------------------------------------------
    def _build_security(self, body: tk.Frame) -> None:
        SectionTitle(
            body,
            "Security",
            "Password, sessions and the irreversible parts.",
        ).pack(fill="x", pady=(4, 12))

        password = self._card(
            body,
            "Change password",
            "Enter your current password, a new password and the six-digit "
            "code from your authenticator app.",
        )
        self.old_password = EntryField(
            password, label="Current password", show="*", bg=theme.SURFACE, width=42
        )
        self.old_password.pack(fill="x", pady=(0, 10))
        self.new_password = EntryField(
            password, label="New password", show="*", bg=theme.SURFACE, width=42
        )
        self.new_password.pack(fill="x", pady=(0, 10))
        self.confirm_password = EntryField(
            password, label="Confirm new password", show="*", bg=theme.SURFACE, width=42
        )
        self.confirm_password.pack(fill="x", pady=(0, 10))
        self.totp_field = EntryField(
            password,
            label="Authenticator code",
            hint="Six digits, from the same app used to sign in.",
            bg=theme.SURFACE,
            width=18,
        )
        self.totp_field.pack(fill="x", pady=(0, 12))
        HoverButton(
            password,
            text="Change password",
            command=self._change_password,
            variant="primary",
        ).pack(anchor="w")

        session = self._card(
            body,
            "Session",
            "Sign out of FreeTime on this computer. Messages stay in local storage.",
        )
        HoverButton(
            session,
            text="Log out",
            command=self._logout,
            variant="secondary",
        ).pack(anchor="w")

        danger = self._card(
            body,
            "Delete account",
            "Permanently delete your account and all associated data. This "
            "cannot be undone.",
        )
        self.delete_reason = EntryField(
            danger,
            label="Reason (optional)",
            hint="Only the FreeTime team sees this.",
            bg=theme.SURFACE,
            width=42,
        )
        self.delete_reason.pack(fill="x", pady=(0, 12))
        HoverButton(
            danger,
            text="Delete my account",
            command=self._delete_account,
            variant="danger",
        ).pack(anchor="w")

    # ------------------------------------------------------------------
    # synchronisation
    # ------------------------------------------------------------------
    def _build_sync(self, body: tk.Frame) -> None:
        SectionTitle(
            body,
            "Synchronization",
            "Move message history between FreeTime devices without the server "
            "holding your local database.",
        ).pack(fill="x", pady=(4, 12))

        phone = self._card(
            body,
            "Import history from your phone",
            "On Android open Settings → Synchronization. It shows a changing "
            "six-digit code. Type that code here; the phone will then send its "
            "message history to this computer.",
        )
        self.sync_code = EntryField(
            phone,
            label="One-time code from the phone",
            hint="The code expires after five minutes.",
            bg=theme.SURFACE,
            width=18,
        )
        self.sync_code.pack(fill="x", pady=(0, 12))
        row = tk.Frame(phone, bg=theme.SURFACE)
        row.pack(fill="x")
        HoverButton(
            row,
            text="Import from phone",
            command=self._import_from_phone,
            variant="primary",
        ).pack(side="left")

        share = self._card(
            body,
            "Share this computer's history",
            "Generate a code and enter it on another FreeTime device. This "
            "computer uploads its locally stored messages once that device "
            "claims the code.",
        )
        self.share_code_label = tk.Label(
            share,
            text="— — —",
            bg=theme.SURFACE,
            fg=theme.PURPLE,
            font=("DejaVu Sans Mono", 28, "bold"),
            anchor="w",
        )
        self.share_code_label.pack(fill="x", pady=(0, 4))
        self.share_state = tk.Label(
            share,
            text="No pairing code yet.",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.share_state.pack(fill="x", pady=(0, 10))
        HoverButton(
            share,
            text="Generate pairing code",
            command=self._generate_share_code,
            variant="secondary",
        ).pack(anchor="w")

        stats = self._card(
            body,
            "Local storage",
            "Everything below lives only on this computer. The server is a "
            "sync layer, not the source of truth.",
        )
        self.device_label = tk.Label(
            stats,
            text="Device: —",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.device_label.pack(fill="x")
        self.local_count_label = tk.Label(
            stats,
            text="Messages stored locally: 0",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.local_count_label.pack(fill="x")
        self.outbox_label = tk.Label(
            stats,
            text="Pending outgoing messages: 0",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.outbox_label.pack(fill="x")
        HoverButton(
            stats,
            text="Refresh",
            command=self._refresh_sync_stats,
            variant="secondary",
        ).pack(anchor="w", pady=(10, 0))

    # ------------------------------------------------------------------
    # refresh
    # ------------------------------------------------------------------
    def refresh(self) -> None:
        try:
            user_id = store.user.user_id or config.current_user_id()
            if user_id and (not sync_manager.account_id or sync_manager.account_id != user_id):
                sync_manager.initialize(user_id)
        except Exception:
            pass
        self._refresh_profile()
        if "options" in self._built:
            self._refresh_options()
        if "sync" in self._built:
            self._refresh_sync_stats()
        if self._tab == "options" and "options" in self._built and not self._privacy_loaded:
            self._load_privacy()

    def _refresh_profile(self) -> None:
        user = store.user
        name = user.display_name or user.username or "You"
        self.profile_avatar.set(name, user.avatar, None)
        self.profile_name.configure(text=name)
        self.profile_username.configure(
            text=f"@{user.username}" if user.username else ""
        )
        role = user.role or ("Administrator" if user.is_admin else "Member")
        self.profile_role.configure(text=f"Role: {role}")
        self.display_name_field.set(user.display_name or "")
        self.bio_field.set(user.bio or "")
        self.pronouns_field.set(user.pronouns or "")

    def _refresh_options(self) -> None:
        if "options" not in self._built:
            return
        self.opt_sound.set(bool(config.get("notif_sound", True)))
        self.opt_avatars.set(bool(config.get("show_avatars", True)))
        self.opt_media.set(bool(config.get("show_media_previews", True)))
        self.opt_compact.set(bool(config.get("compact_mode", False)))

    def _refresh_sync_stats(self) -> None:
        if "sync" not in self._built:
            return
        try:
            status = sync_manager.get_sync_status()
        except Exception:
            status = {}
        device = status.get("device_id") or "not initialized"
        self.device_label.configure(text=f"Device: {device}")
        self.local_count_label.configure(
            text=f"Messages stored locally: {status.get('total_messages', 0)}"
        )
        self.outbox_label.configure(
            text=f"Pending outgoing messages: {status.get('pending_outbox', 0)}"
        )

    def _set_status(self, text: str, tone: str = "info") -> None:
        colour = {
            "info": theme.TEXT_MUTED,
            "ok": theme.SUCCESS,
            "warn": theme.WARNING,
            "error": theme.DANGER,
        }.get(tone, theme.TEXT_MUTED)
        try:
            self.status.configure(text=text, fg=colour)
        except Exception:
            pass

    def _block_offline(self, action: str) -> bool:
        if not offline.offline.is_down():
            return False
        message = (
            f"{action} is unavailable while servers are offline. "
            "Your current profile and local history have been kept."
        )
        self._set_status(message, "warn")
        toast(self, message, "warn")
        return True

    # ------------------------------------------------------------------
    # profile actions
    # ------------------------------------------------------------------
    def _change_picture(self) -> None:
        if self._block_offline("Profile photo changes"):
            return
        path = filedialog.askopenfilename(
            parent=self,
            title="Choose a profile picture",
            filetypes=(
                ("Images", "*.png *.jpg *.jpeg *.webp *.gif"),
                ("All files", "*.*"),
            ),
        )
        if not path:
            return
        self._set_status("Uploading profile picture…")

        def work():
            return api.upload_profile_image(path)

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._set_status(_error_text(data, "Could not upload the picture."), "error")
                return
            url = ""
            if isinstance(data, dict):
                url = str(
                    data.get("profileImageUrl")
                    or data.get("imageUrl")
                    or data.get("url")
                    or ""
                )
            if url:
                store.user.avatar = url
                cached = config.get_user_data()
                cached["profileImageUrl"] = url
                config.save_user_data(cached)
            self._refresh_profile()
            self._set_status("Profile picture updated.", "ok")

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Upload failed: {exc}", "error"),
        )

    def _save_profile(self) -> None:
        if self._block_offline("Profile updates"):
            return
        name = self.display_name_field.get()
        bio = self.bio_field.get()
        pronouns = self.pronouns_field.get()
        if not name:
            self._set_status("A display name is required.", "warn")
            return
        self._set_status("Saving profile…")

        def work():
            errors = []
            ok, data = api.update_display_name(name)
            if not ok:
                errors.append(_error_text(data, "display name"))
            ok, data = api.update_profile(bio=bio, pronouns=pronouns)
            if not ok:
                errors.append(_error_text(data, "bio"))
            return errors

        def done(errors: List[str]) -> None:
            if errors:
                self._set_status("Could not save: " + "; ".join(errors), "error")
                return
            store.user.display_name = name
            store.user.bio = bio
            store.user.pronouns = pronouns
            cached = config.get_user_data()
            cached.update({"name": name, "displayName": name, "bio": bio, "pronouns": pronouns})
            config.save_user_data(cached)
            self._refresh_profile()
            if hasattr(self.shell, "_refresh_me"):
                self.shell._refresh_me()
            self._set_status("Profile saved.", "ok")

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Could not save profile: {exc}", "error"),
        )

    # ------------------------------------------------------------------
    # option actions
    # ------------------------------------------------------------------
    def _save_options(self) -> None:
        config.set_value("notif_sound", bool(self.opt_sound.var.get()))
        config.set_value("show_avatars", bool(self.opt_avatars.var.get()))
        config.set_value("show_media_previews", bool(self.opt_media.var.get()))
        config.set_value("compact_mode", bool(self.opt_compact.var.get()))
        self._set_status("Options saved on this computer.", "ok")

    def _load_privacy(self) -> None:
        if self._block_offline("Privacy settings"):
            return
        self._privacy_loaded = True

        def work():
            return api.get_privacy_settings()

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._privacy_loaded = False
                self._set_status(_error_text(data, "Could not load privacy settings."), "error")
                return
            payload = data
            if isinstance(data, dict) and isinstance(data.get("privacySettings"), dict):
                payload = data["privacySettings"]
            elif isinstance(data, dict) and isinstance(data.get("settings"), dict):
                payload = data["settings"]
            if not isinstance(payload, dict):
                return
            for key, _label in PRIVACY_KEYS:
                value = str(payload.get(key, "friends")).lower()
                if value not in {"nobody", "friends", "everyone"}:
                    value = "friends"
                self._privacy_values[key] = value
                self.privacy_toggles[key].set(value != "nobody")

        self.app.run_async(work, done)

    def _save_privacy(self) -> None:
        if self._block_offline("Privacy settings"):
            return
        settings = {}
        for key, _label in PRIVACY_KEYS:
            if not self.privacy_toggles[key].var.get():
                settings[key] = "nobody"
            else:
                # Keep an existing `everyone` level intact; the toggle only
                # switches between hidden and visible, not between the two
                # visible levels.
                settings[key] = self._privacy_values.get(key, "friends")
                if settings[key] not in {"friends", "everyone"}:
                    settings[key] = "friends"
        self._set_status("Saving privacy…")

        def work():
            return api.update_privacy_settings(settings)

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._set_status(_error_text(data, "Could not save privacy settings."), "error")
                return
            # Re-read from the server so the toggles show what was really stored.
            self._privacy_loaded = False
            self._set_status("Privacy settings saved.", "ok")
            self._load_privacy()

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Could not save privacy: {exc}", "error"),
        )

    # ------------------------------------------------------------------
    # security actions
    # ------------------------------------------------------------------
    def _change_password(self) -> None:
        if self._block_offline("Password changes"):
            return
        old = self.old_password.get()
        new = self.new_password.get()
        confirm_value = self.confirm_password.get()
        totp = self.totp_field.get()
        if not old or not new:
            self._set_status("Enter your current and new password.", "warn")
            return
        if new != confirm_value:
            self._set_status("The new passwords do not match.", "warn")
            return
        if len(new) < 8:
            self._set_status("Use at least eight characters for the new password.", "warn")
            return
        if len(totp) != 6 or not totp.isdigit():
            self._set_status("Enter the six-digit authenticator code.", "warn")
            return
        self._set_status("Changing password…")

        def work():
            return api.change_password(old, new, totp)

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._set_status(_error_text(data, "Could not change the password."), "error")
                return
            self.old_password.set("")
            self.new_password.set("")
            self.confirm_password.set("")
            self.totp_field.set("")
            self._set_status("Password changed.", "ok")

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Could not change password: {exc}", "error"),
        )

    def _logout(self) -> None:
        try:
            self.shell._logout()
        except Exception as exc:
            show_error(self, "Log out", f"Could not sign out: {exc}")

    def _delete_account(self) -> None:
        if self._block_offline("Account deletion"):
            return
        if not confirm(
            self,
            "Delete account",
            "This permanently deletes your account and all associated data.\n"
            "It cannot be undone. Continue?",
            danger=True,
        ):
            return
        if not confirm(
            self,
            "Are you absolutely sure?",
            "Type-free confirmation: press Delete account to erase the account now.",
            danger=True,
        ):
            return
        reason = self.delete_reason.get()
        self._set_status("Deleting account…")

        def work():
            return api.delete_account(reason)

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._set_status(_error_text(data, "Could not delete the account."), "error")
                return
            self._set_status("Account deleted. Signing out…", "ok")
            try:
                self.shell._logout(force=True)
            except Exception:
                pass

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Could not delete account: {exc}", "error"),
        )

    # ------------------------------------------------------------------
    # synchronisation actions
    # ------------------------------------------------------------------
    def _import_from_phone(self) -> None:
        if self._block_offline("Device sync"):
            return
        code = "".join(ch for ch in self.sync_code.get() if ch.isdigit())
        if len(code) != 6:
            self._set_status("Enter the six-digit code shown on the phone.", "warn")
            return
        self._set_status("Waiting for the phone to send its history…")

        def work():
            ok, data = api.claim_sync_code(code)
            if not ok:
                return False, data
            # The phone notices the claim on its next status poll, builds the
            # bundle and uploads it.  Give it a generous window.
            deadline = time.time() + 60
            last_error: Any = {"error": "The phone did not send its history in time."}
            while time.time() < deadline:
                ok, data = api.sync_bundle(code)
                if ok:
                    bundle = data
                    if isinstance(data, dict):
                        bundle = data.get("bundle") or data.get("data") or data
                    if isinstance(bundle, dict) and "messages" in bundle:
                        return True, bundle
                last_error = data
                time.sleep(2)
            return False, last_error

        def done(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if not ok:
                self._set_status(_error_text(data, "Could not import from the phone."), "error")
                return
            count = self._import_bundle(data)
            if count < 0:
                return
            self._set_status(f"Imported {count} new message(s) from the phone.", "ok")
            self._after_import()

        self.app.run_async(
            work,
            done,
            lambda exc: self._set_status(f"Import failed: {exc}", "error"),
        )

    def _generate_share_code(self) -> None:
        if self._block_offline("Device sync"):
            return
        self._share_generation += 1
        generation = self._share_generation
        self.share_state.configure(text="Requesting a code…", fg=theme.TEXT_MUTED)

        def done(result: Tuple[bool, Any]) -> None:
            if generation != self._share_generation:
                return
            ok, data = result
            if not ok:
                self.share_state.configure(
                    text=_error_text(data, "Pairing failed."), fg=theme.DANGER
                )
                self._set_status(_error_text(data, "Pairing failed."), "error")
                return
            code = str((data or {}).get("code") or "")
            self.share_code_label.configure(text=" ".join(code) if code else "— — —")
            self.share_state.configure(
                text="History sent to the device that claimed the code.",
                fg=theme.SUCCESS,
            )
            self._set_status("History sent to the paired device.", "ok")

        # Show the code as soon as the server answers, then keep waiting.
        def started(result: Tuple[bool, Any]) -> None:
            ok, data = result
            if generation != self._share_generation:
                return
            if ok and isinstance(data, dict):
                code = str(data.get("code") or "")
                if code:
                    self.share_code_label.configure(text=" ".join(code))
                    self.share_state.configure(
                        text="Waiting for another device to enter this code…",
                        fg=theme.TEXT_MUTED,
                    )
            elif not ok:
                self.share_state.configure(
                    text=_error_text(data, "Could not generate a code."), fg=theme.DANGER
                )

        # The first request is made here so the code can be shown immediately;
        # the polling worker reuses it.
        def work_with_preview():
            ok, data = api.generate_sync_code()
            if not ok:
                return False, data
            code = str(data.get("code") or data.get("syncCode") or "") if isinstance(data, dict) else ""
            self.app.after(0, lambda: started((True, {"code": code})))
            if not code:
                return False, {"error": "The server did not return a code."}
            deadline = time.time() + 300
            while time.time() < deadline:
                ok, status = api.sync_code_status(code)
                if ok and isinstance(status, dict):
                    state = str(status.get("status") or "").lower()
                    if state in {"claimed", "ready"}:
                        bundle = sync_manager.export_sync_bundle()
                        ok, pushed = api.push_sync_bundle(code, bundle)
                        if ok:
                            return True, {"code": code, "pushed": True}
                        return False, pushed
                time.sleep(3)
            return False, {"error": "Nobody claimed the code before it expired."}

        self.app.run_async(
            work_with_preview,
            done,
            lambda exc: self._set_status(f"Pairing failed: {exc}", "error"),
        )

    # ------------------------------------------------------------------
    # import helpers
    # ------------------------------------------------------------------
    def _after_import(self) -> None:
        self._refresh_sync_stats()
        for name in ("chats", "groups"):
            view = getattr(self.shell, "views", {}).get(name)
            if view is not None and hasattr(view, "refresh"):
                try:
                    view.refresh()
                except Exception:
                    pass

    def _import_bundle(self, bundle: Any) -> int:
        records: List[Dict[str, Any]] = []
        if isinstance(bundle, dict):
            raw = bundle.get("messages") or bundle.get("records") or []
            if isinstance(raw, list):
                records = [self._normalise_record(item) for item in raw if isinstance(item, dict)]
            account = str(bundle.get("account_id") or bundle.get("accountId") or "")
            current = store.user.user_id or config.current_user_id()
            if not account:
                self._set_status(
                    "That sync bundle is missing its account id; nothing was imported.",
                    "error",
                )
                return -1
            if not current or account != current:
                self._set_status(
                    "That bundle belongs to a different account; nothing was imported.",
                    "error",
                )
                return -1
        elif isinstance(bundle, list):
            records = [self._normalise_record(item) for item in bundle if isinstance(item, dict)]
        records = [record for record in records if record]
        return self._import_records(records)

    @staticmethod
    def _normalise_record(record: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        conversation = str(
            record.get("conversation_id")
            or record.get("conversationId")
            or record.get("roomId")
            or record.get("channelId")
            or record.get("chatId")
            or record.get("groupId")
            or ""
        )
        kind = str(record.get("kind") or record.get("messageKind") or "private").lower()
        # "room" is the new UI term, but the persisted kind stays "channel" so
        # old bundles and the local DB keep their existing vocabulary.
        if kind == "room":
            kind = "channel"
        if kind not in {"private", "group", "channel"}:
            kind = "private"
        message_id = str(
            record.get("message_id")
            or record.get("messageId")
            or record.get("id")
            or record.get("_id")
            or ""
        )
        sender = str(record.get("sender_id") or record.get("senderId") or "")
        content = str(record.get("content") or record.get("message") or record.get("text") or "")
        timestamp = _stamp(
            record.get("timestamp") or record.get("createdAt") or record.get("time")
        ) or int(time.time() * 1000)
        if not conversation or not message_id or not sender:
            return None
        return {
            "conversation_id": conversation,
            "kind": kind,
            "message_id": message_id,
            "sender_id": sender,
            "sender_username": str(
                record.get("sender_username")
                or record.get("senderUsername")
                or record.get("senderName")
                or ""
            ),
            "recipient_id": str(record.get("recipient_id") or record.get("recipientId") or ""),
            "content": content,
            "timestamp": timestamp,
            "extra": record.get("extra") if isinstance(record.get("extra"), dict) else {},
        }

    def _import_records(self, records: List[Dict[str, Any]]) -> int:
        me = store.user.user_id or config.current_user_id()
        local_db.ensure_connected()
        imported = 0
        touched: List[Dict[str, Any]] = []
        for record in records:
            try:
                new = local_db.save_message(
                    conversation_id=record["conversation_id"],
                    kind=record["kind"],
                    message_id=record["message_id"],
                    sender_id=record["sender_id"],
                    content=record["content"],
                    timestamp=int(record["timestamp"]),
                    sender_username=record.get("sender_username", ""),
                    recipient_id=record.get("recipient_id", ""),
                    extra=record.get("extra") or {},
                    device_id="sync",
                )
            except Exception:
                new = False
            if new:
                imported += 1
                touched.append(record)
            try:
                local_db.upsert_conversation(
                    record["conversation_id"], record["kind"], ""
                )
            except Exception:
                pass
        self._apply_to_state(touched, me)
        return imported

    def _apply_to_state(self, records: List[Dict[str, Any]], me: str) -> None:
        for record in records:
            kind = record.get("kind")
            conversation = record.get("conversation_id") or ""
            extra = record.get("extra") if isinstance(record.get("extra"), dict) else {}
            # Android keeps attachments, replies and reactions in a nested
            # ``extra`` object.  Folding them into the payload here means an
            # imported phone message paints its preview, quote and reaction
            # pills immediately instead of only after the next server refresh.
            message = Message.from_dict(
                {
                    "messageId": record.get("message_id"),
                    "senderId": record.get("sender_id"),
                    "recipientId": record.get("recipient_id"),
                    "content": record.get("content"),
                    "timestamp": record.get("timestamp"),
                    "senderUsername": record.get("sender_username"),
                    "isGroupMessage": kind == "group",
                    "groupId": conversation if kind == "group" else "",
                    "mediaType": extra.get("mediaType") or "",
                    "mediaName": extra.get("mediaName") or "",
                    "reactions": extra.get("reactions") or {},
                    "replyToMessageId": extra.get("replyToMessageId") or "",
                    "replyToUsername": extra.get("replyToUsername") or "",
                    "replyToText": extra.get("replyToText") or "",
                },
                me,
            )
            try:
                media_markers.hydrate(message)
            except Exception:
                pass
            if kind == "group":
                store.append_group_message(conversation, message)
            elif kind == "private":
                # `conversation_id` is the peer for both directions in the
                # phone bundle. Fall back to the other party when an older
                # export only carries sender/recipient ids.
                if record.get("sender_id") == me:
                    fallback_peer = record.get("recipient_id") or ""
                else:
                    fallback_peer = record.get("sender_id") or ""
                peer = conversation or fallback_peer
                if peer and peer != me:
                    store.append_private_message(peer, message)

