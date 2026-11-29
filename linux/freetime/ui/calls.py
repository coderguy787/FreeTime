"""Calls section: history plus the outgoing and incoming call dialogs."""

from __future__ import annotations

import time
import tkinter as tk
from typing import Any, List, Optional

from ..api import api
from ..models import (
    CALL_ACTIVE,
    CALL_ENDED,
    CALL_INCOMING,
    CALL_MISSED,
    CALL_OUTGOING,
    CALL_REJECTED,
    CallSession,
)
from ..state import store
from . import theme
from .widgets import (
    Avatar,
    HoverButton,
    ModalDialog,
    ScrollFrame,
    format_day,
    format_time,
    show_error,
    toast,
)

_STATUS_LABELS = {
    CALL_OUTGOING: "Outgoing",
    CALL_INCOMING: "Incoming",
    CALL_ACTIVE: "Connected",
    CALL_ENDED: "Ended",
    CALL_REJECTED: "Declined",
    CALL_MISSED: "Missed",
    "completed": "Completed",
    "answered": "Connected",
    "ringing": "Ringing",
}


def _status_of(session: CallSession) -> str:
    status = (session.status or "").lower()
    if status in ("completed",):
        return CALL_ENDED
    if status in ("answered",):
        return CALL_ACTIVE
    if status in ("ringing",):
        return CALL_OUTGOING if session.direction == "outgoing" else CALL_INCOMING
    return status or CALL_ENDED


def _duration(ms: int) -> str:
    seconds = max(0, int(ms / 1000))
    if seconds < 60:
        return f"{seconds}s"
    minutes, seconds = divmod(seconds, 60)
    if minutes < 60:
        return f"{minutes}m {seconds:02d}s"
    hours, minutes = divmod(minutes, 60)
    return f"{hours}h {minutes:02d}m"


class CallRow(tk.Frame):
    def __init__(self, master, session: CallSession, view: "CallsView") -> None:
        super().__init__(
            master,
            bg=theme.SURFACE,
            highlightbackground=theme.BORDER,
            highlightthickness=1,
        )
        self.session = session
        self.view = view
        self._build()

    def _build(self) -> None:
        row = tk.Frame(self, bg=theme.SURFACE)
        row.pack(fill="x", padx=12, pady=10)
        peer_name = self.session.peer_name or self.session.peer_id or "Unknown"
        Avatar(
            row,
            name=peer_name,
            url=self.session.peer_avatar or store.avatar_for(self.session.peer_id),
            size=42,
            bg=theme.SURFACE,
        ).pack(side="left", padx=(0, 10))

        info = tk.Frame(row, bg=theme.SURFACE)
        info.pack(side="left", fill="x", expand=True)
        tk.Label(
            info, text=peer_name, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        ).pack(fill="x")

        status = _status_of(self.session)
        outgoing = self.session.direction == "outgoing"
        arrow = "↗" if outgoing else "↙"
        label = _STATUS_LABELS.get(status, status.title())
        bits = [f"{arrow} {label}"]
        if status == CALL_MISSED:
            bits[0] = f"↙ Missed"
        kind = "video" if self.session.call_type == "video" else "audio"
        bits.append(kind)
        if self.session.duration_ms:
            bits.append(_duration(self.session.duration_ms))
        stamp = format_day(self.session.started_at)
        clock = format_time(self.session.started_at)
        if stamp:
            bits.append(f"{stamp} {clock}".strip())
        colour = theme.DANGER if status in (CALL_MISSED, CALL_REJECTED) else theme.TEXT_MUTED
        tk.Label(
            info, text="  ·  ".join(bits), bg=theme.SURFACE, fg=colour,
            font=("DejaVu Sans", 8), anchor="w",
        ).pack(fill="x")

        HoverButton(
            row,
            text="📞",
            command=self.view.call_back,
            variant="secondary",
            padx=10,
            pady=5,
            size=11,
        ).pack(side="right")

    def call_back(self) -> None:
        self.view.call_back(self.session)


