"""Root window and the small amount of shared plumbing screens need."""

from __future__ import annotations

import os
import threading
from concurrent.futures import ThreadPoolExecutor
from typing import Any, Callable, Optional

import tkinter as tk
from PIL import Image, ImageTk

from .. import config
from ..logging_setup import setup_logging
from ..models import User
from ..state import store
from . import theme
from .images import logo_thumb
from .widgets import toast

ASSETS = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "assets")
LOGO_PATH = os.path.join(ASSETS, "freetime_logo.png")


class FreeTimeApp(tk.Tk):
    """The one Tk root; screens are frames swapped inside it."""

    def __init__(self) -> None:
        super().__init__()
        setup_logging(
            level=os.environ.get("FREETIME_LOG_LEVEL", "WARNING"),
            log_file=os.environ.get("FREETIME_LOG_FILE") or None,
        )
        self.title("FreeTime")
        self.geometry("1180x760")
        self.minsize(980, 640)
        theme.apply_root_theme(self)
        self._executor = ThreadPoolExecutor(max_workers=8, thread_name_prefix="freetime-ui")
        # The first keyring read is a D-Bus round trip that can stall for
        # hundreds of milliseconds. Warm it while the login screen is being
        # drawn so token reads during login/socket setup are memory hits.
        try:
            from .. import secrets

            secrets.warm_async()
        except Exception:
            pass
        self._icon = None
        self._set_icon()

        self.container = tk.Frame(self, bg=theme.BACKGROUND)
        self.container.pack(fill="both", expand=True)
        self._screen = None
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self._restore_session()

    # -- icon --------------------------------------------------------------
    def _set_icon(self) -> None:
        try:
            image = logo_thumb(LOGO_PATH, 128)
            self._icon = ImageTk.PhotoImage(image, master=self)
            self.iconphoto(True, self._icon)
        except Exception:
            pass

    # -- background work ---------------------------------------------------
    def run_async(
        self,
        work: Callable[[], Any],
        on_done: Optional[Callable[[Any], None]] = None,
        on_error: Optional[Callable[[Exception], None]] = None,
    ) -> None:
        """Run ``work`` off the Tk thread and deliver the result on it."""

        def runner() -> None:
            try:
                result = work()
            except Exception as exc:  # noqa: BLE001 - surfaced by the caller
                if on_error is not None:
                    self.after(0, lambda e=exc: on_error(e))
                return
            if on_done is not None:
                self.after(0, lambda r=result: on_done(r))

        self._executor.submit(runner)

    # -- screens -----------------------------------------------------------
    def _swap(self, screen: tk.Frame) -> None:
        if self._screen is not None:
            self._screen.destroy()
        self._screen = screen
        # Fill the container exactly. ``pack`` left the newly created screen
        # laid out at its *requested* size (545x1) even though the toplevel was
        # already 1180x760, so every section stayed squeezed into the top-left
        # corner until the window was resized. ``place`` with relative sizing
        # arranges the screen at its real size immediately and keeps it filling
        # the container when the window is resized.
        screen.place(x=0, y=0, relwidth=1, relheight=1)

    def show_auth(self, notice: str = "") -> None:
        from .auth import AuthScreen

        self._swap(AuthScreen(self, on_signed_in=self.show_main, notice=notice))

    def show_main(self) -> None:
        from .main_window import MainWindow

        # Restoring a saved session reaches this path without going through the
        # login form, so make sure the cached account (and its local message
        # database) is loaded before the shell reads ``store.user``.
        if not store.user.user_id:
            try:
                store.load_session(refresh_remote=False)
            except Exception:
                pass
        self._start_offline_services()
        self._swap(MainWindow(self, on_logout=self.show_auth))

    def _start_offline_services(self) -> None:
        """Enable local-first private messaging and the health heartbeat."""
        if getattr(self, "_offline_started", False):
            return
        self._offline_started = True
        try:
            from .. import offline, peer_delivery

            def _status(up):
                try:
                    self.after(
                        0,
                        lambda: toast(
                            self,
                            "FreeTime servers are back online"
                            if up
                            else "Servers offline — private messages stay local; groups, sync and profile updates are disabled",
                            "ok" if up else "warn",
                        ),
                    )
                except Exception:
                    pass

            offline.offline.on_status_change = _status
            offline.offline.start()
            peer_delivery.peer_delivery.start()

            def _peer_message(payload):
                try:
                    from .. import socket_client as sc

                    sc.bus.emit(sc.EV_MESSAGE, payload)
                except Exception:
                    pass

            peer_delivery.peer_delivery.on_message = _peer_message
        except Exception:
            pass

    # -- session restore ---------------------------------------------------
    def _restore_session(self) -> None:
        """Open the last signed-in account instead of always asking to log in.

        A saved bearer token is the whole point of "remember me": the client
        used to keep it on disk but ignore it at startup, so every launch
        looked like the account had been forgotten. The cached profile is
        enough to paint the shell immediately; the token is then checked in
        the background, and only an explicit 401 signs the user out. A network
        failure leaves the cached session intact so the app still works
        offline.
        """
        try:
            token = config.get_token()
        except Exception:
            token = ""
        if not token:
            self.show_auth()
            return

        if config.current_user_id():
            try:
                store.load_session(refresh_remote=False)
            except Exception:
                pass
            self.show_main()
            self._validate_saved_session()
            return

        # A token without a cached identity: older 2FA logins stored the user
        # under ``id`` only. Ask the server who it belongs to, then continue
        # straight into the shell.
        self.show_auth()
        self._recover_saved_identity()

    def _validate_saved_session(self) -> None:
        from ..api import api

        checked_token = config.get_token()

        def done(result) -> None:
            # A login, logout or session change while the check was in flight
            # makes this answer stale: never apply it to a different session.
            if config.get_token() != checked_token:
                return
            ok, data = result
            if ok:
                user = data.get("user") if isinstance(data, dict) else None
                if isinstance(user, dict) and user:
                    self._remember_identity(user)
                    screen = self._screen
                    refresh = getattr(screen, "_refresh_me", None)
                    if callable(refresh):
                        try:
                            refresh()
                        except Exception:
                            pass
                return
            code = int(data.get("statusCode") or 0) if isinstance(data, dict) else 0
            if code == 401:
                self._expire_session()
            # Any other failure is treated as transient: the cached session is
            # kept so an offline launch still opens the user's history.

        self.run_async(api.verify_session, done, lambda _exc: None)

    def _recover_saved_identity(self) -> None:
        from ..api import api

        checked_token = config.get_token()

        def done(result) -> None:
            if config.get_token() != checked_token:
                return
            ok, data = result
            user = data.get("user") if isinstance(data, dict) else None
            if ok and isinstance(user, dict) and user:
                self._remember_identity(user)
                try:
                    store.load_session(refresh_remote=False)
                except Exception:
                    pass
                self.show_main()
                return
            code = int(data.get("statusCode") or 0) if isinstance(data, dict) else 0
            if code == 401:
                self._expire_session()

        self.run_async(api.verify_session, done, lambda _exc: None)

    def _remember_identity(self, user: dict) -> None:
        merged = dict(config.get_user_data())
        merged.update(user)
        uid = str(merged.get("userId") or merged.get("_id") or merged.get("id") or "")
        if uid:
            merged["userId"] = uid
            merged.setdefault("_id", uid)
        config.save_user_data(merged)
        if merged.get("username"):
            config.save_last_username(str(merged["username"]))
        try:
            store.user = User.from_dict(merged)
        except Exception:
            pass

    def _expire_session(self) -> None:
        try:
            from ..socket_client import socket_client

            socket_client.disconnect()
        except Exception:
            pass
        try:
            config.clear_tokens()
        except Exception:
            pass
        store.reset()
        self.show_auth("Your saved session has expired. Please log in again.")

    def notify(self, text: str, kind: str = "info") -> None:
        toast(self, text, kind)

    def _on_close(self) -> None:
        try:
            from ..socket_client import socket_client

            socket_client.disconnect()
        except Exception:
            pass
        self._executor.shutdown(wait=False, cancel_futures=True)
        self.destroy()


def run() -> None:
    app = FreeTimeApp()
    app.mainloop()
