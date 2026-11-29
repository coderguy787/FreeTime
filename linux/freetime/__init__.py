"""FreeTime Linux desktop client.

The package is split into a UI-free core (API, models, state, crypto, sync)
and a Tkinter front end under :mod:`freetime.ui`.  The core never imports
Tkinter, so it can be exercised headlessly.
"""

__version__ = "1.0.0"
