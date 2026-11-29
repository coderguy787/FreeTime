#!/usr/bin/env python3
"""FreeTime desktop client launcher.

Run from this directory:

    python3 run.py

The client always connects to the production master server configured in
:mod:`freetime.config`. The GUI itself lives in :mod:`freetime.ui`; this file
only handles the command-line options shared with the other FreeTime clients.
"""

from __future__ import annotations

import os
import sys

# Make ``python3 run.py`` work from any current directory without requiring an
# editable install.
HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from freetime import config  # noqa: E402
from freetime.ui.app import FreeTimeApp  # noqa: E402


def main(argv=None) -> int:
    parser = config.build_parser()
    args = parser.parse_args(argv)

    if args.reset:
        config.clear_tokens()
        config.clear_user_data()
    if args.log_level:
        os.environ["FREETIME_LOG_LEVEL"] = str(args.log_level).upper()
    if args.log_file:
        os.environ["FREETIME_LOG_FILE"] = args.log_file

    app = FreeTimeApp()
    app.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