class CallsView(tk.Frame):
    def __init__(self, master, shell) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.shell = shell
        self.app = shell.app
        self._sessions: List[CallSession] = []
        self._render_key = None
        self._build()

    def _build(self) -> None:
        self.grid_rowconfigure(2, weight=1)
        self.grid_columnconfigure(0, weight=1)

        header = tk.Frame(self, bg=theme.BACKGROUND)
        header.grid(row=0, column=0, sticky="ew", padx=24, pady=(20, 6))
        tk.Label(
            header, text="Calls", bg=theme.BACKGROUND, fg=theme.TEXT,
            font=("DejaVu Sans", 19, "bold"), anchor="w",
        ).pack(side="left")
        HoverButton(
            header, text="Refresh", command=self.refresh, variant="secondary",
            padx=12, pady=5, size=8,
        ).pack(side="right")

        tk.Label(
            self,
            text="Calls use secure WebRTC audio between FreeTime clients. Press 📞 on a row to ring someone back.",
            bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
            anchor="w", justify="left",
        ).grid(row=1, column=0, sticky="ew", padx=24, pady=(0, 8))

        self.list = ScrollFrame(self, bg=theme.BACKGROUND)
        self.list.grid(row=2, column=0, sticky="nsew", padx=18, pady=(0, 16))

    # ------------------------------------------------------------------
    def refresh(self) -> None:
        # Reuse the rows from the previous visit; the network result only
        # replaces them when something actually changed.
        self._fill()

        def work() -> List[CallSession]:
            try:
                store.load_missed_calls()
            except Exception:
                pass
            return api.call_history(limit=100)

        def done(sessions) -> None:
            self._sessions = list(sessions or [])
            self._fill()

        self.app.run_async(work, done, lambda exc: self._show_error(exc))

    def _show_error(self, exc: Exception) -> None:
        self.list.clear()
        tk.Label(
            self.list.body, text=f"Could not load calls: {exc}", bg=theme.BACKGROUND,
            fg=theme.DANGER, font=("DejaVu Sans", 9), anchor="w", justify="left",
        ).pack(fill="x", padx=8, pady=12)

    def _fill(self) -> None:
        sessions = list(self._sessions)
        # Calls we missed while this client was not connected live only in the
        # missed-calls endpoint, so fold them in without duplicating history.
        known = {s.call_id for s in sessions if s.call_id}
        for missed in store.missed_calls:
            if missed.call_id and missed.call_id not in known:
                sessions.append(missed)
                known.add(missed.call_id)
        sessions.sort(key=lambda s: s.started_at or 0, reverse=True)

        key = tuple(
            (s.call_id, s.status, s.started_at, s.duration_ms, s.peer_id,
             s.peer_name or "", s.call_type or "")
            for s in sessions
        )
        if key == self._render_key:
            return
        self._render_key = key
        self.list.clear()
        body = self.list.body

        if not sessions:
            tk.Label(
                body,
                text="No calls yet.\nOpen a private chat and press Call to ring someone.",
                bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
                anchor="w", justify="left",
            ).pack(fill="x", padx=8, pady=16)
            return
        for session in sessions:
            CallRow(body, session, self).pack(fill="x", padx=6, pady=3)

    # ------------------------------------------------------------------
    def call_back(self, session: Optional[CallSession] = None) -> None:
        if session is None:
            return
        peer_id = session.peer_id
        if not peer_id:
            toast(self, "This call has no peer to ring back.", "warn")
            return
        peer = store.find_friend(peer_id)
        name = peer.label if peer is not None else (session.peer_name or peer_id)
        avatar = (peer.avatar if peer is not None else session.peer_avatar) or store.avatar_for(peer_id)
        active = store.start_call(peer_id, name, avatar, session.call_type or "audio")
        dialog = CallDialog(self, self.shell, active, outgoing=True)
        dialog.show()
        self.refresh()

    def on_presence(self, _user_id: str) -> None:
        return


