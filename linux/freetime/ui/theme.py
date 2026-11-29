"""FreeTime visual language for Tkinter.

Purple, grey and black, as used by the Android client.  Tk does not do CSS, so
the palette lives here and every widget pulls from it instead of hard-coding a
colour.  Buttons are drawn as flat ``tk.Button`` widgets with hand-rolled hover
states; frames are plain rectangles, which keeps the client dependency-free.
"""

from __future__ import annotations

from tkinter import font as tkfont

# --- palette ---------------------------------------------------------------
PURPLE = "#8B6CFF"
PURPLE_HOVER = "#A08BFF"
PURPLE_DARK = "#6647E0"
PURPLE_SOFT = "#302550"
CYAN = "#4FE3E3"

BLACK = "#07070B"
BACKGROUND = "#0A0A11"
PANEL = "#11111C"
SURFACE = "#191926"
SURFACE_RAISED = "#232333"
SURFACE_HOVER = "#2E2E43"

BORDER = "#2C2C40"
BORDER_LIGHT = "#41415C"

TEXT = "#F6F6FB"
TEXT_MUTED = "#A4A4BA"
TEXT_FAINT = "#717188"
WHITE = "#FFFFFF"

DANGER = "#FF5C7A"
DANGER_HOVER = "#FF7A92"
SUCCESS = "#3DDC84"
WARNING = "#F5A623"
ONLINE = "#3DDC84"
AWAY = "#F5A623"
BUSY = "#FF5C7A"
OFFLINE = "#5A5478"

RADIUS = 10

# --- fonts -----------------------------------------------------------------
FONT_FAMILY = "DejaVu Sans"
FONT_MONO = "DejaVu Sans Mono"

_FONTS: dict[str, tkfont.Font] = {}


def font(size: int = 10, weight: str = "normal", mono: bool = False) -> tkfont.Font:
    key = f"{'mono' if mono else 'sans'}-{size}-{weight}"
    if key not in _FONTS:
        _FONTS[key] = tkfont.Font(
            family=FONT_MONO if mono else FONT_FAMILY, size=size, weight=weight
        )
    return _FONTS[key]


def presence_color(online: bool, status: str = "") -> str:
    cleaned = (status or "").strip().lower()
    if online and cleaned in {"", "online", "available"}:
        return ONLINE
    if online and cleaned in {"away", "idle"}:
        return AWAY
    if online and cleaned in {"busy", "dnd", "do not disturb"}:
        return BUSY
    return OFFLINE


