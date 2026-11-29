"""Discord-style public profile card.

The Android client renders a banner with an overlapping circular avatar and
then the account details.  The desktop used to show a plain text dialog, and
even that never displayed a picture because the server returns relative image
paths.  This module mirrors the Android layout while keeping the purple / grey
/ black palette and the dependency-free Tk approach used everywhere else.
"""

from __future__ import annotations

import threading
import tkinter as tk
from typing import Any

from PIL import ImageTk

from ..api import api
from ..models import Presence, User
from ..state import store
from . import images, theme
from .widgets import HoverButton
from .theme import font

BANNER_WIDTH = 560
BANNER_HEIGHT = 150
AVATAR_SIZE = 104
AVATAR_CX = 82
AVATAR_CY = 176


def _profile_color(user: User) -> str:
    """Accent used when a user has no banner, matching Android's rule."""
    tags = {str(tag).upper() for tag in (user.tags or [])}
    role = (user.role or "").upper()
    if "OWNER" in tags:
        return "#FF00FF"
    if "VIP" in tags:
        return "#FFFF00"
    if "BETA TESTER" in tags:
        return "#00FFFF"
    if role == "ADMIN" or user.is_admin:
        return "#FF4D5E"
    if role == "MODERATOR" or user.is_moderator:
        return "#FF8C00"
    return theme.PURPLE


def _blend(first: str, second: str, ratio: float) -> str:
    """Linear interpolation between two ``#rrggbb`` colours."""
    def channels(value: str) -> tuple[int, int, int]:
        value = value.lstrip("#")
        return int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16)

    a, b = channels(first), channels(second)
    mixed = tuple(round(x + (y - x) * ratio) for x, y in zip(a, b))
    return "#%02x%02x%02x" % mixed