class CallDialog(ModalDialog):
    """The in-call window: ringing, connected, and the end button.

    The dialog owns one :class:`freetime.call_media.CallMediaSession`.  The
    offer/answer travel through the existing call endpoints; once both sides
    have applied a description the peer connection carries Opus audio over
    DTLS-SRTP, exactly like the Android clients.
    """

    def __init__(self, parent, shell, session: CallSession, outgoing: bool = True,
                 media: Any = None) -> None:
        self.shell = shell
        self.app = shell.app if shell is not None else None
        self.session = session
        self.outgoing = outgoing
        self.media = media
        self._closed = False
        self._answer_applied = False
        self._poll_after: Optional[str] = None
        self._tick_after: Optional[str] = None
        super().__init__(parent, "Call", width=420, height=430)
        self._compose()
        self.protocol("WM_DELETE_WINDOW", self.end_call)
        self._register_with_shell()
        self._start()
        self._tick()

    def _compose(self) -> None:
        peer_name = self.session.peer_name or self.session.peer_id or "Unknown"
        body = self.body
        body.grid_columnconfigure(0, weight=1)
        box = tk.Frame(body, bg=theme.PANEL)
        box.grid(row=0, column=0, pady=(8, 0))
        self.avatar = Avatar(
            box,
            name=peer_name,
            url=self.session.peer_avatar or store.avatar_for(self.session.peer_id),
            size=88,
            bg=theme.PANEL,
        )
        self.avatar.pack()
        self.name_label = tk.Label(
            box, text=peer_name, bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 16, "bold"),
        )
        self.name_label.pack(pady=(12, 2))
        self.status_label = tk.Label(
            box, text=self.session.describe(), bg=theme.PANEL, fg=theme.PURPLE,
            font=("DejaVu Sans", 10),
        )
        self.status_label.pack()
        self.duration_label = tk.Label(
            box, text="", bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans Mono", 11),
        )
        self.duration_label.pack(pady=(8, 0))
        self.hint_label = tk.Label(
            body,
            text="",
            bg=theme.PANEL, fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8),
            wraplength=340, justify="center",
        )
        self.hint_label.grid(row=1, column=0, pady=(18, 0))

        self.add_button("End call", self.end_call, "danger")

    # -- registry ----------------------------------------------------------
    def _register_with_shell(self) -> None:
        call_id = self.session.call_id
        if not call_id or self.shell is None:
            return
        register = getattr(self.shell, "register_call_dialog", None)
        if callable(register):
            register(call_id, self)

    def _unregister_with_shell(self) -> None:
        call_id = self.session.call_id
        if not call_id or self.shell is None:
            return
        unregister = getattr(self.shell, "unregister_call_dialog", None)
        if callable(unregister):
            unregister(call_id, self)

    # -- start -------------------------------------------------------------
    def _start(self) -> None:
        if self.session.call_id:
            # An accepted incoming call: the IncomingCallDialog already built
            # the media session and sent the answer.
            if self.session.status != CALL_ACTIVE:
                self.session.status = CALL_ACTIVE
            if not self.session.connected_at:
                self.session.connected_at = int(time.time() * 1000)
            self._refresh()
            self._poll()
            return
        if not self.outgoing:
            self._poll()
            return
        self._begin_outgoing()

    def _begin_outgoing(self) -> None:
        if self.app is None:
            return
        self._set_status("Preparing audio…")
        self._set_hint("Setting up microphone and speaker")

        def prepare():
            from .. import call_media

            if not call_media.available():
                raise RuntimeError(call_media.unavailable_reason())
            media = call_media.CallMediaSession()
            try:
                offer = media.create_offer()
            except Exception:
                media.close()
                raise
            return media, offer

        def prepared(result: Any) -> None:
            if self._closed:
                media, _ = result
                _close_media(media)
                return
            media, offer = result
            self.media = media
            self._set_status(f"Ringing {self.session.label()}…")
            self._set_hint("")

            def send():
                return api.initiate_call(
                    self.session.peer_id,
                    self.session.call_type or "audio",
                    offer,
                )

            def sent(result: Any) -> None:
                if self._closed:
                    return
                ok, data = result
                if not ok:
                    message = data.get("error") if isinstance(data, dict) else str(data)
                    self._set_status(f"Call failed: {message}", theme.DANGER)
                    self._set_hint("")
                    self._close_media()
                    store.finish_call("failed")
                    self.after(2500, self.end_call)
                    return
                call_id = ""
                if isinstance(data, dict):
                    call_id = str(data.get("callId") or data.get("call_id") or "")
                if call_id:
                    self.session.call_id = call_id
                    store.attach_call(self.session)
                    self._register_with_shell()
                self._refresh()
                self._poll()

            self.app.run_async(send, sent, lambda exc: self._fail(exc))

        self.app.run_async(prepare, prepared, lambda exc: self._fail(exc))

    def _fail(self, exc: Exception) -> None:
        if self._closed:
            return
        self._set_status(f"Call failed: {exc}", theme.DANGER)
        self._set_hint("")
        self._close_media()
        store.finish_call("failed")
        self.after(2500, self.end_call)

    # -- signalling --------------------------------------------------------
    def apply_answer(self, answer: Any) -> None:
        """The peer answered; apply their SDP exactly once."""
        if self._closed or self._answer_applied:
            return
        self._answer_applied = True
        media = self.media
        if media is None or not answer:
            self._mark_active(media_ok=False)
            return
        self._set_status("Connecting audio…")

        def work():
            media.set_remote_answer(answer)
            return True

        def done(_result: Any) -> None:
            if self._closed:
                return
            self._mark_active(media_ok=True)

        def failed(exc: Exception) -> None:
            if self._closed:
                return
            self._mark_active(media_ok=False)

        if self.app is not None:
            self.app.run_async(work, done, failed)
        else:
            try:
                work()
                self._mark_active(media_ok=True)
            except Exception:
                self._mark_active(media_ok=False)

    def apply_ice(self, candidate: Any) -> None:
        if self._closed or not candidate or self.media is None:
            return
        media = self.media
        if self.app is not None:
            self.app.run_async(lambda: media.add_ice_candidate(candidate))
        else:
            try:
                media.add_ice_candidate(candidate)
            except Exception:
                pass

    def _mark_active(self, media_ok: bool) -> None:
        self.session.status = CALL_ACTIVE
        if not self.session.connected_at:
            self.session.connected_at = int(time.time() * 1000)
        store.answer_call(self.session.call_id)
        self._refresh()
        if media_ok:
            self._set_hint("Secure audio connected")
        else:
            self._set_hint("Connected, but audio could not start on this device")

    def _poll(self) -> None:
        if self._closed or not self.session.call_id or self.app is None:
            return
        call_id = self.session.call_id

        def done(result: Any) -> None:
            if self._closed:
                return
            ok, data = result
            if ok and isinstance(data, dict):
                status = str(data.get("status") or "").lower()
                if status == "answered":
                    if not self._answer_applied:
                        self.apply_answer(data.get("answer"))
                elif status == "rejected":
                    self.remote_ended(CALL_REJECTED)
                    return
                elif status in ("ended", "missed", "failed"):
                    self.remote_ended(CALL_ENDED if status == "ended" else CALL_MISSED)
                    return
            self._poll_after = self.after(2000, self._poll)

        self.app.run_async(lambda: api.call_state(call_id), done)

    def remote_ended(self, status: str) -> None:
        """The other participant hung up, declined, or the call expired."""
        if self._closed:
            return
        self._closed = True
        self._cancel_timers()
        self._close_media()
        self.session.status = status
        self.session.ended_at = int(time.time() * 1000)
        store.finish_call(status, self.session.call_id)
        self._unregister_with_shell()
        try:
            self.status_label.configure(text=self.session.describe(), fg=theme.DANGER)
            self.duration_label.configure(text="")
            self._set_hint("")
            self.after(1200, self._final_destroy)
        except Exception:
            self._final_destroy()

    def _final_destroy(self) -> None:
        try:
            super().destroy()
        except Exception:
            pass

    def _refresh(self) -> None:
        if self._closed:
            return
        try:
            self.status_label.configure(text=self.session.describe())
        except Exception:
            pass

    def _set_status(self, text: str, colour: str = theme.PURPLE) -> None:
        try:
            self.status_label.configure(text=text, fg=colour)
        except Exception:
            pass

    def _set_hint(self, text: str) -> None:
        try:
            self.hint_label.configure(text=text)
        except Exception:
            pass

    def _tick(self) -> None:
        if self._closed:
            return
        if self.session.status == CALL_ACTIVE and self.session.connected_at:
            elapsed = int(time.time() * 1000) - self.session.connected_at
            try:
                self.duration_label.configure(text=_duration(elapsed))
            except Exception:
                pass
        try:
            self._tick_after = self.after(1000, self._tick)
        except Exception:
            pass

    def _cancel_timers(self) -> None:
        for attr in ("_poll_after", "_tick_after"):
            handle = getattr(self, attr, None)
            setattr(self, attr, None)
            if handle:
                try:
                    self.after_cancel(handle)
                except Exception:
                    pass

    def _close_media(self) -> None:
        media, self.media = self.media, None
        _close_media(media)

    def end_call(self) -> None:
        """Hang up locally, tell the server, and close the window."""
        if self._closed:
            try:
                self.destroy()
            except Exception:
                pass
            return
        self._closed = True
        self._cancel_timers()
        self._close_media()
        call_id = self.session.call_id
        store.finish_call(CALL_ENDED, call_id)
        self._unregister_with_shell()
        if call_id and self.app is not None:
            self.app.run_async(lambda: api.end_call(call_id))
        try:
            self.destroy()
        except Exception:
            pass

    def destroy(self) -> None:
        self._closed = True
        self._cancel_timers()
        self._close_media()
        self._unregister_with_shell()
        try:
            super().destroy()
        except Exception:
            pass


