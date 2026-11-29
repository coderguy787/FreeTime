"""Login, two-factor verification, signup and account recovery."""

from __future__ import annotations

import os
import time
from typing import Any, Optional

import tkinter as tk
from PIL import Image, ImageTk

from .. import config
from ..api import api
from ..state import store
from . import theme
from .images import logo_thumb
from .widgets import (
    Card,
    EntryField,
    HoverButton,
    ModalDialog,
    ask_password,
    ask_text,
    show_error,
    show_info,
)

LOGO_PATH = os.path.join(
    os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "assets", "freetime_logo.png"
)

# Accounts without two-factor authentication cannot recover themselves: the
# server rejects /api/auth/recover with 403 and contactSupport=true. Show the
# same support instruction on every client.
SUPPORT_ERROR_CODE = "error852456"
SUPPORT_ERROR_MESSAGE = f"Contact the FreeTime support saying the following error code: {SUPPORT_ERROR_CODE}"


def _message(data: Any, fallback: str = "") -> str:
    if isinstance(data, dict):
        return str(data.get("error") or data.get("message") or data.get("raw") or fallback)
    return fallback or str(data)


def _retry_after_seconds(data: Any) -> int:
    if not isinstance(data, dict):
        return 0
    try:
        return max(0, int(data.get("retryAfter", 0)))
    except (TypeError, ValueError):
        return 0


def _recovery_requires_support(data: Any) -> bool:
    """True when the server refused recovery because 2FA is not enabled."""
    if not isinstance(data, dict):
        return False
    if data.get("contactSupport") is True:
        return True
    if str(data.get("errorCode", "")).lower() == SUPPORT_ERROR_CODE:
        return True
    error = str(data.get("error") or "").lower()
    return "two-factor authentication is not enabled" in error or "2fa is not enabled" in error


