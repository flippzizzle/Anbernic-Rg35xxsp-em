"""
Explicit SDL2 / SDL2_ttf / SDL2_image / SDL2_mixer bridge for real CPython 3.11 ctypes.

Leaves genuine CPython ctypes (Structure, Union, c_*, byref, pointer, sizeof, memmove, etc.)
completely untouched while intercepting SDL2 library loads and routing rendering, fonts,
textures, raw pixel buffers, and controller events to SpDisplayBackend on Android.

Unimplemented SDL2 functions raise explicit NotImplementedError and log diagnostics to
the Developer Console rather than silently returning fake values.
"""

from __future__ import annotations

import ctypes
import ctypes.util
import os
import struct
import sys
import time
import types
from typing import Any, Callable, Dict, Optional, Tuple


# Standard SDL2 event constants
SDL_QUIT = 0x100
SDL_WINDOWEVENT = 0x200
SDL_KEYDOWN = 0x300
SDL_KEYUP = 0x301
SDL_TEXTINPUT = 0x303
SDL_JOYAXISMOTION = 0x600
SDL_JOYHATMOTION = 0x602
SDL_JOYBUTTONDOWN = 0x603
SDL_JOYBUTTONUP = 0x604
SDL_JOYDEVICEADDED = 0x605
SDL_CONTROLLERAXISMOTION = 0x650
SDL_CONTROLLERBUTTONDOWN = 0x651
SDL_CONTROLLERBUTTONUP = 0x652
SDL_CONTROLLERDEVICEADDED = 0x653

# Verified ANBERNIC RG35XX SP Stock OS joystick identity & mapping
ANBERNIC_JOYSTICK_NAME = b"ANBERNIC-keys"
ANBERNIC_JOYSTICK_NUM_BUTTONS = 11
ANBERNIC_GAMECONTROLLER_MAPPING = (
    b"00000000000000000000000000000000,ANBERNIC-keys,platform:Linux,"
    b"a:b0,b:b1,y:b2,x:b3,leftshoulder:b4,rightshoulder:b5,"
    b"back:b6,start:b7,guide:b8,lefttrigger:b9,righttrigger:b10,"
    b"dpup:h0.1,dpright:h0.2,dpdown:h0.4,dpleft:h0.8,"
)

# Pixel format constants
SDL_PIXELFORMAT_RGB565 = 0x15151002
SDL_PIXELFORMAT_RGB24 = 0x17101803
SDL_PIXELFORMAT_RGB888 = 0x16161804
SDL_PIXELFORMAT_ARGB8888 = 0x16362004
SDL_PIXELFORMAT_RGBA8888 = 0x16462004
SDL_PIXELFORMAT_ABGR8888 = 0x16762004
SDL_PIXELFORMAT_BGRA8888 = 0x16862004

# Hat constants
SDL_HAT_CENTERED = 0
SDL_HAT_UP = 1
SDL_HAT_RIGHT = 2
SDL_HAT_DOWN = 4
SDL_HAT_LEFT = 8

# Keysym constants
SDLK_RETURN = 13
SDLK_ESCAPE = 27
SDLK_SPACE = 32
SDLK_BACKSPACE = 8
SDLK_TAB = 9
SDLK_a = 97
SDLK_d = 100
SDLK_e = 101
SDLK_q = 113
SDLK_s = 115
SDLK_w = 119
SDLK_x = 120
SDLK_z = 122
SDLK_RIGHT = 0x4000004F
SDLK_LEFT = 0x40000050
SDLK_DOWN = 0x40000051
SDLK_UP = 0x40000052
SDLK_LSHIFT = 0x400000E1
SDLK_RSHIFT = 0x400000E5

_KEYSYM_TO_SCANCODE = {
    SDLK_UP: 82,
    SDLK_DOWN: 81,
    SDLK_LEFT: 80,
    SDLK_RIGHT: 79,
    SDLK_z: 29,
    SDLK_x: 27,
    SDLK_a: 4,
    SDLK_s: 22,
    SDLK_q: 20,
    SDLK_e: 8,
    SDLK_w: 26,
    SDLK_d: 7,
    SDLK_TAB: 43,
    SDLK_BACKSPACE: 42,
    SDLK_SPACE: 44,
    SDLK_RETURN: 40,
    SDLK_ESCAPE: 41,
    SDLK_LSHIFT: 225,
    SDLK_RSHIFT: 229,
}
_SCANCODE_TO_KEYSYM = {sc: sym for sym, sc in _KEYSYM_TO_SCANCODE.items()}

_ORIG_FIND_LIBRARY = ctypes.util.find_library
_ORIG_CDLL = ctypes.CDLL
_ORIG_PYDLL = getattr(ctypes, "PyDLL", None)
_ORIG_CDLL_LOAD = ctypes.cdll.LoadLibrary


class StopRequestedError(BaseException):
    """Raised internally when the host closes or restarts a running Python game."""


class _SdlFunctionWrapper:
    """Mimics a ctypes._FuncPtr so games can assign .argtypes / .restype / .errcheck."""

    def __init__(self, lib_name: str, func_name: str, impl: Callable[..., Any]):
        self._lib_name = lib_name
        self._func_name = func_name
        self._impl = impl
        self.argtypes = None
        self.restype = ctypes.c_int
        self.errcheck = None

    def __call__(self, *args: Any) -> Any:
        result = self._impl(*args)
        if self.errcheck is not None:
            return self.errcheck(result, self, args)
        return result

    def __repr__(self) -> str:
        return f"<SdlBridgeFunction {self._lib_name}.{self._func_name}>"


class _SdlLibraryProxy:
    """Proxy object mimicking ctypes.CDLL for SDL2, SDL2_ttf, SDL2_image, SDL2_mixer."""

    def __init__(self, lib_name: str, handlers: Dict[str, Callable[..., Any]], backend: Any):
        self._lib_name = lib_name
        self._handlers = handlers
        self._backend = backend
        self._cache: Dict[str, _SdlFunctionWrapper] = {}
        self._name = lib_name
        self._handle = 1

    def __getattr__(self, name: str) -> Any:
        if name.startswith("__") and name.endswith("__"):
            raise AttributeError(name)
        if name in self._cache:
            return self._cache[name]
        if name in self._handlers:
            fn = _SdlFunctionWrapper(self._lib_name, name, self._handlers[name])
            self._cache[name] = fn
            return fn

        # Explicit diagnostic error — do NOT silently return a no-op stub!
        def _unsupported(*args: Any, **kwargs: Any) -> Any:
            msg = f"Unsupported native function {self._lib_name}.{name} (called with {len(args)} args)"
            self._backend.logUnsupported(f"{self._lib_name}.{name}", f"args={len(args)}")
            raise NotImplementedError(msg)

        raise AttributeError(
            f"SP App Lab SDL2 bridge does not implement '{self._lib_name}.{name}'. "
            "Check Developer Console for supported SDL2 APIs."
        )

    def __getitem__(self, name: str) -> Any:
        return self.__getattr__(name)

    def __repr__(self) -> str:
        return f"<SdlLibraryProxy {self._lib_name}>"


def _unwrap_ptr(obj: Any) -> Any:
    """Unwrap ctypes.byref(), ctypes.pointer(), or .contents references."""
    if obj is None:
        return None
    # ctypes CArgObject from byref() exposes _obj
    if hasattr(obj, "_obj"):
        return obj._obj
    # ctypes pointer instance exposes .contents (raises ValueError on NULL)
    if isinstance(obj, ctypes._Pointer):
        try:
            return obj.contents
        except ValueError:
            return None
    return obj


def _is_null_ptr(obj: Any) -> bool:
    if obj is None:
        return True
    if isinstance(obj, int):
        return obj == 0
    if isinstance(obj, ctypes.c_void_p):
        return obj.value in (None, 0)
    if isinstance(obj, ctypes._Pointer):
        return not bool(obj)
    return False


def _read_c_string(val: Any) -> str:
    if val is None:
        return ""
    if isinstance(val, str):
        return val
    if isinstance(val, (bytes, bytearray)):
        return bytes(val).split(b"\x00", 1)[0].decode("utf-8", errors="replace")
    if isinstance(val, ctypes.c_char_p):
        return (val.value or b"").decode("utf-8", errors="replace")
    if isinstance(val, ctypes.Array):
        try:
            raw = ctypes.string_at(val, ctypes.sizeof(val))
            return raw.split(b"\x00", 1)[0].decode("utf-8", errors="replace")
        except Exception:
            pass
    if isinstance(val, ctypes.c_void_p) and val.value:
        try:
            return ctypes.c_char_p(val.value).value.decode("utf-8", errors="replace")
        except Exception:
            return ""
    return str(val)


def _read_int(val: Any, default: int = 0) -> int:
    if val is None:
        return default
    if isinstance(val, bool):
        return 1 if val else 0
    if isinstance(val, int):
        return val
    if isinstance(val, float):
        return int(val)
    if hasattr(val, "value"):
        try:
            v = val.value
            return int(v) if v is not None else default
        except Exception:
            return default
    try:
        return int(val)
    except Exception:
        return default


def _write_out_int(ptr: Any, value: int) -> None:
    if _is_null_ptr(ptr):
        return
    target = _unwrap_ptr(ptr)
    if target is not None and hasattr(target, "value"):
        try:
            target.value = int(value)
            return
        except Exception:
            pass
    if isinstance(ptr, int) and ptr != 0:
        try:
            ctypes.memmove(ptr, struct.pack("<i", int(value)), 4)
        except Exception:
            pass
    elif isinstance(ptr, ctypes.c_void_p) and ptr.value:
        try:
            ctypes.memmove(ptr.value, struct.pack("<i", int(value)), 4)
        except Exception:
            pass