def apply_root_theme(root) -> None:
    """Give the root and ttk widgets the dark FreeTime palette."""
    root.configure(bg=BACKGROUND)
    # Classic (non-ttk) widgets fall back to light system colours and a
    # pure-black focus ring, which reads as a black box around every text
    # field on the dark theme. Set dark defaults for widgets created later;
    # individual widgets may still override them.
    for pattern in ("Entry", "Text", "Listbox", "Spinbox"):
        root.option_add(f"*{pattern}.background", SURFACE)
        root.option_add(f"*{pattern}.foreground", TEXT)
        root.option_add(f"*{pattern}.insertBackground", TEXT)
        root.option_add(f"*{pattern}.selectBackground", PURPLE)
        root.option_add(f"*{pattern}.selectForeground", WHITE)
        root.option_add(f"*{pattern}.highlightColor", PURPLE)
        root.option_add(f"*{pattern}.highlightBackground", BORDER)
        root.option_add(f"*{pattern}.disabledBackground", SURFACE)
        root.option_add(f"*{pattern}.disabledForeground", TEXT_FAINT)
    root.option_add("*Entry.readonlyBackground", SURFACE)
    # Buttons, check boxes and menus also default to light system colours
    # (``#d9d9d9``) and a 1px bevel.  These defaults are invisible on most of
    # our widgets because they set ``bd=0``/``highlightthickness=0``, but a
    # single missed option shows up as a white outline, so make the dark
    # palette the default for the whole classic-widget family.
    for pattern in ("Button", "Checkbutton", "Menubutton", "Menu"):
        root.option_add(f"*{pattern}.background", SURFACE)
        root.option_add(f"*{pattern}.foreground", TEXT)
        root.option_add(f"*{pattern}.activeBackground", SURFACE_HOVER)
        root.option_add(f"*{pattern}.activeForeground", TEXT)
        root.option_add(f"*{pattern}.highlightBackground", BORDER)
        root.option_add(f"*{pattern}.highlightColor", PURPLE)
        root.option_add(f"*{pattern}.borderWidth", 0)
        root.option_add(f"*{pattern}.activeBorderWidth", 0)
    root.option_add("*Toplevel.background", BACKGROUND)
    try:
        from tkinter import ttk

        style = ttk.Style(root)
        try:
            style.theme_use("clam")
        except Exception:
            pass
        style.configure(
            ".",
            background=BACKGROUND,
            foreground=TEXT,
            fieldbackground=SURFACE,
            bordercolor=BORDER,
            lightcolor=BORDER,
            darkcolor=BORDER,
            troughcolor=SURFACE,
            selectbackground=PURPLE,
            selectforeground=WHITE,
            font=font(10),
        )
        style.configure("TFrame", background=BACKGROUND)
        style.configure("Panel.TFrame", background=PANEL)
        style.configure("TLabel", background=BACKGROUND, foreground=TEXT)
        style.configure(
            "Vertical.TScrollbar",
            background=SURFACE_RAISED,
            troughcolor=BACKGROUND,
            bordercolor=BACKGROUND,
            arrowcolor=TEXT_MUTED,
        )
        style.map(
            "Vertical.TScrollbar",
            background=[("active", SURFACE_HOVER)],
        )
        style.configure("TNotebook", background=BACKGROUND, borderwidth=0)
        style.configure("TNotebook.Tab", background=SURFACE, foreground=TEXT_MUTED, padding=(14, 7))
        style.map(
            "TNotebook.Tab",
            background=[("selected", SURFACE_RAISED)],
            foreground=[("selected", TEXT)],
        )
        # Inputs and lists were the roughest part of the old UI: give them a
        # uniform raised surface, generous padding and a purple focus glow.
        style.configure(
            "TEntry",
            fieldbackground=SURFACE,
            foreground=TEXT,
            insertcolor=TEXT,
            bordercolor=BORDER,
            lightcolor=BORDER,
            darkcolor=BORDER,
            padding=(8, 6),
        )
        style.map("TEntry", bordercolor=[("focus", PURPLE)])
        style.configure(
            "TCombobox",
            fieldbackground=SURFACE,
            background=SURFACE_RAISED,
            foreground=TEXT,
            arrowcolor=TEXT_MUTED,
            bordercolor=BORDER,
            padding=(8, 6),
        )
        style.configure(
            "Treeview",
            background=SURFACE,
            fieldbackground=SURFACE,
            foreground=TEXT,
            rowheight=30,
            bordercolor=BORDER,
        )
        style.configure(
            "Treeview.Heading",
            background=SURFACE_RAISED,
            foreground=TEXT_MUTED,
            font=font(9, "bold"),
            padding=(8, 6),
        )
        style.map("Treeview", background=[("selected", PURPLE_SOFT)], foreground=[("selected", TEXT)])
        style.configure("Horizontal.TProgressbar", background=PURPLE, troughcolor=SURFACE_RAISED, bordercolor=BORDER)
        style.configure("TButton", background=SURFACE_RAISED, foreground=TEXT, padding=(10, 6), borderwidth=0)
        style.map("TButton", background=[("active", SURFACE_HOVER)], foreground=[("active", WHITE)])
        style.configure("TLabelframe", background=BACKGROUND, foreground=TEXT_MUTED, bordercolor=BORDER)
        style.configure("TLabelframe.Label", background=BACKGROUND, foreground=TEXT_MUTED, font=font(9, "bold"))
    except Exception:
        pass