class ProfileDialog(tk.Toplevel):
    """A banner + avatar public profile window."""

    def __init__(self, parent, user: User, app=None, user_id: str = "") -> None:
        super().__init__(parent)
        self.title("Profile")
        self.configure(bg=theme.PANEL)
        self.resizable(False, False)
        self.transient(parent)
        self._app = app
        self._user = user
        self._user_id = user_id or user.user_id
        self._banner_photo = None
        self._avatar_photo = None
        self._accent = _profile_color(user)

        self._build()
        self.update_idletasks()
        self._center(parent)
        try:
            self.grab_set()
        except Exception:
            pass
        self._load_profile()
        self._start_presence_updates()

    # -- construction ------------------------------------------------------
    def _build(self) -> None:
        self.geometry(f"{BANNER_WIDTH}x640")
        self.canvas = tk.Canvas(
            self,
            width=BANNER_WIDTH,
            height=232,
            bg=theme.PANEL,
            highlightthickness=0,
            bd=0,
        )
        self.canvas.pack(fill="x")
        self._draw_placeholder_banner()
        self._draw_placeholder_avatar()

        body = tk.Frame(self, bg=theme.PANEL)
        body.pack(fill="both", expand=True, padx=24, pady=(4, 18))

        self.name_label = tk.Label(
            body,
            text=self._user.label,
            bg=theme.PANEL,
            fg=self._accent,
            font=font(20, "bold"),
            anchor="w",
        )
        self.name_label.pack(fill="x")

        handle = f"@{self._user.username}" if self._user.username else ""
        self.username_label = tk.Label(
            body,
            text=handle,
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=font(10),
            anchor="w",
        )
        self.username_label.pack(fill="x")

        meta = tk.Frame(body, bg=theme.PANEL)
        meta.pack(fill="x", pady=(8, 0))
        self.presence_dot = tk.Label(
            meta, text="●", bg=theme.PANEL, fg=theme.OFFLINE, font=font(10)
        )
        self.presence_dot.pack(side="left")
        self.presence_label = tk.Label(
            meta,
            text=self._user.status or "Offline",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=font(9),
            anchor="w",
        )
        self.presence_label.pack(side="left", padx=(5, 0))
        self.pronouns_label = tk.Label(
            meta,
            text="",
            bg=theme.SURFACE_RAISED,
            fg=theme.TEXT_MUTED,
            font=font(8, "bold"),
            padx=7,
            pady=2,
        )

        self.bio_label = tk.Label(
            body,
            text=self._user.bio or "No bio yet.",
            bg=theme.PANEL,
            fg=theme.TEXT,
            font=font(10),
            anchor="w",
            justify="left",
            wraplength=BANNER_WIDTH - 60,
        )
        self.bio_label.pack(fill="x", pady=(14, 0))

        self.tags_frame = tk.Frame(body, bg=theme.PANEL)
        self.tags_frame.pack(fill="x", pady=(14, 0))
        self._render_tags(self._user.tags)

        footer = tk.Frame(self, bg=theme.PANEL)
        footer.pack(fill="x", padx=24, pady=(0, 18))
        HoverButton(footer, text="Close", command=self.destroy, variant="primary").pack(
            side="right"
        )

    def _draw_placeholder_banner(self) -> None:
        self.canvas.delete("banner")
        top = _blend(self._accent, theme.BLACK, 0.25)
        bottom = _blend(self._accent, theme.PANEL, 0.82)
        for y in range(BANNER_HEIGHT):
            ratio = y / max(1, BANNER_HEIGHT - 1)
            self.canvas.create_line(
                0,
                y,
                BANNER_WIDTH,
                y,
                fill=_blend(top, bottom, ratio),
                tags="banner",
            )

    def _draw_placeholder_avatar(self) -> None:
        self.canvas.delete("avatar")
        radius = AVATAR_SIZE // 2
        self.canvas.create_oval(
            AVATAR_CX - radius,
            AVATAR_CY - radius,
            AVATAR_CX + radius,
            AVATAR_CY + radius,
            fill=self._accent,
            outline="",
            tags="avatar",
        )
        self.canvas.create_text(
            AVATAR_CX,
            AVATAR_CY,
            text=(self._user.label or "?")[:1].upper(),
            fill=theme.WHITE,
            font=font(36, "bold"),
            tags="avatar",
        )
        self._draw_avatar_ring()

    def _draw_avatar_ring(self) -> None:
        # Redraw rather than stack: _apply_user() used to add another ring and
        # dot on every profile refresh, which made the marker grow each time.
        self.canvas.delete("avatar_ring")
        radius = AVATAR_SIZE // 2
        self.canvas.create_oval(
            AVATAR_CX - radius,
            AVATAR_CY - radius,
            AVATAR_CX + radius,
            AVATAR_CY + radius,
            outline=theme.BACKGROUND,
            width=4,
            tags="avatar_ring",
        )

        online, status, _ = self._presence_state()
        color = theme.presence_color(online, status)
        # Proportional to the 104px avatar: a 12px dot with a thin dark ring,
        # anchored on the lower-right edge instead of covering the picture.
        dot = max(5, AVATAR_SIZE // 16)
        backing = dot + 3
        x = AVATAR_CX + radius - dot
        y = AVATAR_CY + radius - dot
        self.canvas.create_oval(
            x - backing,
            y - backing,
            x + backing,
            y + backing,
            fill=theme.BACKGROUND,
            outline="",
            tags="avatar_ring",
        )
        self.canvas.create_oval(
            x - dot,
            y - dot,
            x + dot,
            y + dot,
            fill=color,
            outline="",
            tags="avatar_ring",
        )

    # -- presence ----------------------------------------------------------
    def _presence_state(self) -> tuple[bool, str, str]:
        """Return ``(online, status, label)`` from the authoritative store.

        The public-profile payload has no ``isOnline`` field, so it must never
        decide the avatar dot. Until a real presence record arrives, fall back
        to whatever the local friend row knew.
        """
        record = store.presence_for(self._user_id)
        if record is not None:
            return record.is_online, record.status, record.presence_label
        online = bool(self._user.is_online)
        return online, "", "Online" if online else "Offline"

    def _apply_presence(self) -> None:
        if not self.winfo_exists():
            return
        online, status, label = self._presence_state()
        self.presence_dot.configure(fg=theme.presence_color(online, status))
        self.presence_label.configure(text=label)
        self._draw_avatar_ring()

    def _start_presence_updates(self) -> None:
        self._apply_presence()
        self._refresh_presence()
        try:
            self.after(10_000, self._presence_tick)
        except Exception:
            pass

    def _presence_tick(self) -> None:
        if not self.winfo_exists():
            return
        self._refresh_presence()
        try:
            self.after(10_000, self._presence_tick)
        except Exception:
            pass

    def _refresh_presence(self) -> None:
        if not self._user_id:
            return

        def done(result: Any) -> None:
            if not self.winfo_exists():
                return
            ok, data = (
                result if isinstance(result, tuple) and len(result) == 2 else (False, None)
            )
            if not ok or not isinstance(data, dict):
                return
            record = Presence.from_dict(data)
            record.user_id = record.user_id or self._user_id
            store.set_presence(self._user_id, record)
            self._apply_presence()

        if self._app is not None:
            self._app.run_async(lambda: api.get_status(self._user_id), done)
        else:
            def worker() -> None:
                result = api.get_status(self._user_id)
                try:
                    self.after(0, lambda r=result: done(r))
                except Exception:
                    pass

            threading.Thread(target=worker, daemon=True).start()

    def _render_tags(self, tags) -> None:
        for child in self.tags_frame.winfo_children():
            child.destroy()
        visible = [str(tag) for tag in (tags or []) if str(tag).strip()]
        if not visible:
            return
        tk.Label(
            self.tags_frame,
            text="TAGS",
            bg=theme.PANEL,
            fg=theme.TEXT_FAINT,
            font=font(8, "bold"),
            anchor="w",
        ).pack(fill="x", pady=(0, 5))
        row = tk.Frame(self.tags_frame, bg=theme.PANEL)
        row.pack(fill="x")
        for tag in visible[:8]:
            tk.Label(
                row,
                text=tag,
                bg=theme.PURPLE_SOFT,
                fg=theme.PURPLE,
                font=font(8, "bold"),
                padx=8,
                pady=3,
            ).pack(side="left", padx=(0, 6))

    # -- data --------------------------------------------------------------
    def _load_profile(self) -> None:
        if not self._user_id:
            return
        cached = store.resolve_peer(self._user_id, self._user)
        if cached != self._user:
            try:
                self._apply_user(cached)
            except Exception:
                pass

        def done(data: Any) -> None:
            if not isinstance(data, dict) or not data:
                return
            merged = User.from_dict(data)
            if not merged.user_id:
                merged.user_id = self._user_id
            # The public-profile payload is authoritative, but keep whatever
            # the local friend list already knew if the server withheld a
            # field for privacy reasons.
            if not merged.username:
                merged.username = self._user.username
            if not merged.display_name:
                merged.display_name = self._user.display_name
            if not merged.avatar:
                merged.avatar = self._user.avatar
            if not merged.banner:
                merged.banner = self._user.banner
            if not merged.bio:
                merged.bio = self._user.bio
            # The public profile has no presence field; User.from_dict() would
            # reset is_online to False and lose the local friend-list hint.
            merged.is_online = self._user.is_online
            self._apply_user(merged)

        if self._app is not None:
            self._app.run_async(lambda: api.get_public_profile(self._user_id), done)
        else:
            def worker() -> None:
                data = api.get_public_profile(self._user_id)
                try:
                    self.after(0, lambda: done(data))
                except Exception:
                    pass

            threading.Thread(target=worker, daemon=True).start()

    def _apply_user(self, user: User) -> None:
        if not self.winfo_exists():
            return
        self._user = user
        self._accent = _profile_color(user)
        self.name_label.configure(text=user.label, fg=self._accent)
        self.username_label.configure(text=f"@{user.username}" if user.username else "")
        # Presence is not part of this payload; _apply_presence() reads the
        # authoritative record (or the local hint) and draws both labels + dot.
        self._apply_presence()
        self.bio_label.configure(text=user.bio or "No bio yet.")
        if user.pronouns:
            self.pronouns_label.configure(text=user.pronouns)
            self.pronouns_label.pack(side="left", padx=(10, 0))
        else:
            self.pronouns_label.pack_forget()
        self._render_tags(user.tags)
        self._load_banner(user.banner)
        self._load_avatar(user.avatar)

    def _load_banner(self, url: str) -> None:
        if not images.resolve_url(url):
            return

        def worker() -> None:
            image = images.load_remote(url)
            if image is None:
                return
            try:
                photo = ImageTk.PhotoImage(
                    images.cover(image, BANNER_WIDTH, BANNER_HEIGHT), master=self
                )
            except Exception:
                return
            try:
                self.after(0, lambda: self._apply_banner(photo))
            except Exception:
                pass

        threading.Thread(target=worker, daemon=True).start()

    def _apply_banner(self, photo) -> None:
        if not self.winfo_exists():
            return
        self._banner_photo = photo
        self.canvas.delete("banner")
        self.canvas.create_image(0, 0, anchor="nw", image=photo, tags="banner")
        self.canvas.tag_lower("banner")

    def _load_avatar(self, url: str) -> None:
        if not images.resolve_url(url):
            return

        def worker() -> None:
            image = images.load_remote(url)
            if image is None:
                return
            try:
                photo = ImageTk.PhotoImage(
                    images.rounded(image, AVATAR_SIZE), master=self
                )
            except Exception:
                return
            try:
                self.after(0, lambda: self._apply_avatar(photo))
            except Exception:
                pass

        threading.Thread(target=worker, daemon=True).start()

    def _apply_avatar(self, photo) -> None:
        if not self.winfo_exists():
            return
        self._avatar_photo = photo
        self.canvas.delete("avatar")
        self.canvas.create_image(
            AVATAR_CX, AVATAR_CY, image=photo, tags="avatar"
        )
        self.canvas.tag_raise("avatar_ring")
    # -- window ------------------------------------------------------------
    def _center(self, parent) -> None:
        try:
            parent.update_idletasks()
            x = parent.winfo_rootx() + (parent.winfo_width() - self.winfo_width()) // 2
            y = parent.winfo_rooty() + (parent.winfo_height() - self.winfo_height()) // 3
            self.geometry(f"+{max(0, x)}+{max(0, y)}")
        except Exception:
            pass