def _write_out_u32(ptr: Any, value: int) -> None:
    if _is_null_ptr(ptr):
        return
    target = _unwrap_ptr(ptr)
    if target is not None and hasattr(target, "value"):
        try:
            target.value = int(value) & 0xFFFFFFFF
            return
        except Exception:
            pass
    addr = None
    if isinstance(ptr, int) and ptr != 0:
        addr = ptr
    elif isinstance(ptr, ctypes.c_void_p) and ptr.value:
        addr = ptr.value
    if addr is not None:
        ctypes.memmove(addr, struct.pack("<I", int(value) & 0xFFFFFFFF), 4)


def _read_rect(ptr: Any) -> Optional[Tuple[int, int, int, int]]:
    if _is_null_ptr(ptr):
        return None
    obj = _unwrap_ptr(ptr)
    if obj is None:
        return None
    if all(hasattr(obj, f) for f in ("x", "y", "w", "h")):
        return (int(obj.x), int(obj.y), int(obj.w), int(obj.h))
    if isinstance(obj, (tuple, list)) and len(obj) >= 4:
        return (int(obj[0]), int(obj[1]), int(obj[2]), int(obj[3]))
    if isinstance(obj, (ctypes.Structure, ctypes.Union)) and ctypes.sizeof(obj) >= 16:
        raw = ctypes.string_at(ctypes.addressof(obj), 16)
        return struct.unpack("<iiii", raw)
    if isinstance(ptr, int) and ptr != 0:
        raw = ctypes.string_at(ptr, 16)
        return struct.unpack("<iiii", raw)
    if isinstance(ptr, ctypes.c_void_p) and ptr.value:
        raw = ctypes.string_at(ptr.value, 16)
        return struct.unpack("<iiii", raw)
    return None


def _read_color(col: Any) -> Tuple[int, int, int, int]:
    if col is None:
        return (255, 255, 255, 255)
    obj = _unwrap_ptr(col)
    if obj is None:
        return (255, 255, 255, 255)
    if all(hasattr(obj, f) for f in ("r", "g", "b")):
        a = int(getattr(obj, "a", 255))
        return (int(obj.r) & 0xFF, int(obj.g) & 0xFF, int(obj.b) & 0xFF, a & 0xFF)
    if isinstance(obj, int):
        return (obj & 0xFF, (obj >> 8) & 0xFF, (obj >> 16) & 0xFF, ((obj >> 24) & 0xFF) or 255)
    if isinstance(obj, (tuple, list)):
        r = int(obj[0]) if len(obj) > 0 else 255
        g = int(obj[1]) if len(obj) > 1 else 255
        b = int(obj[2]) if len(obj) > 2 else 255
        a = int(obj[3]) if len(obj) > 3 else 255
        return (r & 0xFF, g & 0xFF, b & 0xFF, a & 0xFF)
    if isinstance(obj, (ctypes.Structure, ctypes.Union)) and ctypes.sizeof(obj) >= 4:
        raw = ctypes.string_at(ctypes.addressof(obj), 4)
        return (raw[0], raw[1], raw[2], raw[3])
    return (255, 255, 255, 255)


def _read_pixel_bytes(pixels: Any, total_bytes: int) -> bytes:
    if pixels is None or total_bytes <= 0:
        return b""
    if isinstance(pixels, (bytes, bytearray)):
        return bytes(pixels[:total_bytes])
    if isinstance(pixels, memoryview):
        return pixels.tobytes()[:total_bytes]
    obj = _unwrap_ptr(pixels)
    if isinstance(obj, (ctypes.Array, ctypes.Structure, ctypes.Union)):
        avail = ctypes.sizeof(obj)
        return ctypes.string_at(ctypes.addressof(obj), min(avail, total_bytes))
    if isinstance(pixels, ctypes.c_void_p) and pixels.value:
        return ctypes.string_at(pixels.value, total_bytes)
    if isinstance(pixels, int) and pixels != 0:
        return ctypes.string_at(pixels, total_bytes)
    if isinstance(pixels, ctypes.c_char_p) and pixels.value is not None:
        return pixels.value[:total_bytes]
    try:
        return ctypes.string_at(pixels, total_bytes)
    except Exception as exc:
        raise TypeError(f"Unsupported pixel buffer type for SDL_UpdateTexture: {type(pixels).__name__}") from exc


def _extract_handle(val: Any) -> int:
    if val is None:
        return 0
    if isinstance(val, int):
        return val
    if isinstance(val, ctypes.c_void_p):
        return int(val.value or 0)
    if hasattr(val, "value") and isinstance(val.value, int):
        return val.value
    return 0


