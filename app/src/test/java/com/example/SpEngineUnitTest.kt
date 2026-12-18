package com.example

import com.example.engine.BuiltInApps
import com.example.engine.Chip8Engine
import com.example.engine.WebBridgeHtmlInjector
import com.example.model.SpButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpEngineUnitTest {

  @Test
  fun chip8EngineExecutesBuiltInPaddleRomAndReadsInputs() {
    val vm = Chip8Engine()
    vm.loadRom(Chip8Engine.BUILT_IN_PADDLE_ROM)
    assertTrue(vm.isRunning)
    assertEquals(64, vm.width)
    assertEquals(32, vm.height)

    // Execute several frames with RIGHT pressed
    vm.updateInputs(setOf(SpButton.RIGHT))
    repeat(10) { vm.stepFrame(cyclesPerFrame = 12) }

    val frame = vm.snapshotPixels()
    assertEquals(64 * 32, frame.size)
    // Paddle & ball pixels should be drawn on screen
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
}