class AuthScreen(tk.Frame):
    def __init__(self, app, on_signed_in, notice: str = "") -> None:
        # Child of the app's container, not of the root: the screen is swapped
        # in with ``place``, and a mismatched parent made the first layout pass
        # collapse the screen to its requested size.
        super().__init__(app.container, bg=theme.BACKGROUND)
        self.app = app
        self.on_signed_in = on_signed_in
        self._mode = "login"  # login | totp | signup-totp
        self._temp_user: dict = {}
        self._cooldown_until = 0.0
        self._notice = notice
        self._logo = None
        self._build()

    # ------------------------------------------------------------------
    def _build(self) -> None:
        self.grid_columnconfigure(0, weight=5)
        self.grid_columnconfigure(1, weight=6)
        self.grid_rowconfigure(0, weight=1)

        self.brand = tk.Frame(self, bg=theme.PANEL)
        self.brand.grid(row=0, column=0, sticky="nsew")
        self.form_host = tk.Frame(self, bg=theme.BACKGROUND)
        self.form_host.grid(row=0, column=1, sticky="nsew")

        self._build_brand()
        self._build_login()

    def _build_brand(self) -> None:
        inner = tk.Frame(self.brand, bg=theme.PANEL)
        inner.place(relx=0.5, rely=0.5, anchor="center")
        try:
            image = logo_thumb(LOGO_PATH, 150)
            self._logo = ImageTk.PhotoImage(image, master=self)
            tk.Label(inner, image=self._logo, bg=theme.PANEL).pack(pady=(0, 18))
        except Exception:
            pass
        tk.Label(inner, text="FreeTime", bg=theme.PANEL, fg=theme.WHITE, font=("DejaVu Sans", 30, "bold")).pack()
        tk.Label(
            inner,
            text="Private conversations, on your time.",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 11),
        ).pack(pady=(6, 26))
        tk.Label(
            inner,
            text="FreeTime Linux  ·  v1.0",
            bg=theme.PANEL,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 9),
        ).pack(pady=(20, 0))

    # ------------------------------------------------------------------
    def _clear_form(self) -> None:
        for child in self.form_host.winfo_children():
            child.destroy()

    def _build_login(self) -> None:
        self._mode = "login"
        self._cooldown_until = 0.0
        self._clear_form()
        wrap = tk.Frame(self.form_host, bg=theme.BACKGROUND)
        wrap.place(relx=0.5, rely=0.5, anchor="center")

        card = Card(wrap, padding=26, bg=theme.PANEL)
        card.pack()
        card.configure(width=430)
        body = card.inner

        tk.Label(body, text="Welcome back", bg=theme.PANEL, fg=theme.TEXT, font=("DejaVu Sans", 20, "bold")).pack(
            anchor="w"
        )
        tk.Label(
            body, text="Sign in with your FreeTime account.", bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9)
        ).pack(anchor="w", pady=(2, 18))

        self.username_field = EntryField(
            body,
            label="Username or email",
            value=config.get_last_username(),
            bg=theme.PANEL,
            width=42,
        )
        self.username_field.pack(fill="x", pady=(0, 12))

        self.password_field = EntryField(body, label="Password", show="*", bg=theme.PANEL, width=42)
        self.password_field.pack(fill="x", pady=(0, 6))
        self.password_field.entry.bind("<Return>", lambda _e: self._do_login())

        links = tk.Frame(body, bg=theme.PANEL)
        links.pack(fill="x", pady=(2, 16))
        HoverButton(
            links, text="Forgot username?", command=self._forgot_username, variant="link", padx=0, pady=0
        ).pack(side="left")
        HoverButton(links, text="Forgot password?", command=self._forgot_password, variant="link", padx=0, pady=0).pack(
            side="right"
        )

        self.status = tk.Label(body, text="", bg=theme.PANEL, fg=theme.DANGER, font=("DejaVu Sans", 9), anchor="w", wraplength=360)
        self.status.pack(fill="x", pady=(0, 8))
        if self._notice:
            # Shown once (for example "your saved session expired") and then
            # dropped so going back to this form does not repeat it.
            self.status.configure(text=self._notice, fg=theme.TEXT_MUTED)
            self._notice = ""

        self.login_button = HoverButton(body, text="Log in", command=self._do_login, variant="primary", pady=10)
        self.login_button.pack(fill="x")

        row = tk.Frame(body, bg=theme.PANEL)
        row.pack(fill="x", pady=(14, 0))
        tk.Label(row, text="New to FreeTime?", bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9)).pack(
            side="left"
        )
        HoverButton(row, text="Create account", command=self._signup, variant="link", padx=4, pady=0).pack(side="left")

        self.username_field.focus()

    def _busy(self, button: HoverButton, text: str = "Please wait…") -> None:
        button.configure(state="disabled", text=text)

    def _idle(self, button: HoverButton, text: str) -> None:
        button.configure(state="normal", text=text)

    def _set_status(self, text: str, error: bool = True) -> None:
        try:
            self.status.configure(text=text, fg=theme.DANGER if error else theme.SUCCESS)
        except Exception:
            pass

    def _start_login_cooldown(self, seconds: int, message: str) -> None:
        self._cooldown_until = time.monotonic() + seconds
        self.login_button.configure(state="disabled")
        self._tick_login_cooldown(message)

    def _tick_login_cooldown(self, message: str) -> None:
        try:
            remaining = max(0, int(self._cooldown_until - time.monotonic() + 0.999))
            if remaining <= 0:
                self.login_button.configure(state="normal", text="Log in")
                self._set_status(message)
                return
            self.login_button.configure(text=f"Wait {remaining}s…")
            self.after(1000, lambda: self._tick_login_cooldown(message))
        except (RuntimeError, tk.TclError):
            return

    # ------------------------------------------------------------------
    def _do_login(self) -> None:
        username = self.username_field.get()
        # Passwords are opaque: EntryField.get() strips whitespace, but the
        # Android app sends the typed password verbatim. A password with a
        # leading or trailing space created there would otherwise never match
        # the server's bcrypt hash from this client.
        password = self.password_field.var.get()
        if not username or not password.strip():
            self._set_status("Enter your username and password.")
            return
        # Remember the name even if this attempt fails, so a typo in the
        # password does not cost the user their prefilled account.
        config.save_last_username(username)
        self._busy(self.login_button, "Signing in…")
        self._set_status("")

        def work():
            remember = bool(config.get("remember_me", True))
            ok, data = api.login(username, password, remember_me=remember)
            if not ok and isinstance(data, dict) and "CONCURRENT_LOGIN" in str(data.get("code", "")) + str(data):
                ok, data = api.login(username, password, remember_me=remember, force=True)
            return ok, data

        def done(result) -> None:
            ok, data = result
            self._idle(self.login_button, "Log in")
            if not ok:
                message = _message(data, "Login failed.")
                if message == "Invalid credentials":
                    message += " Check the username/password, including any spaces, and use the same account as in the Android app."
                retry_after = _retry_after_seconds(data)
                if retry_after > 0:
                    self._start_login_cooldown(retry_after, message)
                else:
                    self._set_status(message)
                return
            if data.get("requiresTwoFactor") or data.get("nextStep") == "verify-totp":
                self._temp_user = data.get("user") or {}
                self._show_totp()
                return
            self._complete_login(data)

        def failed(exc: Exception) -> None:
            self._idle(self.login_button, "Log in")
            self._set_status(f"Network error: {exc}")

        self.app.run_async(work, done, failed)

    def _complete_login(self, data: dict) -> None:
        user = data.get("user") or data.get("profile") or self._temp_user or {}
        token = data.get("token") or data.get("accessToken") or ""
        if token:
            config.save_token(str(token))
        if isinstance(user, dict) and user:
            merged = dict(config.get_user_data())
            old_uid = str(merged.get("userId") or merged.get("_id") or "")
            new_uid = str(user.get("userId") or user.get("_id") or user.get("id") or "")
            if old_uid and new_uid and old_uid != new_uid:
                # Never carry the previous account's cached fields (email,
                # avatar, role) into the one that just signed in.
                merged = {}
            merged.update(user)
            # ``/api/login`` returns ``userId`` but the TOTP/authenticator
            # routes return only ``id``. ``config.current_user_id()`` reads
            # userId/_id, so without normalising here a 2FA sign-in saved a
            # token with no account attached to it - the next launch could not
            # tell who was signed in and always showed the login form again.
            uid = str(merged.get("userId") or merged.get("_id") or merged.get("id") or "")
            if uid:
                merged["userId"] = uid
                merged.setdefault("_id", uid)
            config.save_user_data(merged)
            if merged.get("username"):
                config.save_last_username(str(merged["username"]))
        config.save_session_token("")
        store.reset()
        try:
            # Local-only: opening the encrypted database is fast, while the
            # profile/presence calls belong to the main window's background
            # warm-up. Waiting for them here made login feel frozen.
            store.load_session(refresh_remote=False)
        except Exception:
            pass
        self.on_signed_in()

    # ------------------------------------------------------------------
    def _show_totp(self, recovery: bool = False) -> None:
        self._mode = "totp"
        self._clear_form()
        wrap = tk.Frame(self.form_host, bg=theme.BACKGROUND)
        wrap.place(relx=0.5, rely=0.5, anchor="center")
        card = Card(wrap, padding=26, bg=theme.PANEL)
        card.pack()
        body = card.inner
        tk.Label(body, text="Two-factor authentication", bg=theme.PANEL, fg=theme.TEXT, font=("DejaVu Sans", 18, "bold")).pack(
            anchor="w"
        )
        tk.Label(
            body,
            text="Open your authenticator app and enter the 6-digit code. A backup code also works.",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            wraplength=360,
            justify="left",
        ).pack(anchor="w", pady=(4, 18))

        self.totp_field = EntryField(body, label="Authenticator code", bg=theme.PANEL, width=42)
        self.totp_field.pack(fill="x", pady=(0, 8))
        self.totp_field.entry.bind("<Return>", lambda _e: self._do_totp())
        self.totp_field.focus()

        self.status = tk.Label(body, text="", bg=theme.PANEL, fg=theme.DANGER, font=("DejaVu Sans", 9), anchor="w", wraplength=360)
        self.status.pack(fill="x", pady=(0, 8))

        self.totp_button = HoverButton(body, text="Verify", command=self._do_totp, variant="primary", pady=10)
        self.totp_button.pack(fill="x")
        HoverButton(body, text="← Back to login", command=self._build_login, variant="link", padx=0, pady=8).pack(
            anchor="w", pady=(8, 0)
        )

    def _do_totp(self) -> None:
        code = self.totp_field.get()
        if not code:
            self._set_status("Enter the code from your authenticator.")
            return
        self._busy(self.totp_button, "Verifying…")
        self._set_status("")

        def done(result) -> None:
            ok, data = result
            self._idle(self.totp_button, "Verify")
            if not ok:
                self._set_status(_message(data, "That code was not accepted."))
                return
            self._complete_login(data)

        def failed(exc: Exception) -> None:
            self._idle(self.totp_button, "Verify")
            self._set_status(f"Network error: {exc}")

        self.app.run_async(lambda: api.verify_login_totp(code), done, failed)

    # ------------------------------------------------------------------
    def _forgot_password(self) -> None:
        self._start_recovery("password")

    def _forgot_username(self) -> None:
        self._start_recovery("username")

    def _start_recovery(self, mode: str) -> None:
        """Recover a username or reset a password, proving ownership with 2FA.

        Both flows start with the same server call (``/api/auth/recover``). For
        accounts with two-factor authentication the server returns a temporary
        token; the authenticator/backup code is exchanged for a full token
        before the username is shown or the password is changed.
        """
        is_username = mode == "username"
        title = "Recover username" if is_username else "Reset password"
        email = ask_text(self, title, "Enter the email address on your account:")
        if not email:
            return
        dialog = ModalDialog(self, title, width=480, height=240)
        label = tk.Label(
            dialog.body,
            text="Checking your account…",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=theme.font(10),
            wraplength=420,
            justify="left",
        )
        label.pack(fill="x")
        dialog.add_button("Close", dialog.destroy, "ghost")

        def show_unsupported() -> None:
            dialog.destroy()
            show_error(self, "Recovery unavailable", SUPPORT_ERROR_MESSAGE)

        def work():
            return api.recover(email)

        def done(result) -> None:
            ok, data = result
            if not ok:
                if _recovery_requires_support(data):
                    show_unsupported()
                else:
                    label.configure(text=_message(data, "Could not start recovery."), fg=theme.DANGER)
                return
            if data.get("requiresTwoFactor") or data.get("tempToken"):
                label.configure(
                    text="Enter the code from your authenticator app to prove it is you.", fg=theme.TEXT_MUTED
                )
                dialog.add_button("Continue", lambda: _ask_code(data), "primary")
            else:
                label.configure(
                    text="If that address is registered, the server has started the recovery. Check your email.",
                    fg=theme.SUCCESS,
                )

        def _ask_code(login_data: dict) -> None:
            code = ask_text(self, "Authenticator code", "Enter the 6-digit code (or a backup code):")
            if not code:
                return
            dialog.destroy()

            def verify_work():
                return api.verify_login_totp(code, force=True)

            def verify_done(result) -> None:
                ok, data = result
                if not ok:
                    show_error(self, title, _message(data, "That code was not accepted."))
                    return
                if is_username:
                    username = str((data.get("user") or {}).get("username") or "")
                    if not username:
                        ok2, user_data = api.verify_token()
                        if ok2 and isinstance(user_data, dict):
                            username = str((user_data.get("user") or {}).get("username") or "")
                    # Recovery proves identity; it must not leave a signed-in
                    # session behind for a user who only wanted their name.
                    config.clear_tokens()
                    message = (
                        f"Your username is: {username}" if username
                        else "Your username could not be retrieved. Please contact support."
                    )
                    show_info(self, "Your username", message)
                    return
                new_password = ask_password(self, "New password", "Choose a new password (5–15 characters):")
                if not new_password:
                    return

                def reset_work():
                    return api.reset_password(new_password)

                def reset_done(result2) -> None:
                    ok2, data2 = result2
                    if ok2:
                        show_info(self, "Password changed", "Your password has been updated. You can now log in.")
                        self._build_login()
                    else:
                        show_error(self, title, _message(data2, "Could not change the password."))

                self.app.run_async(reset_work, reset_done, lambda e: show_error(self, title, str(e)))

            self.app.run_async(verify_work, verify_done, lambda e: show_error(self, title, str(e)))

        self.app.run_async(work, done, lambda e: label.configure(text=f"Network error: {e}", fg=theme.DANGER))

    # ------------------------------------------------------------------
    def _signup(self) -> None:
        dialog = ModalDialog(self, "Create a FreeTime account", width=500, height=520)
        fields = {}
        for key, label, show in (
            ("username", "Username", ""),
            ("email", "Email", ""),
            ("display", "Display name", ""),
            ("password", "Password (5–10 characters)", "*"),
            ("confirm", "Confirm password", "*"),
        ):
            field = EntryField(dialog.body, label=label, show=show, bg=theme.PANEL, width=44)
            field.pack(fill="x", pady=(0, 10))
            fields[key] = field
        status = tk.Label(dialog.body, text="", bg=theme.PANEL, fg=theme.DANGER, font=("DejaVu Sans", 9), anchor="w", wraplength=420)
        status.pack(fill="x")

        def submit() -> None:
            # Keep passwords exactly as typed; Android does not trim them.
            values = {
                k: f.var.get() if k in ("password", "confirm") else f.get()
                for k, f in fields.items()
            }
            if not all(values.values()):
                status.configure(text="Fill in every field.")
                return
            if values["password"] != values["confirm"]:
                status.configure(text="The passwords do not match.")
                return
            if not (5 <= len(values["password"]) <= 10):
                status.configure(text="The server accepts passwords of 5–10 characters.")
                return
            submit_button.configure(state="disabled", text="Creating…")

            def work():
                return api.signup(
                    values["username"], values["email"], values["display"], values["password"], values["confirm"]
                )

            def done(result) -> None:
                ok, data = result
                submit_button.configure(state="normal", text="Create account")
                if not ok:
                    status.configure(text=_message(data, "Could not create the account."))
                    return
                dialog.destroy()
                self._after_signup(data)

            self.app.run_async(work, done, lambda e: (submit_button.configure(state="normal", text="Create account"), status.configure(text=str(e))))

        submit_button = HoverButton(dialog.footer, text="Create account", command=submit, variant="primary")
        submit_button.pack(side="right", padx=(8, 0))
        HoverButton(dialog.footer, text="Cancel", command=dialog.destroy, variant="ghost").pack(side="right")
        dialog.show()

    def _after_signup(self, data: dict) -> None:
        # Signup returns a temp token and asks the user to enrol an authenticator.
        if data.get("requiresTwoFactor") or data.get("nextStep") in {"setup-authenticator", "verify-totp"}:
            self._enrol_authenticator()
        else:
            self._build_login()

    def _enrol_authenticator(self) -> None:
        def work():
            return api.setup_authenticator()

        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Authenticator setup", _message(data, "Could not start authenticator setup."))
                return
            secret = str(data.get("secret") or "")
            dialog = ModalDialog(self, "Set up your authenticator", width=520, height=360)
            tk.Label(
                dialog.body,
                text="Add this secret to your authenticator app, then enter the 6-digit code it shows.",
                bg=theme.PANEL,
                fg=theme.TEXT_MUTED,
                font=("DejaVu Sans", 10),
                wraplength=460,
                justify="left",
            ).pack(anchor="w", pady=(0, 10))
            if secret:
                box = tk.Label(
                    dialog.body,
                    text=secret,
                    bg=theme.SURFACE,
                    fg=theme.PURPLE,
                    font=("Consolas", 12, "bold"),
                    padx=12,
                    pady=10,
                )
                box.pack(fill="x", pady=(0, 14))
            code_field = EntryField(dialog.body, label="Authenticator code", bg=theme.PANEL, width=40)
            code_field.pack(fill="x")
            code_field.focus()
            status = tk.Label(dialog.body, text="", bg=theme.PANEL, fg=theme.DANGER, font=("DejaVu Sans", 9))
            status.pack(fill="x", pady=(6, 0))

            def verify() -> None:
                code = code_field.get()
                if not code:
                    return
                verify_button.configure(state="disabled", text="Verifying…")

                def done2(result2) -> None:
                    ok2, data2 = result2
                    verify_button.configure(state="normal", text="Finish")
                    if not ok2:
                        status.configure(text=_message(data2, "That code was not accepted."))
                        return
                    dialog.destroy()
                    self._complete_login(data2)

                self.app.run_async(lambda: api.verify_authenticator(code), done2, lambda e: status.configure(text=str(e)))

            verify_button = HoverButton(dialog.footer, text="Finish", command=verify, variant="primary")
            verify_button.pack(side="right")
            code_field.entry.bind("<Return>", lambda _e: verify())
            dialog.show()

        self.app.run_async(work, done, lambda e: show_error(self, "Authenticator setup", str(e)))
