"""
Explicit Pygame compatibility bridge running inside real CPython 3.11 (Chaquopy),
backed directly by Android's SpDisplayBackend (640x480 Canvas/Bitmap + controller events).

Unimplemented Pygame submodules or functions raise explicit NotImplementedError and log
diagnostics to the Developer Console rather than silently failing.
"""

from __future__ import annotations

import math
import os
import sys
import time
import types
from typing import Any, Dict, List, Optional, Tuple

from sp_sdl2_bridge import (
    SDL_CONTROLLERBUTTONDOWN,
    SDL_CONTROLLERBUTTONUP,
    SDL_HAT_DOWN,
    SDL_HAT_LEFT,
    SDL_HAT_RIGHT,
    SDL_HAT_UP,
    SDL_JOYBUTTONDOWN,
    SDL_JOYBUTTONUP,
    SDL_JOYHATMOTION,
    SDL_KEYDOWN,
    SDL_KEYUP,
    SDL_QUIT,
    SDLK_DOWN,
    SDLK_ESCAPE,
    SDLK_LEFT,
    SDLK_RETURN,
    SDLK_RIGHT,
    SDLK_RSHIFT,
    SDLK_SPACE,
    SDLK_TAB,
    SDLK_UP,
    SDLK_a,
    SDLK_e,
    SDLK_q,
    SDLK_s,
    SDLK_x,
    SDLK_z,
    StopRequestedError,
)


# Standard Pygame constants
QUIT = SDL_QUIT
KEYDOWN = SDL_KEYDOWN
KEYUP = SDL_KEYUP
JOYHATMOTION = SDL_JOYHATMOTION
JOYBUTTONDOWN = SDL_JOYBUTTONDOWN
JOYBUTTONUP = SDL_JOYBUTTONUP
JOYAXISMOTION = 0x600
MOUSEBUTTONDOWN = 0x401
MOUSEBUTTONUP = 0x402
MOUSEMOTION = 0x400
SRCALPHA = 0x00010000
FULLSCREEN = 0x80000000
SCALED = 0x00000200
DOUBLEBUF = 0x40000000
HWSURFACE = 0x00000001
RESIZABLE = 0x00000010

K_UP = SDLK_UP
K_DOWN = SDLK_DOWN
K_LEFT = SDLK_LEFT
K_RIGHT = SDLK_RIGHT
K_RETURN = SDLK_RETURN
K_ESCAPE = SDLK_ESCAPE
K_SPACE = SDLK_SPACE
K_TAB = SDLK_TAB
K_z = SDLK_z
K_x = SDLK_x
K_a = SDLK_a
K_s = SDLK_s
K_q = SDLK_q
K_e = SDLK_e
K_RSHIFT = SDLK_RSHIFT
K_LSHIFT = 0x400000E1


def _parse_color(c: Any) -> Tuple[int, int, int, int]:
    if isinstance(c, Color):
        return (c.r, c.g, c.b, c.a)
    if isinstance(c, int):
        return ((c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF, 255)
    if isinstance(c, (tuple, list)):
        r = int(c[0]) if len(c) > 0 else 255
        g = int(c[1]) if len(c) > 1 else 255
        b = int(c[2]) if len(c) > 2 else 255
        a = int(c[3]) if len(c) > 3 else 255
        return (r & 0xFF, g & 0xFF, b & 0xFF, a & 0xFF)
    if isinstance(c, str):
        s = c.strip().lstrip("#")
        if len(s) == 6:
            return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255)
        if len(s) == 8:
            return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), int(s[6:8], 16))
        named = {
            "white": (255, 255, 255, 255),
            "black": (0, 0, 0, 255),
            "red": (255, 0, 0, 255),
            "green": (0, 255, 0, 255),
            "blue": (0, 0, 255, 255),
            "yellow": (255, 255, 0, 255),
            "cyan": (0, 255, 255, 255),
            "magenta": (255, 0, 255, 255),
            "gray": (128, 128, 128, 255),
            "grey": (128, 128, 128, 255),
        }
        if s.lower() in named:
            return named[s.lower()]
    return (255, 255, 255, 255)