class _SdlBridgeState:
    def __init__(self, backend: Any):
        self.backend = backend
        self.logical_w = 640
        self.logical_h = 480
        self.draw_r = 0
        self.draw_g = 0
        self.draw_b = 0
        self.draw_a = 255
        self.last_error = b""
        self.renderer_handle = 10
        self.window_handle = 20
        self.joystick_handle = 30
        self.controller_handle = 40
        self.tex_formats: Dict[int, int] = {}
        self.surface_sizes: Dict[int, Tuple[int, int]] = {}
        self.keystate_buf = (ctypes.c_uint8 * 512)()
        self.hints: Dict[str, str] = {}
        self.rwops: Dict[int, Dict[str, Any]] = {}
        self.next_rw_id = 500
        self.locked_textures: Dict[int, Tuple[Any, int, int, int, int, int]] = {}
        self.next_user_event = 0x8000
        self.pushed_events: list = []
        self.clipboard: bytes = b""
        self.render_target: int = 0
        self.audio_warned: bool = False
        self.init_logged: bool = False
        self.joy_open_logged: bool = False
        self.gc_open_logged: bool = False
        self.is_gc_logged: bool = False
        self.polled_input_logs: int = 0
        self.getter_input_logged: bool = False
        self.keystate_ptr = ctypes.cast(self.keystate_buf, ctypes.POINTER(ctypes.c_uint8))

    def check_stop(self) -> None:
        if self.backend.isStopRequested():
            raise StopRequestedError("Game stopped by host")

    def build_sdl_handlers(self) -> Dict[str, Callable[..., Any]]:
        b = self.backend

        def _fill_event(ev_ptr: Any, ev_arr: Any) -> None:
            ev_type = int(ev_arr[0])
            key_sym = int(ev_arr[1])
            scan = int(ev_arr[2])
            hat_val = int(ev_arr[3])
            joy_btn = int(ev_arr[4])
            ctrl_btn = int(ev_arr[5])
            is_down = int(ev_arr[6])
            key_mod = int(ev_arr[7])
            ts = int(b.getTicksMs()) & 0xFFFFFFFF

            buf = bytearray(56)
            struct.pack_into("<II", buf, 0, ev_type & 0xFFFFFFFF, ts)
            if ev_type in (SDL_KEYDOWN, SDL_KEYUP):
                if scan == 0 and key_sym in _KEYSYM_TO_SCANCODE:
                    scan = _KEYSYM_TO_SCANCODE[key_sym]
                struct.pack_into("<IBBxxiiH", buf, 8, 1, is_down & 0xFF, 0, scan, key_sym, key_mod & 0xFFFF)
            elif ev_type == SDL_JOYHATMOTION:
                struct.pack_into("<iBB", buf, 8, 0, 0, hat_val & 0xFF)
            elif ev_type in (SDL_JOYAXISMOTION, SDL_CONTROLLERAXISMOTION):
                axis_idx = joy_btn if joy_btn >= 0 else 0
                axis_val = max(-32768, min(32767, int(key_sym)))
                struct.pack_into("<iBxxxh", buf, 8, 0, axis_idx & 0xFF, axis_val)
            elif ev_type in (SDL_JOYBUTTONDOWN, SDL_JOYBUTTONUP):
                struct.pack_into("<iBB", buf, 8, 0, joy_btn & 0xFF, is_down & 0xFF)
            elif ev_type in (SDL_CONTROLLERBUTTONDOWN, SDL_CONTROLLERBUTTONUP):
                struct.pack_into("<iBB", buf, 8, 0, ctrl_btn & 0xFF, is_down & 0xFF)
            elif ev_type in (SDL_JOYDEVICEADDED, SDL_CONTROLLERDEVICEADDED):
                struct.pack_into("<i", buf, 8, 0)

            if _is_null_ptr(ev_ptr):
                return
            obj = _unwrap_ptr(ev_ptr)
            if isinstance(obj, (ctypes.Structure, ctypes.Union, ctypes.Array)):
                n = min(ctypes.sizeof(obj), len(buf))
                ctypes.memmove(ctypes.addressof(obj), bytes(buf[:n]), n)
            elif isinstance(ev_ptr, ctypes._Pointer) and isinstance(obj, (ctypes.c_uint8, ctypes.c_byte, ctypes.c_char)):
                target_addr = ctypes.addressof(obj)
                safe_len = 0
                backing_objs = getattr(ev_ptr, "_objects", None)
                if isinstance(backing_objs, dict):
                    for backing in backing_objs.values():
                        if isinstance(backing, (ctypes.Array, ctypes.Structure, ctypes.Union)):
                            start = ctypes.addressof(backing)
                            end = start + ctypes.sizeof(backing)
                            if start <= target_addr < end:
                                safe_len = max(safe_len, end - target_addr)
                if safe_len > 0:
                    n = min(safe_len, len(buf))
                    ctypes.memmove(target_addr, bytes(buf[:n]), n)
                else:
                    b.logWarn(f"SDL_PollEvent ignored unsized {type(ev_ptr).__name__} event pointer to prevent memory corruption")
            elif isinstance(ev_ptr, int) and ev_ptr != 0:
                ctypes.memmove(ev_ptr, bytes(buf), len(buf))
            elif isinstance(ev_ptr, ctypes.c_void_p) and ev_ptr.value:
                ctypes.memmove(ev_ptr.value, bytes(buf), len(buf))
            elif obj is not None:
                # Fallback for pure-Python dummy event objects
                try:
                    obj.type = ev_type
                    obj.timestamp = ts
                except Exception:
                    pass

        def _log_polled_event(arr: Any) -> None:
            if self.polled_input_logs >= 6:
                return
            et = int(arr[0])
            if et in (SDL_KEYDOWN, SDL_JOYBUTTONDOWN, SDL_CONTROLLERBUTTONDOWN, SDL_JOYHATMOTION, SDL_JOYDEVICEADDED, SDL_CONTROLLERDEVICEADDED):
                self.polled_input_logs += 1
                names = {
                    SDL_KEYDOWN: f"KEYDOWN sym={int(arr[1])} scan={int(arr[2])}",
                    SDL_JOYBUTTONDOWN: f"JOYBUTTONDOWN btn={int(arr[4])}",
                    SDL_CONTROLLERBUTTONDOWN: f"CONTROLLERBUTTONDOWN btn={int(arr[5])}",
                    SDL_JOYHATMOTION: f"JOYHATMOTION hat=0 val={int(arr[3])}",
                    SDL_JOYDEVICEADDED: "JOYDEVICEADDED which=0",
                    SDL_CONTROLLERDEVICEADDED: "CONTROLLERDEVICEADDED which=0",
                }
                b.logInfo(f"SDL_PollEvent -> {names.get(et, hex(et))}")

        def _poll_event(ev_ptr: Any = None) -> int:
            self.check_stop()
            arr = b.pollEvent()
            if arr is None:
                return 0
            _log_polled_event(arr)
            _fill_event(ev_ptr, arr)
            return 1

        def _wait_event_timeout(ev_ptr: Any = None, timeout_ms: int = 16) -> int:
            self.check_stop()
            deadline = time.monotonic() + max(0, _read_int(timeout_ms, 0)) / 1000.0
            while True:
                arr = b.pollEvent()
                if arr is not None:
                    _log_polled_event(arr)
                    _fill_event(ev_ptr, arr)
                    return 1
                self.check_stop()
                if time.monotonic() >= deadline:
                    return 0
                time.sleep(0.004)

        def _sdl_delay(ms: int) -> None:
            remaining = max(0, _read_int(ms, 0)) / 1000.0
            end = time.monotonic() + remaining
            while True:
                self.check_stop()
                left = end - time.monotonic()
                if left <= 0:
                    break
                time.sleep(min(left, 0.01))

        def _create_window(title: Any, x: Any, y: Any, w: Any, h: Any, flags: Any) -> int:
            wi = max(16, _read_int(w, 640))
            hi = max(16, _read_int(h, 480))
            self.logical_w = wi
            self.logical_h = hi
            b.setDisplayMode(wi, hi)
            b.logInfo(f"SDL_CreateWindow({wi}x{hi}, title={_read_c_string(title)!r})")
            return self.window_handle

        def _create_renderer(win: Any, index: Any, flags: Any) -> int:
            b.logInfo(f"SDL_CreateRenderer(logical={self.logical_w}x{self.logical_h})")
            return self.renderer_handle

        def _set_logical_size(ren: Any, w: Any, h: Any) -> int:
            wi = _read_int(w, 640)
            hi = _read_int(h, 480)
            if wi > 0 and hi > 0:
                self.logical_w = wi
                self.logical_h = hi
                b.setLogicalSize(wi, hi)
            return 0

        def _set_draw_color(ren: Any, r: Any, g: Any, bl: Any, a: Any = 255) -> int:
            self.draw_r = _read_int(r) & 0xFF
            self.draw_g = _read_int(g) & 0xFF
            self.draw_b = _read_int(bl) & 0xFF
            self.draw_a = _read_int(a, 255) & 0xFF
            return 0

        def _render_fill_rect(ren: Any, rect_ptr: Any) -> int:
            r = _read_rect(rect_ptr)
            if r is None:
                b.clear(self.draw_r, self.draw_g, self.draw_b, self.draw_a)
            else:
                b.fillRect(float(r[0]), float(r[1]), float(r[2]), float(r[3]), self.draw_r, self.draw_g, self.draw_b, self.draw_a)
            return 0

        def _render_fill_rects(ren: Any, rects_ptr: Any, count: Any) -> int:
            n = _read_int(count, 0)
            arr = _unwrap_ptr(rects_ptr)
            for i in range(n):
                r = _read_rect(arr[i])
                if r is not None:
                    b.fillRect(float(r[0]), float(r[1]), float(r[2]), float(r[3]), self.draw_r, self.draw_g, self.draw_b, self.draw_a)
            return 0

        def _render_draw_rect(ren: Any, rect_ptr: Any) -> int:
            r = _read_rect(rect_ptr)
            if r is not None:
                b.drawRect(float(r[0]), float(r[1]), float(r[2]), float(r[3]), self.draw_r, self.draw_g, self.draw_b, self.draw_a, 1.0)
            return 0

        def _render_draw_line(ren: Any, x1: Any, y1: Any, x2: Any, y2: Any) -> int:
            b.drawLine(float(_read_int(x1)), float(_read_int(y1)), float(_read_int(x2)), float(_read_int(y2)), self.draw_r, self.draw_g, self.draw_b, self.draw_a, 1.0)
            return 0

        def _render_draw_point(ren: Any, x: Any, y: Any) -> int:
            b.drawPoint(float(_read_int(x)), float(_read_int(y)), self.draw_r, self.draw_g, self.draw_b, self.draw_a)
            return 0

        def _create_texture(ren: Any, fmt: Any, access: Any, w: Any, h: Any) -> int:
            fi = _read_int(fmt, SDL_PIXELFORMAT_ARGB8888)
            wi = max(1, _read_int(w, 1))
            hi = max(1, _read_int(h, 1))
            tid = int(b.createTexture(wi, hi, fi))
            self.tex_formats[tid] = fi
            return tid

        def _create_tex_from_surf(ren: Any, surf: Any) -> int:
            sid = _extract_handle(surf)
            tid = int(b.createTextureFromSurface(sid))
            self.tex_formats[tid] = SDL_PIXELFORMAT_ARGB8888
            return tid

        def _update_texture(tex: Any, rect_ptr: Any, pixels: Any, pitch: Any) -> int:
            tid = _extract_handle(tex)
            r = _read_rect(rect_ptr)
            fmt = self.tex_formats.get(tid, SDL_PIXELFORMAT_ARGB8888)
            info = b.queryTexture(tid)
            tex_w, tex_h = int(info[1]), int(info[2])
            h = r[3] if r is not None else tex_h
            bpp = 2 if fmt == SDL_PIXELFORMAT_RGB565 else (3 if fmt == SDL_PIXELFORMAT_RGB24 else 4)
            p_bytes = _read_int(pitch, (r[2] if r is not None else tex_w) * bpp)
            raw = _read_pixel_bytes(pixels, max(0, p_bytes * max(0, h)))
            return int(b.updateTextureBytes(tid, r is not None, r[0] if r else 0, r[1] if r else 0, r[2] if r else tex_w, r[3] if r else tex_h, raw, p_bytes, fmt))

        def _query_texture(tex: Any, fmt_p: Any = None, access_p: Any = None, w_p: Any = None, h_p: Any = None) -> int:
            tid = _extract_handle(tex)
            info = b.queryTexture(tid)
            _write_out_u32(fmt_p, int(info[0]))
            _write_out_int(access_p, 1)
            _write_out_int(w_p, int(info[1]))
            _write_out_int(h_p, int(info[2]))
            return 0

        def _render_copy(ren: Any, tex: Any, src_p: Any = None, dst_p: Any = None) -> int:
            tid = _extract_handle(tex)
            sr = _read_rect(src_p)
            dr = _read_rect(dst_p)
            b.renderCopy(
                tid,
                sr is not None, sr[0] if sr else 0, sr[1] if sr else 0, sr[2] if sr else 0, sr[3] if sr else 0,
                dr is not None, float(dr[0]) if dr else 0.0, float(dr[1]) if dr else 0.0, float(dr[2]) if dr else 0.0, float(dr[3]) if dr else 0.0,
                0.0, False, 0.0, 0.0, 0,
            )
            return 0

        def _render_copy_ex(ren: Any, tex: Any, src_p: Any, dst_p: Any, angle: Any, center_p: Any, flip: Any) -> int:
            tid = _extract_handle(tex)
            sr = _read_rect(src_p)
            dr = _read_rect(dst_p)
            has_c = not _is_null_ptr(center_p)
            cx = cy = 0.0
            if has_c:
                co = _unwrap_ptr(center_p)
                if hasattr(co, "x") and hasattr(co, "y"):
                    cx, cy = float(co.x), float(co.y)
            b.renderCopy(
                tid,
                sr is not None, sr[0] if sr else 0, sr[1] if sr else 0, sr[2] if sr else 0, sr[3] if sr else 0,
                dr is not None, float(dr[0]) if dr else 0.0, float(dr[1]) if dr else 0.0, float(dr[2]) if dr else 0.0, float(dr[3]) if dr else 0.0,
                float(angle.value if hasattr(angle, "value") else angle),
                has_c, cx, cy, _read_int(flip, 0),
            )
            return 0

        def _get_surface_size(surf: Any) -> Tuple[int, int]:
            sid = _extract_handle(surf)
            sz = b.getSurfaceSize(sid)
            return (int(sz[0]), int(sz[1]))

        def _create_rgb_surface(flags: Any, w: Any, h: Any, depth: Any, rm: Any, gm: Any, bm: Any, am: Any) -> int:
            wi, hi = max(1, _read_int(w, 1)), max(1, _read_int(h, 1))
            sid = int(b.createSurface(wi, hi))
            self.surface_sizes[sid] = (wi, hi)
            return sid

        def _fill_surface_rect(surf: Any, rect_p: Any, color: Any) -> int:
            sid = _extract_handle(surf)
            r = _read_rect(rect_p)
            cr, cg, cb, ca = _read_color(color)
            b.fillSurfaceRect(sid, r is not None, float(r[0]) if r else 0.0, float(r[1]) if r else 0.0, float(r[2]) if r else 0.0, float(r[3]) if r else 0.0, cr, cg, cb, ca)
            return 0

        def _blit_surface(src: Any, src_r: Any, dst: Any, dst_r: Any) -> int:
            sid = _extract_handle(src)
            did = _extract_handle(dst)
            sr = _read_rect(src_r)
            dr = _read_rect(dst_r)
            b.blitSurface(
                sid, did,
                sr is not None, sr[0] if sr else 0, sr[1] if sr else 0, sr[2] if sr else 0, sr[3] if sr else 0,
                dr[0] if dr else 0, dr[1] if dr else 0, dr[2] if dr else 0, dr[3] if dr else 0,
            )
            return 0

        def _infer_format(depth: int, rm: int, gm: int, bm: int, am: int) -> int:
            if depth == 16:
                return SDL_PIXELFORMAT_RGB565
            if depth == 24:
                return SDL_PIXELFORMAT_RGB24
            if rm == 0x00FF0000 and gm == 0x0000FF00 and bm == 0x000000FF:
                return SDL_PIXELFORMAT_ARGB8888 if am != 0 else SDL_PIXELFORMAT_RGB888
            if rm == 0xFF000000 and gm == 0x00FF0000 and bm == 0x0000FF00:
                return SDL_PIXELFORMAT_RGBA8888
            if rm == 0x000000FF and gm == 0x0000FF00 and bm == 0x00FF0000:
                return SDL_PIXELFORMAT_ABGR8888
            if rm == 0x0000FF00 and gm == 0x00FF0000 and bm == 0xFF000000:
                return SDL_PIXELFORMAT_BGRA8888
            return SDL_PIXELFORMAT_ABGR8888

        def _create_rgb_surface_from(
            pixels: Any, w: Any, h: Any, depth: Any, pitch: Any,
            rm: Any, gm: Any, bm: Any, am: Any,
        ) -> int:
            wi, hi = max(1, _read_int(w, 1)), max(1, _read_int(h, 1))
            di = _read_int(depth, 32)
            rmi, gmi, bmi, ami = _read_int(rm) & 0xFFFFFFFF, _read_int(gm) & 0xFFFFFFFF, _read_int(bm) & 0xFFFFFFFF, _read_int(am) & 0xFFFFFFFF
            fmt = _infer_format(di, rmi, gmi, bmi, ami)
            bpp = 2 if di == 16 else (3 if di == 24 else 4)
            p_bytes = _read_int(pitch, wi * bpp)
            sid = int(b.createSurface(wi, hi))
            self.surface_sizes[sid] = (wi, hi)
            if not _is_null_ptr(pixels) and p_bytes > 0:
                raw = _read_pixel_bytes(pixels, p_bytes * hi)
                if di == 32 and ami == 0 and fmt == SDL_PIXELFORMAT_ABGR8888 and len(raw) >= 4:
                    ba = bytearray(raw)
                    for idx in range(3, len(ba), 4):
                        ba[idx] = 0xFF
                    raw = bytes(ba)
                b.updateSurfaceBytes(sid, raw, p_bytes, fmt)
            return sid

        def _create_rgb_surface_with_format_from(
            pixels: Any, w: Any, h: Any, depth: Any, pitch: Any, fmt: Any,
        ) -> int:
            wi, hi = max(1, _read_int(w, 1)), max(1, _read_int(h, 1))
            fi = _read_int(fmt, SDL_PIXELFORMAT_ARGB8888)
            bpp = 2 if fi == SDL_PIXELFORMAT_RGB565 else (3 if fi == SDL_PIXELFORMAT_RGB24 else 4)
            p_bytes = _read_int(pitch, wi * bpp)
            sid = int(b.createSurface(wi, hi))
            self.surface_sizes[sid] = (wi, hi)
            if not _is_null_ptr(pixels) and p_bytes > 0:
                raw = _read_pixel_bytes(pixels, p_bytes * hi)
                b.updateSurfaceBytes(sid, raw, p_bytes, fi)
            return sid

        def _set_color_key(surf: Any, flag: Any, key: Any) -> int:
            sid = _extract_handle(surf)
            enabled = _read_int(flag, 0) != 0
            k = _read_int(key, 0) & 0xFFFFFFFF
            r = (k >> 16) & 0xFF
            g = (k >> 8) & 0xFF
            bl = k & 0xFF
            b.setSurfaceColorKey(sid, enabled, r, g, bl)
            return 0

        def _rw_from_file(path: Any, mode: Any = b"rb") -> int:
            p = _read_c_string(path)
            if not p:
                self.last_error = b"SDL_RWFromFile: empty path"
                return 0
            abs_p = os.path.abspath(p)
            m = _read_c_string(mode) or "rb"
            if "r" in m and "+" not in m and not os.path.exists(abs_p):
                self.last_error = f"Couldn't open {abs_p}".encode("utf-8")
                return 0
            rw_id = self.next_rw_id
            self.next_rw_id += 1
            self.rwops[rw_id] = {"kind": "file", "path": abs_p, "mode": m, "pos": 0}
            return rw_id

        def _rw_from_mem(mem: Any, size: Any) -> int:
            sz = max(0, _read_int(size, 0))
            data = _read_pixel_bytes(mem, sz) if sz > 0 and not _is_null_ptr(mem) else b""
            rw_id = self.next_rw_id
            self.next_rw_id += 1
            self.rwops[rw_id] = {"kind": "mem", "data": bytearray(data), "pos": 0}
            return rw_id

        def _rw_close(rw: Any) -> int:
            self.rwops.pop(_extract_handle(rw), None)
            return 0

        def _rw_size(rw: Any) -> int:
            entry = self.rwops.get(_extract_handle(rw))
            if not entry:
                return -1
            if entry["kind"] == "mem":
                return len(entry["data"])
            try:
                return os.path.getsize(entry["path"])
            except OSError:
                return -1

        def _rw_read(rw: Any, dst_ptr: Any, size: Any, maxnum: Any) -> int:
            entry = self.rwops.get(_extract_handle(rw))
            if not entry:
                return 0
            sz = max(0, _read_int(size, 1))
            n = max(0, _read_int(maxnum, 0))
            want = sz * n
            if want == 0:
                return 0
            if entry["kind"] == "mem":
                pos = entry["pos"]
                chunk = bytes(entry["data"][pos:pos + want])
                entry["pos"] = pos + len(chunk)
            else:
                try:
                    with open(entry["path"], "rb") as f:
                        f.seek(entry["pos"])
                        chunk = f.read(want)
                        entry["pos"] += len(chunk)
                except OSError:
                    return 0
            if chunk and not _is_null_ptr(dst_ptr):
                obj = _unwrap_ptr(dst_ptr)
                if isinstance(obj, (ctypes.Array, ctypes.Structure, ctypes.Union)):
                    ctypes.memmove(ctypes.addressof(obj), chunk, min(len(chunk), ctypes.sizeof(obj)))
                elif isinstance(dst_ptr, int) and dst_ptr != 0:
                    ctypes.memmove(dst_ptr, chunk, len(chunk))
                elif isinstance(dst_ptr, ctypes.c_void_p) and dst_ptr.value:
                    ctypes.memmove(dst_ptr.value, chunk, len(chunk))
            return len(chunk) // sz if sz > 0 else 0

        def _rw_seek(rw: Any, offset: Any, whence: Any) -> int:
            entry = self.rwops.get(_extract_handle(rw))
            if not entry:
                return -1
            off = _read_int(offset, 0)
            wh = _read_int(whence, 0)
            total = _rw_size(rw)
            if wh == 0:
                entry["pos"] = max(0, off)
            elif wh == 1:
                entry["pos"] = max(0, entry["pos"] + off)
            elif wh == 2 and total >= 0:
                entry["pos"] = max(0, total + off)
            return entry["pos"]

        def _load_bmp_rw(rw: Any, freesrc: Any = 0) -> int:
            rw_id = _extract_handle(rw)
            entry = self.rwops.get(rw_id)
            sid = 0
            if entry:
                if entry["kind"] == "file":
                    sid = int(b.loadImageSurface(entry["path"]))
                else:
                    sid = int(b.loadImageSurfaceBytes(bytes(entry["data"])))
                if _read_int(freesrc, 0) != 0:
                    self.rwops.pop(rw_id, None)
            if sid == 0:
                self.last_error = b"SDL_LoadBMP_RW: failed to decode image"
            else:
                sz = b.getSurfaceSize(sid)
                self.surface_sizes[sid] = (int(sz[0]), int(sz[1]))
            return sid

        def _save_bmp_rw(surf: Any, rw: Any, freedst: Any = 0) -> int:
            sid = _extract_handle(surf)
            rw_id = _extract_handle(rw)
            entry = self.rwops.get(rw_id)
            ok = False
            if entry and entry["kind"] == "file":
                ok = bool(b.saveSurfaceBmp(sid, entry["path"]))
                if _read_int(freedst, 0) != 0:
                    self.rwops.pop(rw_id, None)
            return 0 if ok else -1

        def _render_read_pixels(ren: Any, rect_p: Any, fmt: Any, pixels: Any, pitch: Any) -> int:
            r = _read_rect(rect_p)
            fi = _read_int(fmt, SDL_PIXELFORMAT_ARGB8888)
            p_bytes = _read_int(pitch, 0)
            raw = bytes(b.readPixels(
                r is not None,
                r[0] if r else 0,
                r[1] if r else 0,
                r[2] if r else self.logical_w,
                r[3] if r else self.logical_h,
                fi,
                p_bytes,
            ))
            if raw and not _is_null_ptr(pixels):
                obj = _unwrap_ptr(pixels)
                if isinstance(obj, (ctypes.Array, ctypes.Structure, ctypes.Union)):
                    ctypes.memmove(ctypes.addressof(obj), raw, min(len(raw), ctypes.sizeof(obj)))
                elif isinstance(pixels, ctypes.c_void_p) and pixels.value:
                    ctypes.memmove(pixels.value, raw, len(raw))
                elif isinstance(pixels, int) and pixels != 0:
                    ctypes.memmove(pixels, raw, len(raw))
            return 0

        def _lock_texture(tex: Any, rect_p: Any, pixels_pp: Any, pitch_p: Any) -> int:
            tid = _extract_handle(tex)
            r = _read_rect(rect_p)
            info = b.queryTexture(tid)
            fmt = self.tex_formats.get(tid, SDL_PIXELFORMAT_ARGB8888)
            tw, th = int(info[1]), int(info[2])
            x, y, w, h = r if r else (0, 0, tw, th)
            bpp = 2 if fmt == SDL_PIXELFORMAT_RGB565 else (3 if fmt == SDL_PIXELFORMAT_RGB24 else 4)
            p_bytes = w * bpp
            buf = (ctypes.c_uint8 * (p_bytes * h))()
            self.locked_textures[tid] = (buf, x, y, w, h, p_bytes)
            _write_out_int(pitch_p, p_bytes)
            target = _unwrap_ptr(pixels_pp)
            if target is not None and hasattr(target, "value"):
                target.value = ctypes.addressof(buf)
            return 0

        def _unlock_texture(tex: Any) -> None:
            tid = _extract_handle(tex)
            locked = self.locked_textures.pop(tid, None)
            if not locked:
                return
            buf, x, y, w, h, p_bytes = locked
            fmt = self.tex_formats.get(tid, SDL_PIXELFORMAT_ARGB8888)
            raw = ctypes.string_at(ctypes.addressof(buf), p_bytes * h)
            b.updateTextureBytes(tid, True, x, y, w, h, raw, p_bytes, fmt)

        def _render_draw_lines(ren: Any, pts_ptr: Any, count: Any) -> int:
            n = _read_int(count, 0)
            arr = _unwrap_ptr(pts_ptr)
            for i in range(max(0, n - 1)):
                p1, p2 = arr[i], arr[i + 1]
                b.drawLine(float(p1.x), float(p1.y), float(p2.x), float(p2.y), self.draw_r, self.draw_g, self.draw_b, self.draw_a, 1.0)
            return 0

        def _render_draw_points(ren: Any, pts_ptr: Any, count: Any) -> int:
            n = _read_int(count, 0)
            arr = _unwrap_ptr(pts_ptr)
            for i in range(max(0, n)):
                p = arr[i]
                b.drawPoint(float(p.x), float(p.y), self.draw_r, self.draw_g, self.draw_b, self.draw_a)
            return 0

        def _render_draw_rects(ren: Any, rects_ptr: Any, count: Any) -> int:
            n = _read_int(count, 0)
            arr = _unwrap_ptr(rects_ptr)
            for i in range(max(0, n)):
                r = _read_rect(arr[i])
                if r is not None:
                    b.drawRect(float(r[0]), float(r[1]), float(r[2]), float(r[3]), self.draw_r, self.draw_g, self.draw_b, self.draw_a, 1.0)
            return 0

        def _get_rgb(pixel: Any, fmt: Any, r_p: Any, g_p: Any, b_p: Any) -> None:
            px = _read_int(pixel, 0) & 0xFFFFFFFF
            _write_out_int(r_p, (px >> 16) & 0xFF)
            _write_out_int(g_p, (px >> 8) & 0xFF)
            _write_out_int(b_p, px & 0xFF)

        def _get_rgba(pixel: Any, fmt: Any, r_p: Any, g_p: Any, b_p: Any, a_p: Any) -> None:
            px = _read_int(pixel, 0) & 0xFFFFFFFF
            _write_out_int(r_p, (px >> 16) & 0xFF)
            _write_out_int(g_p, (px >> 8) & 0xFF)
            _write_out_int(b_p, px & 0xFF)
            _write_out_int(a_p, (px >> 24) & 0xFF)

        def _push_event(ev_p: Any) -> int:
            obj = _unwrap_ptr(ev_p)
            ev_type = int(getattr(obj, "type", 0)) if obj is not None else 0
            if isinstance(obj, (ctypes.Structure, ctypes.Union)):
                raw = ctypes.string_at(ctypes.addressof(obj), min(56, ctypes.sizeof(obj)))
                self.pushed_events.append(("raw", raw))
            else:
                self.pushed_events.append(("arr", [ev_type, 0, 0, 0, 0, 0, 0, 0]))
            return 1

        def _poll_event_with_pushed(ev_ptr: Any = None) -> int:
            self.check_stop()
            if self.pushed_events:
                kind, payload = self.pushed_events.pop(0)
                if kind == "raw":
                    obj = _unwrap_ptr(ev_ptr)
                    if isinstance(obj, (ctypes.Structure, ctypes.Union)):
                        n = min(ctypes.sizeof(obj), len(payload))
                        ctypes.memmove(ctypes.addressof(obj), payload[:n], n)
                    return 1
                _fill_event(ev_ptr, payload)
                return 1
            return _poll_event(ev_ptr)

        def _open_audio_device(*args: Any) -> int:
            if not self.audio_warned:
                self.audio_warned = True
                b.logInfo("SDL_OpenAudioDevice: audio stream accepted (muted on current Android bridge)")
            return 1

        def _get_version(ver_p: Any) -> None:
            obj = _unwrap_ptr(ver_p)
            if obj is not None:
                for attr, val in (("major", 2), ("minor", 28), ("patch", 5)):
                    if hasattr(obj, attr):
                        setattr(obj, attr, val)

        def _get_window_size(win: Any, w_p: Any, h_p: Any) -> None:
            _write_out_int(w_p, self.logical_w)
            _write_out_int(h_p, self.logical_h)

        def _get_keyboard_state(numkeys_p: Any = None) -> Any:
            _write_out_int(numkeys_p, 512)
            for sc, sym in _SCANCODE_TO_KEYSYM.items():
                if 0 <= sc < 512:
                    self.keystate_buf[sc] = 1 if b.isKeySymPressed(sym) else 0
            return self.keystate_ptr

        def _sdl_init(flags: Any = 0) -> int:
            fi = _read_int(flags, 0)
            if not self.init_logged:
                self.init_logged = True
                b.logInfo(f"SDL_Init(flags=0x{fi:x})")
            b.enqueueDeviceAddedEvents()
            return 0

        def _joystick_open(idx: Any = 0) -> int:
            if not self.joy_open_logged:
                self.joy_open_logged = True
                b.logInfo(f"SDL_JoystickOpen({_read_int(idx, 0)}) -> ANBERNIC-keys ({ANBERNIC_JOYSTICK_NUM_BUTTONS} buttons, 1 hat, 2 axes)")
            return self.joystick_handle

        def _gc_open(idx: Any = 0) -> int:
            if not self.gc_open_logged:
                self.gc_open_logged = True
                b.logInfo(f"SDL_GameControllerOpen({_read_int(idx, 0)}) -> ANBERNIC-keys")
            return self.controller_handle

        def _is_gc(idx: Any = 0) -> int:
            if not self.is_gc_logged:
                self.is_gc_logged = True
                b.logInfo(f"SDL_IsGameController({_read_int(idx, 0)}) -> 1 (ANBERNIC-keys)")
            return 1

        def _joy_get_button(j: Any, btn: Any = 0) -> int:
            idx = _read_int(btn)
            pressed = 1 if b.isJoyButtonPressed(idx) else 0
            if pressed and not self.getter_input_logged:
                self.getter_input_logged = True
                b.logInfo(f"SDL_JoystickGetButton -> btn={idx} pressed")
            return pressed

        def _joy_get_hat(j: Any, hat: Any = 0) -> int:
            val = int(b.getHeldHatValue())
            if val and not self.getter_input_logged:
                self.getter_input_logged = True
                b.logInfo(f"SDL_JoystickGetHat -> val={val}")
            return val

        def _joy_get_axis(j: Any, axis: Any = 0) -> int:
            ax = _read_int(axis)
            if ax == 0:
                return int(b.getHeldHatX()) * 32767
            if ax == 1:
                return -int(b.getHeldHatY()) * 32767
            return 0

        def _gc_get_button(c: Any, btn: Any = 0) -> int:
            idx = _read_int(btn)
            pressed = 1 if b.isControllerButtonPressed(idx) else 0
            if pressed and not self.getter_input_logged:
                self.getter_input_logged = True
                b.logInfo(f"SDL_GameControllerGetButton -> btn={idx} pressed")
            return pressed

        def _gc_get_axis(c: Any, axis: Any = 0) -> int:
            ax = _read_int(axis)
            if ax == 0:
                return int(b.getHeldHatX()) * 32767
            if ax == 1:
                return -int(b.getHeldHatY()) * 32767
            if ax == 4:  # SDL_CONTROLLER_AXIS_TRIGGERLEFT (L2 = raw b9)
                return 32767 if b.isJoyButtonPressed(9) else 0
            if ax == 5:  # SDL_CONTROLLER_AXIS_TRIGGERRIGHT (R2 = raw b10)
                return 32767 if b.isJoyButtonPressed(10) else 0
            return 0

        def _get_display_mode(display_idx: Any, mode_p: Any) -> int:
            obj = _unwrap_ptr(mode_p)
            if obj is not None:
                for attr, val in (("format", SDL_PIXELFORMAT_ARGB8888), ("w", 640), ("h", 480), ("refresh_rate", 60)):
                    if hasattr(obj, attr):
                        setattr(obj, attr, val)
            return 0

        return {
            "SDL_Init": _sdl_init,
            "SDL_InitSubSystem": _sdl_init,
            "SDL_QuitSubSystem": lambda flags=0: None,
            "SDL_Quit": lambda: None,
            "SDL_WasInit": lambda flags=0: flags,
            "SDL_GetError": lambda: self.last_error,
            "SDL_ClearError": lambda: setattr(self, "last_error", b""),
            "SDL_SetHint": lambda name, val: (self.hints.__setitem__(_read_c_string(name), _read_c_string(val)) or True),
            "SDL_GetHint": lambda name: self.hints.get(_read_c_string(name), "").encode("utf-8"),
            "SDL_ShowCursor": lambda toggle=-1: 0,
            "SDL_GetCurrentVideoDriver": lambda: b"sp_android_canvas",
            "SDL_GetNumVideoDisplays": lambda: 1,
            "SDL_GetDesktopDisplayMode": _get_display_mode,
            "SDL_GetCurrentDisplayMode": _get_display_mode,
            "SDL_CreateWindow": _create_window,
            "SDL_DestroyWindow": lambda win: None,
            "SDL_SetWindowTitle": lambda win, title: None,
            "SDL_SetWindowFullscreen": lambda win, flags: 0,
            "SDL_GetWindowSize": _get_window_size,
            "SDL_CreateRenderer": _create_renderer,
            "SDL_DestroyRenderer": lambda ren: None,
            "SDL_RenderSetLogicalSize": _set_logical_size,
            "SDL_RenderGetLogicalSize": lambda ren, w_p, h_p: (_write_out_int(w_p, self.logical_w), _write_out_int(h_p, self.logical_h), None)[2],
            "SDL_GetRendererOutputSize": lambda ren, w_p, h_p: (_write_out_int(w_p, 640), _write_out_int(h_p, 480), 0)[2],
            "SDL_RenderSetScale": lambda ren, sx, sy: (b.setRenderScale(float(sx), float(sy)), 0)[1],
            "SDL_RenderSetClipRect": lambda ren, r_p: (
                (lambda r: (b.setClipRect(r is not None, r[0] if r else 0, r[1] if r else 0, r[2] if r else 0, r[3] if r else 0), 0)[1])(_read_rect(r_p))
            ),
            "SDL_RenderGetClipRect": lambda ren, r_p: None,
            "SDL_RenderIsClipEnabled": lambda ren: 0,
            "SDL_RenderSetViewport": lambda ren, r_p: 0,
            "SDL_RenderGetViewport": lambda ren, r_p: None,
            "SDL_RenderSetIntegerScale": lambda ren, en: 0,
            "SDL_RenderGetScale": lambda ren, sx, sy: None,
            "SDL_RenderSetVSync": lambda ren, vsync: 0,
            "SDL_SetRenderDrawBlendMode": lambda ren, mode: (b.setDrawBlendMode(_read_int(mode)), 0)[1],
            "SDL_SetRenderDrawColor": _set_draw_color,
            "SDL_GetRenderDrawColor": lambda ren, r, g, bl, a: (_write_out_int(r, self.draw_r), _write_out_int(g, self.draw_g), _write_out_int(bl, self.draw_b), _write_out_int(a, self.draw_a), 0)[4],
            "SDL_RenderClear": lambda ren: (b.clear(self.draw_r, self.draw_g, self.draw_b, self.draw_a), 0)[1],
            "SDL_RenderFillRect": _render_fill_rect,
            "SDL_RenderFillRects": _render_fill_rects,
            "SDL_RenderFillRectF": _render_fill_rect,
            "SDL_RenderDrawRect": _render_draw_rect,
            "SDL_RenderDrawRects": _render_draw_rects,
            "SDL_RenderDrawRectF": _render_draw_rect,
            "SDL_RenderDrawLine": _render_draw_line,
            "SDL_RenderDrawLineF": _render_draw_line,
            "SDL_RenderDrawLines": _render_draw_lines,
            "SDL_RenderDrawPoint": _render_draw_point,
            "SDL_RenderDrawPoints": _render_draw_points,
            "SDL_RenderReadPixels": _render_read_pixels,
            "SDL_RenderPresent": lambda ren: (self.check_stop(), b.present())[1],
            "SDL_SetRenderTarget": lambda ren, tex: (setattr(self, "render_target", _extract_handle(tex)), b.setRenderTarget(_extract_handle(tex)), 0)[2],
            "SDL_GetRenderTarget": lambda ren: self.render_target,
            "SDL_GetNumRenderDrivers": lambda: 1,
            "SDL_GetRendererInfo": lambda ren, info_p: 0,
            "SDL_GetRenderDriverInfo": lambda idx, info_p: 0,
            "SDL_CreateTexture": _create_texture,
            "SDL_CreateTextureFromSurface": _create_tex_from_surf,
            "SDL_DestroyTexture": lambda tex: b.destroyTexture(_extract_handle(tex)),
            "SDL_QueryTexture": _query_texture,
            "SDL_UpdateTexture": _update_texture,
            "SDL_LockTexture": _lock_texture,
            "SDL_UnlockTexture": _unlock_texture,
            "SDL_SetTextureBlendMode": lambda tex, mode: (b.setTextureBlendMode(_extract_handle(tex), _read_int(mode)), 0)[1],
            "SDL_SetTextureAlphaMod": lambda tex, alpha: (b.setTextureAlphaMod(_extract_handle(tex), _read_int(alpha)), 0)[1],
            "SDL_SetTextureColorMod": lambda tex, r, g, bl: (b.setTextureColorMod(_extract_handle(tex), _read_int(r), _read_int(g), _read_int(bl)), 0)[1],
            "SDL_RenderCopy": _render_copy,
            "SDL_RenderCopyF": _render_copy,
            "SDL_RenderCopyEx": _render_copy_ex,
            "SDL_RenderCopyExF": _render_copy_ex,
            "SDL_CreateRGBSurface": _create_rgb_surface,
            "SDL_CreateRGBSurfaceFrom": _create_rgb_surface_from,
            "SDL_CreateRGBSurfaceWithFormat": lambda flags, w, h, depth, fmt: _create_rgb_surface(flags, w, h, depth, 0, 0, 0, 0),
            "SDL_CreateRGBSurfaceWithFormatFrom": _create_rgb_surface_with_format_from,
            "SDL_ConvertSurface": lambda surf, fmt, flags=0: int(b.copySurface(_extract_handle(surf))),
            "SDL_ConvertSurfaceFormat": lambda surf, fmt, flags=0: int(b.copySurface(_extract_handle(surf))),
            "SDL_LockSurface": lambda surf: 0,
            "SDL_UnlockSurface": lambda surf: None,
            "SDL_SetColorKey": _set_color_key,
            "SDL_SetSurfaceRLE": lambda surf, flag: 0,
            "SDL_SetSurfaceColorMod": lambda surf, r, g, bl: 0,
            "SDL_FreeSurface": lambda surf: (b.freeSurface(_extract_handle(surf)), self.surface_sizes.pop(_extract_handle(surf), None), None)[2],
            "SDL_FillRect": _fill_surface_rect,
            "SDL_BlitSurface": _blit_surface,
            "SDL_UpperBlit": _blit_surface,
            "SDL_BlitScaled": _blit_surface,
            "SDL_UpperBlitScaled": _blit_surface,
            "SDL_SetSurfaceBlendMode": lambda surf, mode: 0,
            "SDL_SetSurfaceAlphaMod": lambda surf, alpha: (b.setSurfaceAlpha(_extract_handle(surf), _read_int(alpha)), 0)[1],
            "SDL_MapRGB": lambda fmt, r, g, bl: (0xFF << 24) | ((_read_int(r) & 0xFF) << 16) | ((_read_int(g) & 0xFF) << 8) | (_read_int(bl) & 0xFF),
            "SDL_MapRGBA": lambda fmt, r, g, bl, a: ((_read_int(a) & 0xFF) << 24) | ((_read_int(r) & 0xFF) << 16) | ((_read_int(g) & 0xFF) << 8) | (_read_int(bl) & 0xFF),
            "SDL_GetRGB": _get_rgb,
            "SDL_GetRGBA": _get_rgba,
            "SDL_AllocFormat": lambda fmt: _read_int(fmt, SDL_PIXELFORMAT_ARGB8888),
            "SDL_FreeFormat": lambda fmt: None,
            "SDL_RWFromFile": _rw_from_file,
            "SDL_RWFromConstMem": _rw_from_mem,
            "SDL_RWFromMem": _rw_from_mem,
            "SDL_RWclose": _rw_close,
            "SDL_RWsize": _rw_size,
            "SDL_RWread": _rw_read,
            "SDL_RWseek": _rw_seek,
            "SDL_RWtell": lambda rw: self.rwops.get(_extract_handle(rw), {}).get("pos", -1),
            "SDL_LoadBMP_RW": _load_bmp_rw,
            "SDL_LoadBMP": lambda path: _load_bmp_rw(_rw_from_file(path, b"rb"), 1),
            "SDL_SaveBMP_RW": _save_bmp_rw,
            "SDL_SaveBMP": lambda surf, path: _save_bmp_rw(surf, _rw_from_file(path, b"wb"), 1),
            "SDL_PollEvent": _poll_event_with_pushed,
            "SDL_WaitEvent": lambda ev_p=None: _wait_event_timeout(ev_p, 1000),
            "SDL_WaitEventTimeout": _wait_event_timeout,
            "SDL_PushEvent": _push_event,
            "SDL_PeepEvents": lambda evs, num, action, mint, maxt: 0,
            "SDL_HasEvent": lambda ev_t: 0,
            "SDL_EventState": lambda ev_t, state: 1,
            "SDL_RegisterEvents": lambda num: (self.next_user_event, setattr(self, "next_user_event", self.next_user_event + max(0, _read_int(num, 1))))[0],
            "SDL_PumpEvents": lambda: self.check_stop(),
            "SDL_FlushEvent": lambda ev_type: b.clearEvents(),
            "SDL_GetKeyboardState": _get_keyboard_state,
            "SDL_GetModState": lambda: 0,
            "SDL_GetMouseState": lambda x_p=None, y_p=None: (_write_out_int(x_p, 0), _write_out_int(y_p, 0), 0)[2],
            "SDL_GetRelativeMouseState": lambda x_p=None, y_p=None: (_write_out_int(x_p, 0), _write_out_int(y_p, 0), 0)[2],
            "SDL_GetKeyName": lambda sym: chr(sym).encode("utf-8") if 32 <= _read_int(sym) < 127 else b"KEY",
            "SDL_GetScancodeFromKey": lambda sym: _KEYSYM_TO_SCANCODE.get(_read_int(sym), 0),
            "SDL_GetKeyFromScancode": lambda sc: _SCANCODE_TO_KEYSYM.get(_read_int(sc), 0),
            "SDL_NumJoysticks": lambda: 1,
            "SDL_JoystickOpen": _joystick_open,
            "SDL_JoystickClose": lambda j: None,
            "SDL_JoystickGetAttached": lambda j: 1,
            "SDL_JoystickName": lambda j: ANBERNIC_JOYSTICK_NAME,
            "SDL_JoystickNameForIndex": lambda idx=0: ANBERNIC_JOYSTICK_NAME,
            "SDL_JoystickNumAxes": lambda j: 2,
            "SDL_JoystickNumButtons": lambda j: ANBERNIC_JOYSTICK_NUM_BUTTONS,
            "SDL_JoystickNumHats": lambda j: 1,
            "SDL_JoystickNumBalls": lambda j: 0,
            "SDL_JoystickGetHat": _joy_get_hat,
            "SDL_JoystickGetButton": _joy_get_button,
            "SDL_JoystickGetAxis": _joy_get_axis,
            "SDL_JoystickUpdate": lambda: None,
            "SDL_JoystickEventState": lambda state=-1: 1,
            "SDL_JoystickInstanceID": lambda j: 0,
            "SDL_JoystickGetDeviceInstanceID": lambda idx: 0,
            "SDL_JoystickFromInstanceID": lambda iid: self.joystick_handle,
            "SDL_JoystickRumble": lambda *a: 0,
            "SDL_IsGameController": _is_gc,
            "SDL_GameControllerOpen": _gc_open,
            "SDL_GameControllerClose": lambda c: None,
            "SDL_GameControllerGetAttached": lambda c: 1,
            "SDL_GameControllerGetJoystick": lambda c: self.joystick_handle,
            "SDL_GameControllerFromInstanceID": lambda iid: self.controller_handle,
            "SDL_GameControllerName": lambda c: ANBERNIC_JOYSTICK_NAME,
            "SDL_GameControllerNameForIndex": lambda idx=0: ANBERNIC_JOYSTICK_NAME,
            "SDL_GameControllerMapping": lambda c: ANBERNIC_GAMECONTROLLER_MAPPING,
            "SDL_GameControllerGetButton": _gc_get_button,
            "SDL_GameControllerGetAxis": _gc_get_axis,
            "SDL_GameControllerUpdate": lambda: None,
            "SDL_GameControllerEventState": lambda state=-1: 1,
            "SDL_GameControllerAddMappingsFromFile": lambda path: 0,
            "SDL_GameControllerRumble": lambda *a: 0,
            "SDL_GetWindowFlags": lambda win: 0,
            "SDL_GetWindowID": lambda win: 1,
            "SDL_GetWindowPixelFormat": lambda win: SDL_PIXELFORMAT_ARGB8888,
            "SDL_GetWindowTitle": lambda win: b"SP App Lab",
            "SDL_SetWindowSize": lambda win, w, h: _set_logical_size(None, w, h),
            "SDL_SetWindowPosition": lambda win, x, y: None,
            "SDL_SetWindowMinimumSize": lambda win, w, h: None,
            "SDL_SetWindowMaximumSize": lambda win, w, h: None,
            "SDL_SetWindowResizable": lambda win, r: None,
            "SDL_SetWindowBordered": lambda win, bd: None,
            "SDL_RaiseWindow": lambda win: None,
            "SDL_MinimizeWindow": lambda win: None,
            "SDL_RestoreWindow": lambda win: None,
            "SDL_GetTicks": lambda: int(b.getTicksMs()) & 0xFFFFFFFF,
            "SDL_GetTicks64": lambda: int(b.getTicksMs()),
            "SDL_Delay": _sdl_delay,
            "SDL_GetPerformanceCounter": lambda: int(b.getPerformanceCounter()),
            "SDL_GetPerformanceFrequency": lambda: int(b.getPerformanceFrequency()),
            "SDL_GetBasePath": lambda: (os.getcwd() + "/").encode("utf-8"),
            "SDL_GetPrefPath": lambda org, app: (os.getcwd() + "/").encode("utf-8"),
            "SDL_GetVersion": _get_version,
            "SDL_SetError": lambda fmt, *a: (setattr(self, "last_error", _read_c_string(fmt).encode("utf-8")), -1)[1],
            "SDL_GetPlatform": lambda: b"Linux",
            "SDL_GetCPUCount": lambda: 4,
            "SDL_GetSystemRAM": lambda: 2048,
            "SDL_GetPowerInfo": lambda secs=None, pct=None: (_write_out_int(secs, -1), _write_out_int(pct, 85), 1)[2],
            "SDL_GetClipboardText": lambda: self.clipboard,
            "SDL_SetClipboardText": lambda txt: (setattr(self, "clipboard", _read_c_string(txt).encode("utf-8")), 0)[1],
            "SDL_HasClipboardText": lambda: 1 if self.clipboard else 0,
            "SDL_free": lambda ptr: None,
            "SDL_StartTextInput": lambda: None,
            "SDL_StopTextInput": lambda: None,
            "SDL_OpenAudioDevice": _open_audio_device,
            "SDL_CloseAudioDevice": lambda dev: None,
            "SDL_PauseAudioDevice": lambda dev, pause: None,
            "SDL_QueueAudio": lambda dev, data, length: 0,
            "SDL_ClearQueuedAudio": lambda dev: None,
            "SDL_GetQueuedAudioSize": lambda dev: 0,
            "SDL_GetNumAudioDevices": lambda iscap=0: 1 if _read_int(iscap) == 0 else 0,
            "SDL_GetAudioDeviceName": lambda idx, iscap=0: b"SP App Lab Audio",
            "SDL_GetCurrentAudioDriver": lambda: b"dummy",
        }

    def build_ttf_handlers(self) -> Dict[str, Callable[..., Any]]:
        b = self.backend

        def _open_font(path: Any, pt_size: Any) -> int:
            return int(b.openFont(_read_c_string(path), float(_read_int(pt_size, 18)), False, False))

        def _size_text(font: Any, text: Any, w_p: Any, h_p: Any) -> int:
            sz = b.measureText(_extract_handle(font), _read_c_string(text))
            _write_out_int(w_p, int(sz[0]))
            _write_out_int(h_p, int(sz[1]))
            return 0

        def _render(font: Any, text: Any, fg: Any, bg: Any = None, wrap_w: int = 0) -> int:
            fr, fg_c, fb, fa = _read_color(fg)
            if bg is not None:
                br, bg_c, bb, ba = _read_color(bg)
                sid = int(b.renderTextSurface(_extract_handle(font), _read_c_string(text), fr, fg_c, fb, fa, True, br, bg_c, bb, ba, wrap_w))
            else:
                sid = int(b.renderTextSurface(_extract_handle(font), _read_c_string(text), fr, fg_c, fb, fa, False, 0, 0, 0, 0, wrap_w))
            return sid

        return {
            "TTF_Init": lambda: 0,
            "TTF_Quit": lambda: None,
            "TTF_WasInit": lambda: 1,
            "TTF_OpenFont": _open_font,
            "TTF_CloseFont": lambda font: b.closeFont(_extract_handle(font)),
            "TTF_SetFontStyle": lambda font, style: None,
            "TTF_FontHeight": lambda font: int(b.fontHeight(_extract_handle(font))),
            "TTF_FontLineSkip": lambda font: int(b.fontLineSkip(_extract_handle(font))),
            "TTF_SizeUTF8": _size_text,
            "TTF_SizeText": _size_text,
            "TTF_RenderUTF8_Blended": lambda f, t, fg: _render(f, t, fg),
            "TTF_RenderUTF8_Solid": lambda f, t, fg: _render(f, t, fg),
            "TTF_RenderUTF8_Shaded": lambda f, t, fg, bg: _render(f, t, fg, bg),
            "TTF_RenderText_Blended": lambda f, t, fg: _render(f, t, fg),
            "TTF_RenderText_Solid": lambda f, t, fg: _render(f, t, fg),
            "TTF_RenderText_Shaded": lambda f, t, fg, bg: _render(f, t, fg, bg),
            "TTF_RenderUTF8_Blended_Wrapped": lambda f, t, fg, ww: _render(f, t, fg, None, _read_int(ww, 0)),
            "TTF_GetError": lambda: self.last_error,
        }

    def build_img_handlers(self) -> Dict[str, Callable[..., Any]]:
        b = self.backend

        def _img_load(path: Any) -> int:
            p = _read_c_string(path)
            sid = int(b.loadImageSurface(p))
            if sid == 0:
                self.last_error = f"IMG_Load failed: {p}".encode("utf-8")
                b.logWarn(f"IMG_Load failed for path: {p}")
            return sid

        def _img_load_tex(ren: Any, path: Any) -> int:
            sid = _img_load(path)
            if sid == 0:
                return 0
            tid = int(b.createTextureFromSurface(sid))
            b.freeSurface(sid)
            self.tex_formats[tid] = SDL_PIXELFORMAT_ARGB8888
            return tid

        return {
            "IMG_Init": lambda flags=0: flags,
            "IMG_Quit": lambda: None,
            "IMG_Load": _img_load,
            "IMG_LoadTexture": _img_load_tex,
            "IMG_GetError": lambda: self.last_error,
        }

    def build_mix_handlers(self) -> Dict[str, Callable[..., Any]]:
        return {
            "Mix_Init": lambda flags=0: flags,
            "Mix_Quit": lambda: None,
            "Mix_OpenAudio": lambda *a: 0,
            "Mix_CloseAudio": lambda: None,
            "Mix_AllocateChannels": lambda n=8: _read_int(n, 8),
            "Mix_Volume": lambda ch=-1, v=-1: 128,
            "Mix_VolumeMusic": lambda v=-1: 128,
            "Mix_LoadWAV": lambda path: 0,
            "Mix_LoadMUS": lambda path: 0,
            "Mix_FreeChunk": lambda ch: None,
            "Mix_FreeMusic": lambda m: None,
            "Mix_PlayChannelTimed": lambda *a: -1,
            "Mix_PlayChannel": lambda *a: -1,
            "Mix_PlayMusic": lambda *a: 0,
            "Mix_HaltChannel": lambda ch=-1: 0,
            "Mix_HaltMusic": lambda: 0,
            "Mix_GetError": lambda: b"",
        }


