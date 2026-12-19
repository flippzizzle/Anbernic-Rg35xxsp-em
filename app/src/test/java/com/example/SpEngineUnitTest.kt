package com.example

import android.graphics.Color
import com.example.engine.AnbernicPackageParser
import com.example.engine.BuiltInApps
import com.example.engine.Chip8Engine
import com.example.engine.Love2dRuntime
import com.example.engine.ShellScriptRuntime
import com.example.engine.SpDisplayBackend
import com.example.engine.WebBridgeHtmlInjector
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
  fun shellParserExtractsSubfolderPyTargetWithSpaces() {
    val sh =
      """
      #!/bin/bash
      if [ ! -f "$(cd "$(dirname "$0")" 2>/dev/null && pwd)/Equine Studio/game.py" ]; then
        echo "Missing"
      fi
      python3 "${'$'}HERE/Equine Studio/game.py"
      """.trimIndent()
    val targets = AnbernicPackageParser.extractTargetPathsFromShell(sh, "Equine Studio")
    assertTrue(targets.any { it.equals("Equine Studio/game.py", ignoreCase = true) })
  }

  @Test
  fun spDisplayBackendHandlesFramesPixelsFontsEventsAndDiagnostics() {
    val logs = mutableListOf<Pair<LogLevel, String>>()
    var presentedCount = 0
    val backend = SpDisplayBackend(
      onLog = { level, msg -> logs.add(level to msg) },
      onFramePresented = { presentedCount++ },
    )

    backend.setDisplayMode(320, 240)
    backend.clear(10, 20, 30, 255)
    backend.fillRect(10f, 10f, 50f, 40f, 255, 100, 0, 255)

    // Test SDL_UpdateTexture raw ARGB8888 decoding (little-endian [B, G, R, A])
    val texId = backend.createTexture(2, 2, SpDisplayBackend.SDL_PIXELFORMAT_ARGB8888)
    val rawArgb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
    repeat(4) { rawArgb.putInt(0xFF00FF00.toInt()) }
    assertEquals(0, backend.updateTextureBytes(texId, false, 0, 0, 2, 2, rawArgb.array(), 8, SpDisplayBackend.SDL_PIXELFORMAT_ARGB8888))
    backend.renderCopy(texId, false, 0, 0, 0, 0, true, 80f, 20f, 16f, 16f)
    backend.present()

    assertTrue(backend.hasPresented())
    assertEquals(1, presentedCount)
    assertEquals(1L, backend.getFrameCount())
    assertEquals(640, backend.getDisplayBitmap().width)
    assertEquals(480, backend.getDisplayBitmap().height)

    // Test TTF measurement returns positive width & height even under Robolectric JVM
    val fontId = backend.openFont("", 20f)
    val sz = backend.measureText(fontId, "Hello SP")
    assertTrue("Expected positive font width, got ${sz[0]}", sz[0] > 0)
    assertTrue("Expected positive font height, got ${sz[1]}", sz[1] > 0)

    val txtSurf = backend.renderTextSurface(fontId, "Hello", 255, 255, 255, 255, false, 0, 0, 0, 0)
    assertTrue(txtSurf > 0)
    val txtTex = backend.createTextureFromSurface(txtSurf)
    assertTrue(txtTex > 0)
    backend.freeSurface(txtSurf)
    backend.destroyTexture(txtTex)
    backend.closeFont(fontId)

    // Test controller event queue & hat state
    backend.onButtonEvent(SpButton.RIGHT, true)
    assertEquals(SpDisplayBackend.SDL_HAT_RIGHT, backend.getHeldHatValue())
    assertEquals(1, backend.getHeldHatX())
    assertTrue(backend.isKeySymPressed(SpDisplayBackend.SDLK_RIGHT))
    val ev1 = backend.pollEvent()
    assertNotNull(ev1)
    assertEquals(SpDisplayBackend.SDL_KEYDOWN, ev1!![0])
    assertEquals(SpDisplayBackend.SDLK_RIGHT, ev1[1])

    backend.onButtonEvent(SpButton.A, true)
    assertTrue(backend.isJoyButtonPressed(0))
    assertTrue(backend.isControllerButtonPressed(SpDisplayBackend.SDL_CONTROLLER_BUTTON_A))

    // Test unsupported API diagnostic logging and error screen rendering
    backend.logUnsupported("SDL2.SDL_FakeMissing", "test")
    assertTrue(logs.any { it.first == LogLevel.ERROR && it.second.contains("SDL2.SDL_FakeMissing") })
    backend.renderDiagnosticError("CPYTHON ERROR", "Traceback (most recent call last):\n  File \"game.py\", line 1\nRuntimeError: Boom")
    assertEquals(2, presentedCount)

    // Test stop flag enqueues SDL_QUIT
    backend.clearEvents()
    backend.requestStop()
    assertTrue(backend.isStopRequested())
    val quitEv = backend.pollEvent()
    assertNotNull(quitEv)
    assertEquals(SpDisplayBackend.SDL_QUIT, quitEv!![0])

    // Test direct surface pixel round-trip and texture query metadata
    val pxSurf = backend.createSurface(4, 4)
    backend.setSurfacePixel(pxSurf, 1, 2, 12, 34, 56, 255)
    val px = backend.getSurfacePixel(pxSurf, 1, 2)
    assertEquals(12, px[0])
    assertEquals(34, px[1])
    assertEquals(56, px[2])
    assertEquals(255, px[3])

    // Test BMP export writes valid 54-byte header + 4x4x4 pixel payload
    val tmpBmp = kotlin.io.path.createTempFile("sp_test_", ".bmp").toFile()
    try {
      assertTrue(backend.saveSurfaceBmp(pxSurf, tmpBmp.absolutePath))
      val bmpBytes = tmpBmp.readBytes()
      assertEquals(54 + 4 * 4 * 4, bmpBytes.size)
      assertEquals('B'.code.toByte(), bmpBytes[0])
      assertEquals('M'.code.toByte(), bmpBytes[1])
    } finally {
      tmpBmp.delete()
    }
    backend.freeSurface(pxSurf)

    // Test SDL_RenderReadPixels returns expected byte buffer length
    val readBuf = backend.readPixels(true, 0, 0, 4, 4, SpDisplayBackend.SDL_PIXELFORMAT_ARGB8888, 16)
    assertEquals(64, readBuf.size)

    val q = backend.queryTexture(texId)
    assertEquals(SpDisplayBackend.SDL_PIXELFORMAT_ARGB8888, q[0])
    assertEquals(2, q[1])
    assertEquals(2, q[2])
    backend.destroyTexture(texId)
  }

  @Test
  fun anbernicKeysMappingMatchesVerifiedStockOsSpec() {
    val backend = SpDisplayBackend(onLog = { _, _ -> }, onFramePresented = {})

    // Exact verified raw SDL joystick ("ANBERNIC-keys") button indices
    assertEquals("ANBERNIC-keys", SpDisplayBackend.JOYSTICK_NAME)
    assertEquals(0, backend.buttonToJoyButtonIndex(SpButton.A))
    assertEquals(1, backend.buttonToJoyButtonIndex(SpButton.B))
    assertEquals(2, backend.buttonToJoyButtonIndex(SpButton.Y))
    assertEquals(3, backend.buttonToJoyButtonIndex(SpButton.X))
    assertEquals(4, backend.buttonToJoyButtonIndex(SpButton.L1))
    assertEquals(5, backend.buttonToJoyButtonIndex(SpButton.R1))
    assertEquals(6, backend.buttonToJoyButtonIndex(SpButton.SELECT))
    assertEquals(7, backend.buttonToJoyButtonIndex(SpButton.START))
    assertEquals(8, backend.buttonToJoyButtonIndex(SpButton.MENU))
    assertEquals(9, backend.buttonToJoyButtonIndex(SpButton.L2))
    assertEquals(10, backend.buttonToJoyButtonIndex(SpButton.R2))

    // Device-added events fire once per session
    backend.enqueueDeviceAddedEvents()
    backend.enqueueDeviceAddedEvents()
    val dev1 = backend.pollEvent()
    val dev2 = backend.pollEvent()
    assertNotNull(dev1)
    assertNotNull(dev2)
    assertNull(backend.pollEvent())
    assertEquals(SpDisplayBackend.SDL_JOYDEVICEADDED, dev1!![0])
    assertEquals(SpDisplayBackend.SDL_CONTROLLERDEVICEADDED, dev2!![0])

    // Verify X (b3) & Y (b2) events carry exact joy index + real scancode
    backend.onButtonEvent(SpButton.X, true)
    assertTrue(backend.isJoyButtonPressed(3))
    assertFalse(backend.isJoyButtonPressed(2))
    val xKeyEv = backend.pollEvent()!!
    val xJoyEv = backend.pollEvent()!!
    val xCtrlEv = backend.pollEvent()!!
    assertEquals(SpDisplayBackend.SDL_KEYDOWN, xKeyEv[0])
    assertEquals(SpDisplayBackend.SDLK_a, xKeyEv[1])
    assertEquals(SpDisplayBackend.SDL_SCANCODE_A, xKeyEv[2])
    assertEquals(SpDisplayBackend.SDL_JOYBUTTONDOWN, xJoyEv[0])
    assertEquals(3, xJoyEv[4])
    assertEquals(SpDisplayBackend.SDL_CONTROLLERBUTTONDOWN, xCtrlEv[0])
    assertEquals(SpDisplayBackend.SDL_CONTROLLER_BUTTON_X, xCtrlEv[5])
    backend.onButtonEvent(SpButton.X, false)
    backend.clearEvents()

    backend.onButtonEvent(SpButton.Y, true)
    assertTrue(backend.isJoyButtonPressed(2))
    assertFalse(backend.isJoyButtonPressed(3))
    val yKeyEv = backend.pollEvent()!!
    val yJoyEv = backend.pollEvent()!!
    assertEquals(SpDisplayBackend.SDL_SCANCODE_S, yKeyEv[2])
    assertEquals(SpDisplayBackend.SDL_JOYBUTTONDOWN, yJoyEv[0])
    assertEquals(2, yJoyEv[4])
  }
}