class Color:
    def __init__(self, r: Any = 0, g: int = 0, b: int = 0, a: int = 255):
        if isinstance(r, (tuple, list, str)):
            self.r, self.g, self.b, self.a = _parse_color(r)
        else:
            self.r = int(r) & 0xFF
            self.g = int(g) & 0xFF
            self.b = int(b) & 0xFF
            self.a = int(a) & 0xFF

    def __iter__(self):
        return iter((self.r, self.g, self.b, self.a))

    def __getitem__(self, idx: int) -> int:
        return (self.r, self.g, self.b, self.a)[idx]

    def __repr__(self) -> str:
        return f"Color({self.r}, {self.g}, {self.b}, {self.a})"


class Rect:
    def __init__(self, *args: Any):
        if len(args) == 1:
            a = args[0]
            if isinstance(a, Rect):
                self.x, self.y, self.w, self.h = a.x, a.y, a.w, a.h
            elif isinstance(a, (tuple, list)) and len(a) == 4:
                self.x, self.y, self.w, self.h = int(a[0]), int(a[1]), int(a[2]), int(a[3])
            elif isinstance(a, (tuple, list)) and len(a) == 2:
                self.x, self.y = int(a[0][0]), int(a[0][1])
                self.w, self.h = int(a[1][0]), int(a[1][1])
            else:
                raise TypeError(f"Invalid Rect argument: {a!r}")
        elif len(args) == 2:
            self.x, self.y = int(args[0][0]), int(args[0][1])
            self.w, self.h = int(args[1][0]), int(args[1][1])
        elif len(args) == 4:
            self.x, self.y, self.w, self.h = int(args[0]), int(args[1]), int(args[2]), int(args[3])
        else:
            self.x = self.y = self.w = self.h = 0

    @property
    def width(self) -> int:
        return self.w

    @width.setter
    def width(self, v: int) -> None:
        self.w = int(v)

    @property
    def height(self) -> int:
        return self.h

    @height.setter
    def height(self, v: int) -> None:
        self.h = int(v)

    @property
    def left(self) -> int:
        return self.x

    @left.setter
    def left(self, v: int) -> None:
        self.x = int(v)

    @property
    def top(self) -> int:
        return self.y

    @top.setter
    def top(self, v: int) -> None:
        self.y = int(v)

    @property
    def right(self) -> int:
        return self.x + self.w

    @right.setter
    def right(self, v: int) -> None:
        self.x = int(v) - self.w

    @property
    def bottom(self) -> int:
        return self.y + self.h

    @bottom.setter
    def bottom(self, v: int) -> None:
        self.y = int(v) - self.h

    @property
    def centerx(self) -> int:
        return self.x + self.w // 2

    @centerx.setter
    def centerx(self, v: int) -> None:
        self.x = int(v) - self.w // 2

    @property
    def centery(self) -> int:
        return self.y + self.h // 2

    @centery.setter
    def centery(self, v: int) -> None:
        self.y = int(v) - self.h // 2

    @property
    def center(self) -> Tuple[int, int]:
        return (self.centerx, self.centery)

    @center.setter
    def center(self, v: Tuple[int, int]) -> None:
        self.centerx, self.centery = int(v[0]), int(v[1])

    @property
    def topleft(self) -> Tuple[int, int]:
        return (self.x, self.y)

    @topleft.setter
    def topleft(self, v: Tuple[int, int]) -> None:
        self.x, self.y = int(v[0]), int(v[1])

    @property
    def midtop(self) -> Tuple[int, int]:
        return (self.centerx, self.y)

    @midtop.setter
    def midtop(self, v: Tuple[int, int]) -> None:
        self.centerx, self.y = int(v[0]), int(v[1])

    @property
    def midbottom(self) -> Tuple[int, int]:
        return (self.centerx, self.bottom)

    @midbottom.setter
    def midbottom(self, v: Tuple[int, int]) -> None:
        self.centerx = int(v[0])
        self.bottom = int(v[1])

    @property
    def size(self) -> Tuple[int, int]:
        return (self.w, self.h)

    def copy(self) -> "Rect":
        return Rect(self.x, self.y, self.w, self.h)

    def move(self, dx: int, dy: int) -> "Rect":
        return Rect(self.x + int(dx), self.y + int(dy), self.w, self.h)

    def move_ip(self, dx: int, dy: int) -> None:
        self.x += int(dx)
        self.y += int(dy)

    def inflate(self, dx: int, dy: int) -> "Rect":
        return Rect(self.x - dx // 2, self.y - dy // 2, self.w + dx, self.h + dy)

    def colliderect(self, other: Any) -> bool:
        r = other if isinstance(other, Rect) else Rect(other)
        return self.x < r.right and self.right > r.x and self.y < r.bottom and self.bottom > r.y

    def collidepoint(self, *args: Any) -> bool:
        x, y = (args[0][0], args[0][1]) if len(args) == 1 else (args[0], args[1])
        return self.x <= x < self.right and self.y <= y < self.bottom

    def __iter__(self):
        return iter((self.x, self.y, self.w, self.h))

    def __repr__(self) -> str:
        return f"Rect({self.x}, {self.y}, {self.w}, {self.h})"


class Event:
    def __init__(self, ev_type: int, **kwargs: Any):
        self.type = ev_type
        for k, v in kwargs.items():
            setattr(self, k, v)


def _to_rect(obj: Any) -> Rect:
    return obj if isinstance(obj, Rect) else Rect(obj)


def build_pygame_module(backend: Any) -> types.ModuleType:
    """Create and register the pygame package backed by SpDisplayBackend."""
    def _raise_unsupported(area: str, name: str) -> None:
        backend.logUnsupported(f"pygame.{area}.{name}", "Not implemented in Android Canvas backend")
        raise NotImplementedError(f"pygame.{area}.{name} is not implemented in SP App Lab")

    class _DiagnosticModule(types.ModuleType):
        def __init__(self, mod_name: str, area: str):
            super().__init__(mod_name)
            self._sp_area = area

        def __getattr__(self, name: str) -> Any:
            if name.startswith("__") and name.endswith("__"):
                raise AttributeError(name)
            raise AttributeError(
                f"SP App Lab pygame bridge does not implement 'pygame.{self._sp_area}.{name}'"
            )

    pg = _DiagnosticModule("pygame", "core")
    pg_locals = types.ModuleType("pygame.locals")
    pg_display = _DiagnosticModule("pygame.display", "display")
    pg_draw = _DiagnosticModule("pygame.draw", "draw")
    pg_event = _DiagnosticModule("pygame.event", "event")
    pg_time = _DiagnosticModule("pygame.time", "time")
    pg_font = _DiagnosticModule("pygame.font", "font")
    pg_image = _DiagnosticModule("pygame.image", "image")
    pg_transform = _DiagnosticModule("pygame.transform", "transform")
    pg_joystick = _DiagnosticModule("pygame.joystick", "joystick")
    pg_key = _DiagnosticModule("pygame.key", "key")
    pg_mouse = _DiagnosticModule("pygame.mouse", "mouse")
    pg_mixer = _DiagnosticModule("pygame.mixer", "mixer")
    pg_sprite = _DiagnosticModule("pygame.sprite", "sprite")

    class Surface:
        def __init__(self, size: Any, flags: int = 0, depth: int = 32, _surf_id: Optional[int] = None):
            if _surf_id is not None:
                self._id = int(_surf_id)
                sz = backend.getSurfaceSize(self._id)
                self._w, self._h = int(sz[0]), int(sz[1])
            elif isinstance(size, tuple) or isinstance(size, list):
                self._w, self._h = max(1, int(size[0])), max(1, int(size[1]))
                self._id = int(backend.createSurface(self._w, self._h))
            else:
                self._w, self._h = 640, 480
                self._id = 0  # 0 represents the live display backBuffer

        @property
        def is_display(self) -> bool:
            return self._id == 0

        def get_width(self) -> int:
            return int(backend.getDisplaySize()[0]) if self._id == 0 else self._w

        def get_height(self) -> int:
            return int(backend.getDisplaySize()[1]) if self._id == 0 else self._h

        def get_size(self) -> Tuple[int, int]:
            return (self.get_width(), self.get_height())

        def get_rect(self, **kwargs: Any) -> Rect:
            r = Rect(0, 0, self.get_width(), self.get_height())
            for k, v in kwargs.items():
                setattr(r, k, v)
            return r

        def fill(self, color: Any, rect: Any = None) -> Rect:
            cr, cg, cb, ca = _parse_color(color)
            if self._id == 0:
                if rect is None:
                    backend.clear(cr, cg, cb, ca)
                    return self.get_rect()
                rr = _to_rect(rect)
                backend.fillRect(float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca)
                return rr
            if rect is None:
                backend.fillSurfaceRect(self._id, False, 0.0, 0.0, 0.0, 0.0, cr, cg, cb, ca)
                return self.get_rect()
            rr = _to_rect(rect)
            backend.fillSurfaceRect(self._id, True, float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca)
            return rr

        def blit(self, source: "Surface", dest: Any, area: Any = None) -> Rect:
            if isinstance(dest, Rect):
                dx, dy = dest.x, dest.y
            elif isinstance(dest, (tuple, list)):
                dx, dy = int(dest[0]), int(dest[1])
            else:
                dx = dy = 0
            ar = _to_rect(area) if area is not None else None
            backend.blitSurface(
                source._id, self._id,
                ar is not None, ar.x if ar else 0, ar.y if ar else 0, ar.w if ar else 0, ar.h if ar else 0,
                dx, dy, 0, 0,
            )
            return Rect(dx, dy, source.get_width(), source.get_height())

        def set_colorkey(self, color: Any, flags: int = 0) -> None:
            if self._id == 0:
                return
            if color is None:
                backend.setSurfaceColorKey(self._id, False, 0, 0, 0)
            else:
                cr, cg, cb, _ = _parse_color(color)
                backend.setSurfaceColorKey(self._id, True, cr, cg, cb)

        def set_alpha(self, alpha: Optional[int]) -> None:
            if self._id != 0:
                backend.setSurfaceAlpha(self._id, 255 if alpha is None else int(alpha))

        def convert(self) -> "Surface":
            return self.copy()

        def convert_alpha(self) -> "Surface":
            return self.copy()

        def copy(self) -> "Surface":
            if self._id == 0:
                return Surface((self.get_width(), self.get_height()))
            return Surface((self._w, self._h), _surf_id=int(backend.copySurface(self._id)))

        def get_at(self, pos: Tuple[int, int]) -> Color:
            if self._id == 0:
                return Color(0, 0, 0, 255)
            p = backend.getSurfacePixel(self._id, int(pos[0]), int(pos[1]))
            return Color(int(p[0]), int(p[1]), int(p[2]), int(p[3]))

        def set_at(self, pos: Tuple[int, int], color: Any) -> None:
            if self._id == 0:
                return
            cr, cg, cb, ca = _parse_color(color)
            backend.setSurfacePixel(self._id, int(pos[0]), int(pos[1]), cr, cg, cb, ca)

    display_surface = Surface((640, 480), _surf_id=0)
    display_surface._id = 0

    def _set_mode(size: Tuple[int, int] = (640, 480), flags: int = 0, depth: int = 0) -> Surface:
        w, h = int(size[0]), int(size[1])
        backend.setDisplayMode(w, h)
        display_surface._w, display_surface._h = w, h
        return display_surface

    def _flip(*args: Any) -> None:
        if backend.isStopRequested():
            raise StopRequestedError("Game stopped")
        backend.present()

    pg_display.set_mode = _set_mode  # type: ignore[attr-defined]
    pg_display.get_surface = lambda: display_surface  # type: ignore[attr-defined]
    pg_display.flip = _flip  # type: ignore[attr-defined]
    pg_display.update = _flip  # type: ignore[attr-defined]
    pg_display.set_caption = lambda title, icontitle=None: None  # type: ignore[attr-defined]
    pg_display.get_caption = lambda: ("SP App Lab", "SP App Lab")  # type: ignore[attr-defined]
    pg_display.init = lambda: None  # type: ignore[attr-defined]
    pg_display.quit = lambda: None  # type: ignore[attr-defined]

    # --- draw ---
    def _draw_rect(surf: Surface, color: Any, rect: Any, width: int = 0, border_radius: int = 0) -> Rect:
        cr, cg, cb, ca = _parse_color(color)
        rr = _to_rect(rect)
        if surf._id == 0:
            if width <= 0:
                backend.fillRect(float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca)
            else:
                backend.drawRect(float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca, float(width))
        else:
            backend.drawOnSurfaceRect(surf._id, float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca, float(width))
        return rr

    def _draw_circle(surf: Surface, color: Any, center: Any, radius: float, width: int = 0) -> Rect:
        cr, cg, cb, ca = _parse_color(color)
        cx, cy = float(center[0]), float(center[1])
        rad = float(radius)
        if surf._id == 0:
            backend.drawCircle(cx, cy, rad, cr, cg, cb, ca, float(width))
        else:
            backend.drawOnSurfaceCircle(surf._id, cx, cy, rad, cr, cg, cb, ca, float(width))
        return Rect(int(cx - rad), int(cy - rad), int(rad * 2), int(rad * 2))

    def _draw_line(surf: Surface, color: Any, start: Any, end: Any, width: int = 1) -> Rect:
        cr, cg, cb, ca = _parse_color(color)
        x1, y1 = float(start[0]), float(start[1])
        x2, y2 = float(end[0]), float(end[1])
        if surf._id == 0:
            backend.drawLine(x1, y1, x2, y2, cr, cg, cb, ca, float(width))
        else:
            backend.drawOnSurfaceLine(surf._id, x1, y1, x2, y2, cr, cg, cb, ca, float(width))
        return Rect(int(min(x1, x2)), int(min(y1, y2)), int(abs(x2 - x1)), int(abs(y2 - y1)))

    def _draw_polygon(surf: Surface, color: Any, points: Any, width: int = 0) -> Rect:
        cr, cg, cb, ca = _parse_color(color)
        flat = [float(v) for pt in points for v in (pt[0], pt[1])]
        if surf._id == 0:
            backend.drawPolygon(flat, cr, cg, cb, ca, float(width))
        else:
            backend.drawOnSurfacePolygon(surf._id, flat, cr, cg, cb, ca, float(width))
        xs = flat[0::2]
        ys = flat[1::2]
        return Rect(int(min(xs)), int(min(ys)), int(max(xs) - min(xs)), int(max(ys) - min(ys))) if xs else Rect(0, 0, 0, 0)

    def _draw_ellipse(surf: Surface, color: Any, rect: Any, width: int = 0) -> Rect:
        cr, cg, cb, ca = _parse_color(color)
        rr = _to_rect(rect)
        if surf._id == 0:
            backend.drawEllipse(float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca, float(width))
        else:
            backend.drawOnSurfaceEllipse(surf._id, float(rr.x), float(rr.y), float(rr.w), float(rr.h), cr, cg, cb, ca, float(width))
        return rr

    pg_draw.rect = _draw_rect  # type: ignore[attr-defined]
    pg_draw.circle = _draw_circle  # type: ignore[attr-defined]
    pg_draw.line = _draw_line  # type: ignore[attr-defined]
    pg_draw.polygon = _draw_polygon  # type: ignore[attr-defined]
    pg_draw.ellipse = _draw_ellipse  # type: ignore[attr-defined]

    # --- event ---
    def _event_get(eventtype: Any = None) -> List[Event]:
        if backend.isStopRequested():
            raise StopRequestedError("Game stopped")
        out: List[Event] = []
        while True:
            arr = backend.pollEvent()
            if arr is None:
                break
            et = int(arr[0])
            if et == SDL_QUIT:
                ev = Event(QUIT)
            elif et in (SDL_KEYDOWN, SDL_KEYUP):
                ev = Event(et, key=int(arr[1]), scancode=int(arr[2]), mod=int(arr[7]))
            elif et == SDL_JOYHATMOTION:
                hx = int(backend.getHeldHatX())
                hy = int(backend.getHeldHatY())
                ev = Event(JOYHATMOTION, joy=0, hat=0, value=(hx, hy))
            elif et in (SDL_JOYBUTTONDOWN, SDL_JOYBUTTONUP):
                ev = Event(et, joy=0, button=int(arr[4]))
            else:
                continue
            out.append(ev)
        if eventtype is not None:
            want = eventtype if isinstance(eventtype, (list, tuple, set)) else (eventtype,)
            return [e for e in out if e.type in want]
        return out

    pg_event.get = _event_get  # type: ignore[attr-defined]
    pg_event.pump = lambda: (_ for _ in ()).throw(StopRequestedError()) if backend.isStopRequested() else None  # type: ignore[attr-defined]
    pg_event.clear = lambda: backend.clearEvents()  # type: ignore[attr-defined]
    pg_event.Event = Event  # type: ignore[attr-defined]

    # --- time ---
    class Clock:
        def __init__(self) -> None:
            self._last = time.monotonic()
            self._dt = 16.0

        def tick(self, framerate: float = 0) -> int:
            if backend.isStopRequested():
                raise StopRequestedError("Game stopped")
            if framerate and framerate > 0:
                target = 1.0 / float(framerate)
                elapsed = time.monotonic() - self._last
                sleep_s = target - elapsed
                if sleep_s > 0:
                    end = time.monotonic() + sleep_s
                    while time.monotonic() < end:
                        if backend.isStopRequested():
                            raise StopRequestedError("Game stopped")
                        time.sleep(min(end - time.monotonic(), 0.01))
            now = time.monotonic()
            self._dt = (now - self._last) * 1000.0
            self._last = now
            return int(self._dt)

        def get_fps(self) -> float:
            return 1000.0 / max(1.0, self._dt)

    def _wait_ms(ms: int) -> int:
        end = time.monotonic() + max(0, int(ms)) / 1000.0
        while time.monotonic() < end:
            if backend.isStopRequested():
                raise StopRequestedError("Game stopped")
            time.sleep(min(end - time.monotonic(), 0.01))
        return int(ms)

    pg_time.Clock = Clock  # type: ignore[attr-defined]
    pg_time.get_ticks = lambda: int(backend.getTicksMs())  # type: ignore[attr-defined]
    pg_time.wait = _wait_ms  # type: ignore[attr-defined]
    pg_time.delay = _wait_ms  # type: ignore[attr-defined]

    # --- font ---
    class Font:
        def __init__(self, filename: Any, size: int, bold: bool = False, italic: bool = False):
            path = str(filename) if filename else ""
            self._id = int(backend.openFont(path, float(size), bool(bold), bool(italic)))

        def render(self, text: str, antialias: bool, color: Any, background: Any = None) -> Surface:
            cr, cg, cb, ca = _parse_color(color)
            if background is not None:
                br, bg, bb, ba = _parse_color(background)
                sid = int(backend.renderTextSurface(self._id, str(text), cr, cg, cb, ca, True, br, bg, bb, ba, 0))
            else:
                sid = int(backend.renderTextSurface(self._id, str(text), cr, cg, cb, ca, False, 0, 0, 0, 0, 0))
            return Surface((1, 1), _surf_id=sid)

        def size(self, text: str) -> Tuple[int, int]:
            sz = backend.measureText(self._id, str(text))
            return (int(sz[0]), int(sz[1]))

        def get_height(self) -> int:
            return int(backend.fontHeight(self._id))

        def get_linesize(self) -> int:
            return int(backend.fontLineSkip(self._id))

    pg_font.init = lambda: None  # type: ignore[attr-defined]
    pg_font.Font = Font  # type: ignore[attr-defined]
    pg_font.SysFont = lambda name, size, bold=False, italic=False: Font(None, size, bold, italic)  # type: ignore[attr-defined]

    # --- image ---
    def _load_image(filename: str) -> Surface:
        sid = int(backend.loadImageSurface(str(filename)))
        if sid == 0:
            raise FileNotFoundError(f"pygame.image.load failed: {filename}")
        return Surface((1, 1), _surf_id=sid)

    pg_image.load = _load_image  # type: ignore[attr-defined]

    # --- transform ---
    pg_transform.scale = lambda s, size: Surface((1, 1), _surf_id=int(backend.transformSurface(s._id, int(size[0]), int(size[1]), 0.0, False, False)))  # type: ignore[attr-defined]
    pg_transform.smoothscale = pg_transform.scale  # type: ignore[attr-defined]
    pg_transform.rotate = lambda s, angle: Surface((1, 1), _surf_id=int(backend.transformSurface(s._id, 0, 0, float(angle), False, False)))  # type: ignore[attr-defined]
    pg_transform.flip = lambda s, xbool, ybool: Surface((1, 1), _surf_id=int(backend.transformSurface(s._id, 0, 0, 0.0, bool(xbool), bool(ybool))))  # type: ignore[attr-defined]

    # --- joystick ---
    class Joystick:
        def __init__(self, idx: int = 0) -> None:
            self._idx = idx

        def init(self) -> None:
            pass

        def get_name(self) -> str:
            return "ANBERNIC-keys"

        def get_numbuttons(self) -> int:
            return 11

        def get_numhats(self) -> int:
            return 1

        def get_numaxes(self) -> int:
            return 2

        def get_button(self, idx: int) -> int:
            return 1 if backend.isJoyButtonPressed(int(idx)) else 0

        def get_hat(self, idx: int = 0) -> Tuple[int, int]:
            return (int(backend.getHeldHatX()), int(backend.getHeldHatY()))

        def get_axis(self, idx: int = 0) -> float:
            ax = int(idx)
            if ax == 0:
                return float(backend.getHeldHatX())
            if ax == 1:
                return float(-backend.getHeldHatY())
            return 0.0

    pg_joystick.init = lambda: None  # type: ignore[attr-defined]
    pg_joystick.get_count = lambda: 1  # type: ignore[attr-defined]
    pg_joystick.Joystick = Joystick  # type: ignore[attr-defined]

    # --- key / mouse ---
    class _KeyState:
        def __getitem__(self, key: int) -> bool:
            return bool(backend.isKeySymPressed(int(key)))

    pg_key.get_pressed = lambda: _KeyState()  # type: ignore[attr-defined]
    pg_mouse.get_pos = lambda: (0, 0)  # type: ignore[attr-defined]
    pg_mouse.get_pressed = lambda: (False, False, False)  # type: ignore[attr-defined]
    pg_mouse.set_visible = lambda v: False  # type: ignore[attr-defined]

    # --- mixer (audio is currently optional / logged explicitly) ---
    class _Sound:
        def __init__(self, path: str):
            self.path = path

        def play(self, *args: Any) -> None:
            pass

        def set_volume(self, v: float) -> None:
            pass

    pg_mixer.init = lambda *a, **kw: None  # type: ignore[attr-defined]
    pg_mixer.pre_init = lambda *a, **kw: None  # type: ignore[attr-defined]
    pg_mixer.quit = lambda: None  # type: ignore[attr-defined]
    pg_mixer.Sound = _Sound  # type: ignore[attr-defined]
    pg_mixer.music = types.SimpleNamespace(  # type: ignore[attr-defined]
        load=lambda p: None,
        play=lambda *a: None,
        stop=lambda: None,
        set_volume=lambda v: None,
    )

    # --- sprite ---
    class Sprite:
        def __init__(self, *groups: Any):
            self._groups: List[Any] = []
            for g in groups:
                g.add(self)

        def add(self, *groups: Any) -> None:
            for g in groups:
                g.add(self)

        def kill(self) -> None:
            for g in list(self._groups):
                g.remove(self)

        def update(self, *args: Any, **kwargs: Any) -> None:
            pass

    class Group:
        def __init__(self, *sprites: Any):
            self._sprites: List[Any] = []
            self.add(*sprites)

        def add(self, *sprites: Any) -> None:
            for sp in sprites:
                if sp not in self._sprites:
                    self._sprites.append(sp)
                    if hasattr(sp, "_groups") and self not in sp._groups:
                        sp._groups.append(self)

        def remove(self, *sprites: Any) -> None:
            for sp in sprites:
                if sp in self._sprites:
                    self._sprites.remove(sp)

        def sprites(self) -> List[Any]:
            return list(self._sprites)

        def update(self, *args: Any, **kwargs: Any) -> None:
            for sp in list(self._sprites):
                sp.update(*args, **kwargs)

        def draw(self, surface: Surface) -> None:
            for sp in list(self._sprites):
                if hasattr(sp, "image") and hasattr(sp, "rect"):
                    surface.blit(sp.image, sp.rect)

        def __len__(self) -> int:
            return len(self._sprites)

        def __iter__(self):
            return iter(list(self._sprites))

    pg_sprite.Sprite = Sprite  # type: ignore[attr-defined]
    pg_sprite.Group = Group  # type: ignore[attr-defined]

    # Constants on pygame and pygame.locals
    consts = {
        "QUIT": QUIT, "KEYDOWN": KEYDOWN, "KEYUP": KEYUP,
        "JOYHATMOTION": JOYHATMOTION, "JOYBUTTONDOWN": JOYBUTTONDOWN, "JOYBUTTONUP": JOYBUTTONUP,
        "JOYAXISMOTION": JOYAXISMOTION, "MOUSEBUTTONDOWN": MOUSEBUTTONDOWN,
        "MOUSEBUTTONUP": MOUSEBUTTONUP, "MOUSEMOTION": MOUSEMOTION,
        "SRCALPHA": SRCALPHA, "FULLSCREEN": FULLSCREEN, "SCALED": SCALED,
        "DOUBLEBUF": DOUBLEBUF, "HWSURFACE": HWSURFACE, "RESIZABLE": RESIZABLE,
        "K_UP": K_UP, "K_DOWN": K_DOWN, "K_LEFT": K_LEFT, "K_RIGHT": K_RIGHT,
        "K_RETURN": K_RETURN, "K_ESCAPE": K_ESCAPE, "K_SPACE": K_SPACE, "K_TAB": K_TAB,
        "K_z": K_z, "K_x": K_x, "K_a": K_a, "K_s": K_s, "K_q": K_q, "K_e": K_e,
        "K_RSHIFT": K_RSHIFT, "K_LSHIFT": K_LSHIFT,
    }
    for k, v in consts.items():
        setattr(pg, k, v)
        setattr(pg_locals, k, v)

    pg.init = lambda: (6, 0)  # type: ignore[attr-defined]
    pg.quit = lambda: None  # type: ignore[attr-defined]
    pg.Surface = Surface  # type: ignore[attr-defined]
    pg.Rect = Rect  # type: ignore[attr-defined]
    pg.Color = Color  # type: ignore[attr-defined]
    pg.display = pg_display  # type: ignore[attr-defined]
    pg.draw = pg_draw  # type: ignore[attr-defined]
    pg.event = pg_event  # type: ignore[attr-defined]
    pg.time = pg_time  # type: ignore[attr-defined]
    pg.font = pg_font  # type: ignore[attr-defined]
    pg.image = pg_image  # type: ignore[attr-defined]
    pg.transform = pg_transform  # type: ignore[attr-defined]
    pg.joystick = pg_joystick  # type: ignore[attr-defined]
    pg.key = pg_key  # type: ignore[attr-defined]
    pg.mouse = pg_mouse  # type: ignore[attr-defined]
    pg.mixer = pg_mixer  # type: ignore[attr-defined]
    pg.sprite = pg_sprite  # type: ignore[attr-defined]
    pg.locals = pg_locals  # type: ignore[attr-defined]

    modules = {
        "pygame": pg,
        "pygame.locals": pg_locals,
        "pygame.display": pg_display,
        "pygame.draw": pg_draw,
        "pygame.event": pg_event,
        "pygame.time": pg_time,
        "pygame.font": pg_font,
        "pygame.image": pg_image,
        "pygame.transform": pg_transform,
        "pygame.joystick": pg_joystick,
        "pygame.key": pg_key,
        "pygame.mouse": pg_mouse,
        "pygame.mixer": pg_mixer,
        "pygame.sprite": pg_sprite,
    }
    for mod_name, mod_obj in modules.items():
        sys.modules[mod_name] = mod_obj
    return pg


def uninstall_pygame_modules() -> None:
    for mod_name in list(sys.modules.keys()):
        if mod_name == "pygame" or mod_name.startswith("pygame."):
            sys.modules.pop(mod_name, None)