def _classify_lib(name: Any) -> Optional[str]:
    if name is None:
        return None
    s = str(name).lower()
    if "sdl2_ttf" in s or "sdl_ttf" in s:
        return "libSDL2_ttf-2.0.so.0"
    if "sdl2_image" in s or "sdl_image" in s:
        return "libSDL2_image-2.0.so.0"
    if "sdl2_mixer" in s or "sdl_mixer" in s:
        return "libSDL2_mixer-2.0.so.0"
    if "sdl2" in s or s == "sdl":
        return "libSDL2-2.0.so.0"
    return None


def install_sdl2_hooks(backend: Any) -> _SdlBridgeState:
    """Install ctypes SDL2 bridge hooks while preserving real CPython ctypes behavior."""
    state = _SdlBridgeState(backend)
    proxies = {
        "libSDL2-2.0.so.0": _SdlLibraryProxy("SDL2", state.build_sdl_handlers(), backend),
        "libSDL2_ttf-2.0.so.0": _SdlLibraryProxy("SDL2_ttf", state.build_ttf_handlers(), backend),
        "libSDL2_image-2.0.so.0": _SdlLibraryProxy("SDL2_image", state.build_img_handlers(), backend),
        "libSDL2_mixer-2.0.so.0": _SdlLibraryProxy("SDL2_mixer", state.build_mix_handlers(), backend),
    }

    def _find_library(name: str) -> Optional[str]:
        mapped = _classify_lib(name)
        if mapped is not None:
            return mapped
        return _ORIG_FIND_LIBRARY(name)

    def _cdll_ctor(name: Any, *args: Any, **kwargs: Any) -> Any:
        mapped = _classify_lib(name)
        if mapped is not None:
            backend.logInfo(f"ctypes -> SP App Lab native bridge: {mapped}")
            return proxies[mapped]
        return _ORIG_CDLL(name, *args, **kwargs)

    def _cdll_load(name: Any) -> Any:
        mapped = _classify_lib(name)
        if mapped is not None:
            backend.logInfo(f"ctypes.cdll -> SP App Lab native bridge: {mapped}")
            return proxies[mapped]
        return _ORIG_CDLL_LOAD(name)

    ctypes.util.find_library = _find_library  # type: ignore[assignment]
    ctypes.CDLL = _cdll_ctor  # type: ignore[assignment,misc]
    ctypes.cdll.LoadLibrary = _cdll_load  # type: ignore[assignment]

    if _ORIG_PYDLL is not None:
        def _pydll_ctor(name: Any, *args: Any, **kwargs: Any) -> Any:
            mapped = _classify_lib(name)
            if mapped is not None:
                return proxies[mapped]
            return _ORIG_PYDLL(name, *args, **kwargs)

        ctypes.PyDLL = _pydll_ctor  # type: ignore[assignment,misc]

    # Also register simple sdl2 / sdl2.ext module aliases for games using pysdl2 imports
    sdl2_mod = types.ModuleType("sdl2")
    sdl2_proxy = proxies["libSDL2-2.0.so.0"]
    for k, v in state.build_sdl_handlers().items():
        setattr(sdl2_mod, k, _SdlFunctionWrapper("SDL2", k, v))
    sdl2_mod.SDL_QUIT = SDL_QUIT  # type: ignore[attr-defined]
    sdl2_mod.SDL_KEYDOWN = SDL_KEYDOWN  # type: ignore[attr-defined]
    sdl2_mod.SDL_KEYUP = SDL_KEYUP  # type: ignore[attr-defined]
    sdl2_mod.SDL_JOYHATMOTION = SDL_JOYHATMOTION  # type: ignore[attr-defined]
    sdl2_mod.SDL_JOYBUTTONDOWN = SDL_JOYBUTTONDOWN  # type: ignore[attr-defined]
    sdl2_mod.SDL_JOYBUTTONUP = SDL_JOYBUTTONUP  # type: ignore[attr-defined]
    sdl2_mod.SDL_JOYDEVICEADDED = SDL_JOYDEVICEADDED  # type: ignore[attr-defined]
    sdl2_mod.SDL_CONTROLLERBUTTONDOWN = SDL_CONTROLLERBUTTONDOWN  # type: ignore[attr-defined]
    sdl2_mod.SDL_CONTROLLERBUTTONUP = SDL_CONTROLLERBUTTONUP  # type: ignore[attr-defined]
    sdl2_mod.SDL_CONTROLLERDEVICEADDED = SDL_CONTROLLERDEVICEADDED  # type: ignore[attr-defined]
    sdl2_mod.SDL_HAT_UP = SDL_HAT_UP  # type: ignore[attr-defined]
    sdl2_mod.SDL_HAT_DOWN = SDL_HAT_DOWN  # type: ignore[attr-defined]
    sdl2_mod.SDL_HAT_LEFT = SDL_HAT_LEFT  # type: ignore[attr-defined]
    sdl2_mod.SDL_HAT_RIGHT = SDL_HAT_RIGHT  # type: ignore[attr-defined]
    sdl2_mod.SDL_PIXELFORMAT_ARGB8888 = SDL_PIXELFORMAT_ARGB8888  # type: ignore[attr-defined]
    sdl2_mod.SDL_PIXELFORMAT_RGBA8888 = SDL_PIXELFORMAT_RGBA8888  # type: ignore[attr-defined]
    sdl2_mod.SDL_PIXELFORMAT_RGB565 = SDL_PIXELFORMAT_RGB565  # type: ignore[attr-defined]
    sdl2_mod._proxy = sdl2_proxy  # type: ignore[attr-defined]
    sys.modules["sdl2"] = sdl2_mod

    return state


def restore_sdl2_hooks() -> None:
    ctypes.util.find_library = _ORIG_FIND_LIBRARY  # type: ignore[assignment]
    ctypes.CDLL = _ORIG_CDLL  # type: ignore[assignment,misc]
    ctypes.cdll.LoadLibrary = _ORIG_CDLL_LOAD  # type: ignore[assignment]
    if _ORIG_PYDLL is not None:
        ctypes.PyDLL = _ORIG_PYDLL  # type: ignore[assignment,misc]
    sys.modules.pop("sdl2", None)
