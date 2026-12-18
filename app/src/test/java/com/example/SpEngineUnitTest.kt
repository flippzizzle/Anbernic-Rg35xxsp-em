package com.example

import com.example.engine.BuiltInApps
import com.example.engine.Chip8Engine
import com.example.engine.Love2dRuntime
import com.example.engine.PygameMiniRuntime
import com.example.engine.ShellScriptRuntime
import com.example.engine.WebBridgeHtmlInjector
import com.example.model.SpButton
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpEngineUnitTest {

  @Test
  fun chip8EngineExecutesBuiltInPaddleRomAndReadsInputs() {
    val vm = Chip8Engine()
    vm.loadRom(Chip8Engine.BUILT_IN_PADDLE_ROM)
    assertTrue(vm.isRunning)
    assertEquals(64, vm.width)
    assertEquals(32, vm.height)

    vm.updateInputs(setOf(SpButton.RIGHT))
    repeat(10) { vm.stepFrame(cyclesPerFrame = 12) }

    val frame = vm.snapshotPixels()
    assertEquals(64 * 32, frame.size)
    assertTrue(frame.any { it })
  }

  @Test
  fun webBridgeInjectorPreservesHtmlAndAddsHardwareApi() {
    val sample = "<!DOCTYPE html><html><head><title>MyApp</title></head><body><canvas></canvas></body></html>"
    val injected = WebBridgeHtmlInjector.injectIntoHtml(sample)
    assertTrue(injected.contains("window.RG35XXSP"))
    assertTrue(injected.contains("navigator.getGamepads"))
    assertTrue(injected.contains("width=640"))
    assertFalse(BuiltInApps.entries.isEmpty())
  }

  @Test
  fun love2dRuntimeExecutesLuaScriptAndRespondsToButtons() {
    val dir = createTempDirectory("love_test").toFile()
    try {
      File(dir, "main.lua").writeText(
        """
        local pressed = false
        function love.load()
          print("LOVE_LOADED")
        end
        function love.keypressed(k)
          if k == "z" then pressed = true end
        end
        function love.draw()
          love.graphics.setColor(0.2, 0.8, 1.0)
          love.graphics.rectangle("fill", 10, 10, 100, 60)
          if pressed then
            love.graphics.print("A_PRESSED", 20, 90)
          end
        end
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val love = Love2dRuntime(dir, "main.lua") { _, msg -> logs.add(msg) }
      assertTrue(love.start())
      assertNull(love.errorMessage)
      assertTrue(logs.contains("LOVE_LOADED"))
      love.onButtonEvent(SpButton.A, true)
      val bmp = love.stepFrame(0.016f)
      assertNotNull(bmp)
      assertEquals(640, bmp.width)
      assertEquals(480, bmp.height)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun pygameRuntimeExecutesPythonAndRendersFrame() {
    val dir = createTempDirectory("py_test").toFile()
    try {
      File(dir, "main.py").writeText(
        """
        import pygame
        pygame.init()
        screen = pygame.display.set_mode((640, 480))
        screen.fill((10, 20, 30))
        pygame.draw.rect(screen, (56, 189, 248), pygame.Rect(40, 40, 120, 80))
        pygame.display.flip()
        print("PY_DONE")
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val py = PygameMiniRuntime(dir, "main.py") { _, msg -> logs.add(msg) }
      py.runBlocking()
      assertNull(py.errorMessage)
      assertTrue(logs.contains("PY_DONE"))
      assertEquals(640, py.getDisplayBitmap().width)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun shellScriptRuntimeHandlesDialogMenuWithDpadAndA() {
    val dir = createTempDirectory("sh_test").toFile()
    try {
      val script =
        """
        echo "Booting tool..."
        CHOICE=${'$'}(dialog --menu "Pick Mode" 12 40 2 "1" "Test A" "2" "Test B")
        echo "Chosen: ${'$'}CHOICE"
        """.trimIndent()
      val sh = ShellScriptRuntime(dir, script) { _, _ -> }
      var st = sh.start()
      assertEquals(2, st.menuOptions.size)
      st = sh.handleButton(SpButton.DOWN)
      assertEquals(1, st.selectedMenuIndex)
      st = sh.handleButton(SpButton.A)
      assertTrue(st.lines.any { it.contains("Chosen: 2") })
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun pygameRuntimeSupportsDocstringsTypeAnnotationsSubfolderAssetsAndJoystick() {
    val root = createTempDirectory("py_studio_test").toFile()
    try {
      val sub = File(root, "Equine Studio").apply { mkdirs() }
      File(sub, "save.json").writeText("""{"stable": "Emerald Downs", "gold": 250}""")
      File(sub, "game.py").writeText(
        """
        ${"\"\"\""}
        Equine Studio Anbernic Game
        Multi-line docstring check!
        ${"\"\"\""}
        import json
        import os
        import pygame

        class Horse:
            def __init__(self, name: str, speed: int = 5) -> None:
                self.name = name
                self.speed = speed

        class Racer(Horse):
            def __init__(self, name: str) -> None:
                super().__init__(name, 9)

        def load_save(filename: str) -> dict:
            if not os.path.exists(filename):
                return {"gold": 0}
            with open(filename, "r") as f:
                return json.load(f)

        def main() -> None:
            pygame.init()
            pygame.joystick.init()
            joy = pygame.joystick.Joystick(0)
            joy.init()
            screen = pygame.display.set_mode((640, 480))
            data = load_save("save.json")
            racer = Racer("Comet")
            squares = [x * x for x in range(1, 5) if x % 2 == 0]
            double = lambda v: v * 2
            screen.fill((12, 18, 28))
            surf = pygame.Surface((40, 40))
            rot = pygame.transform.rotate(surf, 45)
            screen.blit(rot, (100, 100))
            hat_ok = joy.get_hat(0) == [1, 0]
            for ev in pygame.event.get():
                if ev.type == pygame.JOYHATMOTION and ev.value == [1, 0]:
                    hat_ok = True
            font = pygame.font.SysFont(None, 20, bold=True)
            txt = font.render(f"{racer.name}:{data['gold']:.0f}:{double(squares[0])}", True, (255, 255, 255))
            screen.blit(txt, (20, 20))
            pygame.display.flip()
            print(f"STUDIO_OK:{hat_ok}:{joy.get_name()}")
            return

        if __name__ == "__main__":
            main()
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val py = PygameMiniRuntime(root, "Equine Studio/game.py") { _, msg -> logs.add(msg) }
      py.onButtonEvent(SpButton.RIGHT, true)
      py.runBlocking()
      assertNull("Unexpected Python error: ${py.errorMessage}", py.errorMessage)
      assertTrue(
        "Expected STUDIO_OK log, got: $logs",
        logs.any { it.contains("STUDIO_OK:True:Anbernic RG35XXSP") },
      )
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun shellParserExtractsSubfolderPyTargetWithSpaces() {
    val sh =
      """
      #!/bin/bash
      if [ ! -f "$(cd "$(dirname "$0")" 2>/dev/null && pwd)/Equine Studio/game.py" ]; then
        echo "Missing"
      fi
      python3 "${'$'}HERE/Equine Studio/game.py"
      """.trimIndent()
    val targets = com.example.engine.AnbernicPackageParser.extractTargetPathsFromShell(sh, "Equine Studio")
    assertTrue(targets.any { it.equals("Equine Studio/game.py", ignoreCase = true) })
  }

  @Test
  fun pygameSpriteLocalsAndMultilevelSuperWorkCleanly() {
    val dir = createTempDirectory("py_sprite_test").toFile()
    try {
      File(dir, "main.py").writeText(
        """
        import pygame
        from pygame.locals import K_UP, QUIT

        class BaseActor(pygame.sprite.Sprite):
            def __init__(self):
                super().__init__()
                self.tier = 1

        class MidActor(BaseActor):
            def __init__(self):
                super().__init__()
                self.tier += 10

        class TopActor(MidActor):
            def __init__(self):
                super().__init__()
                self.image = pygame.Surface((16, 16))
                self.image.fill((255, 0, 255))
                self.image.set_colorkey((255, 0, 255))
                self.rect = self.image.get_rect(midtop=(320, 100))

            def update(self, dx):
                self.rect.x += dx

        pygame.init()
        screen = pygame.display.set_mode((640, 480))
        grp = pygame.sprite.Group()
        actor = TopActor()
        grp.add(actor)
        grp.update(5)
        grp.draw(screen)
        print(f"SPRITE_OK:{actor.tier}:{len(grp)}:{actor.rect.midtop[0]}:{K_UP}:{QUIT}")
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val py = PygameMiniRuntime(dir, "main.py") { _, msg -> logs.add(msg) }
      py.runBlocking()
      assertNull("Unexpected Python error: ${py.errorMessage}", py.errorMessage)
      assertTrue(
        "Expected SPRITE_OK log, got: $logs",
        logs.any { it.contains("SPRITE_OK:11:1:325:273:256") },
      )
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun pythonMultiModuleImportRealpathAndOpenWorkCleanly() {
    val root = createTempDirectory("py_kitchen_test").toFile()
    try {
      val sub = File(root, "Lincolns_Kitchen").apply { mkdirs() }
      File(sub, "data.json").writeText("""{"recipe": "Pancakes", "servings": 4}""")
      File(sub, "notes.txt").writeText("line1\nline2\n")
      File(sub, "main.py").writeText(
        """
        import os, sys, json, ctypes
        from pathlib import Path

        here = os.path.dirname(os.path.realpath(__file__))
        with open(os.path.join(here, "data.json"), "r") as f:
            data = json.load(f)

        p = Path(__file__).resolve().parent / "notes.txt"
        lines = []
        with open(file=str(p), mode="r") as nf:
            for ln in nf:
                lines.append(ln.strip())

        with open(str(p), "rb") as bf:
            raw = bf.read()
        head = raw[0:5]

        print(f"KITCHEN_OK:{data['recipe']}:{len(lines)}:{head.decode('utf-8')}:{ctypes is not None}:{sys is not None}")
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val py = PygameMiniRuntime(root, "Lincolns_Kitchen/main.py") { _, msg -> logs.add(msg) }
      py.runBlocking()
      assertNull("Unexpected Python error: ${py.errorMessage}", py.errorMessage)
      assertTrue(
        "Expected KITCHEN_OK log, got: $logs",
        logs.any { it.contains("KITCHEN_OK:Pancakes:2:line1:True:True") },
      )
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun ctypesSdl2BridgeRendersPollsEventsAndLoadsTtf() {
    val dir = createTempDirectory("py_sdl2_test").toFile()
    try {
      File(dir, "game.py").writeText(
        """
        import ctypes
        import ctypes.util

        sdl_path = ctypes.util.find_library("SDL2")
        if not sdl_path:
            raise RuntimeError("SDL2 unavailable")
        sdl = ctypes.CDLL(sdl_path)
        ttf = ctypes.CDLL(ctypes.util.find_library("SDL2_ttf"))

        class SDL_Rect(ctypes.Structure):
            _fields_ = [("x", ctypes.c_int), ("y", ctypes.c_int), ("w", ctypes.c_int), ("h", ctypes.c_int)]

        class SDL_Color(ctypes.Structure):
            _fields_ = [("r", ctypes.c_uint8), ("g", ctypes.c_uint8), ("b", ctypes.c_uint8), ("a", ctypes.c_uint8)]

        class SDL_Event(ctypes.Union):
            _fields_ = [("type", ctypes.c_uint32), ("padding", ctypes.c_uint8 * 56)]

        assert sdl.SDL_Init(0x00000020 | 0x00000200) == 0
        win = sdl.SDL_CreateWindow(b"Test", 0, 0, 640, 480, 0)
        ren = sdl.SDL_CreateRenderer(win, -1, 2)
        sdl.SDL_RenderSetLogicalSize(ren, 640, 480)

        sdl.SDL_SetRenderDrawColor(ren, 16, 24, 40, 255)
        sdl.SDL_RenderClear(ren)

        rect = SDL_Rect(20, 20, 100, 60)
        sdl.SDL_SetRenderDrawColor(ren, 255, 120, 40, 255)
        sdl.SDL_RenderFillRect(ren, ctypes.byref(rect))

        pix = (ctypes.c_uint32 * (16 * 16))()
        pix[0] = 0xFF00FF00
        tex = sdl.SDL_CreateTexture(ren, 0, 1, 16, 16)
        sdl.SDL_UpdateTexture(tex, None, pix, 16 * 4)
        dst = SDL_Rect(150, 20, 32, 32)
        sdl.SDL_RenderCopy(ren, tex, None, ctypes.byref(dst))

        ttf.TTF_Init()
        font = ttf.TTF_OpenFont(b"missing.ttf", 20)
        w = ctypes.c_int(0)
        h = ctypes.c_int(0)
        ttf.TTF_SizeUTF8(font, b"Hello SP", ctypes.byref(w), ctypes.byref(h))
        tsurf = ttf.TTF_RenderUTF8_Blended(font, b"Hello SP", SDL_Color(255, 255, 255, 255))
        ttex = sdl.SDL_CreateTextureFromSurface(ren, tsurf)
        sdl.SDL_RenderCopy(ren, ttex, None, ctypes.byref(SDL_Rect(20, 120, w.value, h.value)))
        sdl.SDL_RenderPresent(ren)

        ev = SDL_Event()
        got_event = False
        while sdl.SDL_PollEvent(ctypes.byref(ev)):
            if ev.type != 0:
                got_event = True

        print(f"SDL2_OK:{w.value > 0}:{h.value > 0}:{got_event}:{sdl_path}")
        """.trimIndent()
      )
      val logs = mutableListOf<String>()
      val py = PygameMiniRuntime(dir, "game.py") { _, msg -> logs.add(msg) }
      py.onButtonEvent(SpButton.A, true)
      py.runBlocking()
      assertNull("Unexpected Python error: ${py.errorMessage}", py.errorMessage)
      assertTrue(
        "Expected SDL2_OK log, got: $logs",
        logs.any { it.contains("SDL2_OK:True:True:True:libSDL2-2.0.so.0") },
      )
      assertEquals(640, py.getDisplayBitmap().width)
    } finally {
      dir.deleteRecursively()
    }
  }
}
