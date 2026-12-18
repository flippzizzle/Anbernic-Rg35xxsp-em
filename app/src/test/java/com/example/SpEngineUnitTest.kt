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
}