class IncomingCallDialog(ModalDialog):
    """A ringing call: accept or decline."""

    def __init__(self, parent, shell, session: CallSession) -> None:
        self.shell = shell
        self.app = shell.app if shell is not None else None
        self.session = session
        self._closed = False
        self._poll_after: Optional[str] = None
        self._accepting = False
        super().__init__(parent, "Incoming call", width=420, height=400)
        self._compose()
        self.protocol("WM_DELETE_WINDOW", self.decline)
        self._register_with_shell()
        self._poll()

    def _compose(self) -> None:
        peer_name = self.session.peer_name or self.session.peer_id or "Unknown"
        body = self.body
        body.grid_columnconfigure(0, weight=1)
        box = tk.Frame(body, bg=theme.PANEL)
        box.grid(row=0, column=0, pady=(8, 0))
        Avatar(
            box,
            name=peer_name,
            url=self.session.peer_avatar or store.avatar_for(self.session.peer_id),
            size=88,
            bg=theme.PANEL,
        ).pack()
        tk.Label(
            box, text=peer_name, bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 16, "bold"),
        ).pack(pady=(12, 2))
        kind = "Video" if self.session.call_type == "video" else "Audio"
        self.status_label = tk.Label(
            box, text=f"Incoming {kind.lower()} call…", bg=theme.PANEL,
            fg=theme.PURPLE, font=("DejaVu Sans", 10),
        )
        self.status_label.pack()

        self.decline_button = self.add_button("Decline", self.decline, "danger")
        self.accept_button = self.add_button("Accept", self.accept, "success")

    def _register_with_shell(self) -> None:
        call_id = self.session.call_id
        if not call_id or self.shell is None:
            return
        register = getattr(self.shell, "register_call_dialog", None)
        if callable(register):
            register(call_id, self)

    def _unregister_with_shell(self) -> None:
        call_id = self.session.call_id
        if not call_id or self.shell is None:
            return
        unregister = getattr(self.shell, "unregister_call_dialog", None)
        if callable(unregister):
            unregister(call_id, self)

    def _poll(self) -> None:
        if self._closed or not self.session.call_id or self.app is None:
            return
        call_id = self.session.call_id

        def done(result: Any) -> None:
            if self._closed or self._accepting:
                return
            ok, data = result
            if ok and isinstance(data, dict):
                status = str(data.get("status") or "").lower()
                if status in ("rejected", "ended", "missed", "failed"):
                    self.remote_ended(status)
                    return
            self._poll_after = self.after(2000, self._poll)

        self.app.run_async(lambda: api.call_state(call_id), done)

    def accept(self) -> None:
        if self._closed or self._accepting:
            return
        call_id = self.session.call_id
        if not call_id or self.app is None:
            self.decline()
            return
        self._accepting = True
        try:
            self.status_label.configure(text="Connecting audio…")
            self.accept_button.configure(state="disabled")
            self.decline_button.configure(state="disabled")
        except Exception:
            pass

        def work():
            from .. import call_media

            if not call_media.available():
                raise RuntimeError(call_media.unavailable_reason())
            media = call_media.CallMediaSession()
            try:
                offer = self.session.offer
                if not offer:
                    ok, data = api.call_state(call_id)
                    if ok and isinstance(data, dict):
                        offer = data.get("offer")
                if not offer:
                    raise RuntimeError("the caller did not send audio details")
                answer = media.create_answer(offer)
                ok, data = api.answer_call(call_id, answer)
                if not ok:
                    message = data.get("error") if isinstance(data, dict) else str(data)
                    raise RuntimeError(message or "could not answer the call")
                return media
            except Exception:
                media.close()
                raise

        def done(media: Any) -> None:
            if self._closed:
                _close_media(media)
                return
            self._accepting = False
            self.session.status = CALL_ACTIVE
            self.session.connected_at = int(time.time() * 1000)
            store.answer_call(call_id)
            parent = self._parent
            shell = self.shell
            self._closed = True
            self._cancel_poll()
            self._unregister_with_shell()
            try:
                super().destroy()
            except Exception:
                pass
            dialog = CallDialog(parent, shell, self.session, outgoing=False, media=media)
            dialog.show()

        def failed(exc: Exception) -> None:
            if self._closed:
                return
            self._accepting = False
            try:
                self.status_label.configure(text=f"Could not answer: {exc}", fg=theme.DANGER)
                self.accept_button.configure(state="normal")
                self.decline_button.configure(state="normal")
            except Exception:
                pass

        self.app.run_async(work, done, failed)

    def remote_ended(self, status: str) -> None:
        if self._closed:
            return
        self._closed = True
        self._cancel_poll()
        self._unregister_with_shell()
        store.finish_call(
            CALL_REJECTED if status == "rejected" else CALL_ENDED,
            self.session.call_id,
        )
        toast(self, "The call ended", "info")
        try:
            super().destroy()
        except Exception:
            pass

    def decline(self) -> None:
        if self._closed:
            return
        self._closed = True
        self._cancel_poll()
        call_id = self.session.call_id
        store.finish_call(CALL_REJECTED, call_id)
        self._unregister_with_shell()
        if call_id and self.app is not None:
            self.app.run_async(lambda: api.reject_call(call_id, "Declined"))
        try:
            super().destroy()
        except Exception:
            pass

    def _cancel_poll(self) -> None:
        handle, self._poll_after = self._poll_after, None
        if handle:
            try:
                self.after_cancel(handle)
            except Exception:
                pass

    def destroy(self) -> None:
        self._closed = True
        self._cancel_poll()
        self._unregister_with_shell()
        try:
            super().destroy()
        except Exception:
            pass


def _close_media(media: Any) -> None:
    """Close a media session without letting a stuck loop block the UI."""
    if media is None:
        return
    try:
        media.close()
    except Exception:
        pass
