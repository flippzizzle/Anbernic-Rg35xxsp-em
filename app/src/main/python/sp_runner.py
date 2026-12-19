"""
Real CPython 3.11 game runner for SP App Lab.

Executes complete, unmodified imported Anbernic Python scripts via runpy.run_path,
streams stdout/stderr live to the Developer Console, installs the SDL2 and Pygame
Android display bridges, and reports full Python tracebacks on any failure.
"""

from __future__ import annotations

import os
import runpy
import sys
import traceback
from typing import Dict, List

from sp_pygame_bridge import build_pygame_module, uninstall_pygame_modules
from sp_sdl2_bridge import StopRequestedError, install_sdl2_hooks, restore_sdl2_hooks


class _ConsoleStream:
    def __init__(self, backend, is_error: bool, captured_lines: List[str]):
        self._backend = backend
        self._is_error = is_error
        self._captured = captured_lines
        self._buf = ""

    def write(self, data: str) -> int:
        if not data:
            return 0
        self._buf += str(data)
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            if line:
                self._captured.append(line)
                if self._is_error:
                    self._backend.logError(line)
                else:
                    self._backend.logInfo(line)
        return len(data)

    def flush(self) -> None:
        if self._buf:
            line = self._buf
            self._buf = ""
            self._captured.append(line)
            if self._is_error:
                self._backend.logError(line)
            else:
                self._backend.logInfo(line)

    def isatty(self) -> bool:
        return False


def run_game(app_dir: str, entry_path: str, backend) -> Dict[str, str]:
    """Execute the actual unmodified game entry point under embedded CPython 3.11."""
    orig_cwd = os.getcwd()
    orig_argv = list(sys.argv)
    orig_path = list(sys.path)
    orig_stdout = sys.stdout
    orig_stderr = sys.stderr
    orig_modules = set(sys.modules.keys())

    script_dir = os.path.dirname(os.path.abspath(entry_path))
    captured_lines: List[str] = []

    sys.stdout = _ConsoleStream(backend, False, captured_lines)
    sys.stderr = _ConsoleStream(backend, True, captured_lines)

    install_sdl2_hooks(backend)
    build_pygame_module(backend)

    # Clear any stale cached game modules inside app_dir
    try:
        os.chdir(script_dir)
        sys.argv = [entry_path]
        for p in (app_dir, script_dir):
            if p not in sys.path:
                sys.path.insert(0, p)

        runpy.run_path(entry_path, run_name="__main__")

        sys.stdout.flush()
        sys.stderr.flush()
        if not backend.hasPresented() and captured_lines:
            backend.renderTerminalText("\n".join(captured_lines))
        return {"status": "ok"}

    except StopRequestedError:
        backend.logInfo("[game stopped]")
        return {"status": "stopped"}

    except SystemExit as exc:
        code = exc.code
        sys.stdout.flush()
        sys.stderr.flush()
        if code in (None, 0):
            if not backend.hasPresented() and captured_lines:
                backend.renderTerminalText("\n".join(captured_lines))
            return {"status": "ok"}
        tb = traceback.format_exc()
        return {
            "status": "error",
            "summary": f"SystemExit({code})",
            "traceback": tb,
        }

    except BaseException as exc:
        sys.stdout.flush()
        sys.stderr.flush()
        tb = traceback.format_exc()
        summary = f"{type(exc).__name__}: {exc}"
        return {
            "status": "error",
            "summary": summary,
            "traceback": tb,
        }

    finally:
        sys.stdout = orig_stdout
        sys.stderr = orig_stderr
        sys.argv = orig_argv
        sys.path[:] = orig_path
        restore_sdl2_hooks()
        uninstall_pygame_modules()
        # Evict game-imported modules so relaunching starts clean
        for mod_name in list(sys.modules.keys()):
            if mod_name not in orig_modules:
                mod = sys.modules.get(mod_name)
                mod_file = getattr(mod, "__file__", None) or ""
                if mod_file.startswith(app_dir) or mod_file.startswith(script_dir):
                    sys.modules.pop(mod_name, None)
        try:
            os.chdir(orig_cwd)
        except Exception:
            pass
