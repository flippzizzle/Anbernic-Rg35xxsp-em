package com.example.model

import com.example.ui.theme.CobaltBlueShell
import com.example.ui.theme.DmgGrayShell
import com.example.ui.theme.GlacierClearShell
import com.example.ui.theme.ShellPalette
import com.example.ui.theme.SilverShell
import com.example.ui.theme.SmokeBlackShell

enum class SpButton(
  val label: String,
  val webKey: String,
  val webCode: String,
  val webKeyCode: Int,
  val gamepadIndex: Int,
  val sdlName: String,
) {
  UP("UP", "ArrowUp", "ArrowUp", 38, 12, "SDL_CONTROLLER_BUTTON_DPAD_UP"),
  DOWN("DOWN", "ArrowDown", "ArrowDown", 40, 13, "SDL_CONTROLLER_BUTTON_DPAD_DOWN"),
  LEFT("LEFT", "ArrowLeft", "ArrowLeft", 37, 14, "SDL_CONTROLLER_BUTTON_DPAD_LEFT"),
  RIGHT("RIGHT", "ArrowRight", "ArrowRight", 39, 15, "SDL_CONTROLLER_BUTTON_DPAD_RIGHT"),
  A("A", "z", "KeyZ", 90, 1, "ANBERNIC-keys b0 / A"),
  B("B", "x", "KeyX", 88, 0, "ANBERNIC-keys b1 / B"),
  X("X", "a", "KeyA", 65, 3, "ANBERNIC-keys b3 / X"),
  Y("Y", "s", "KeyS", 83, 2, "ANBERNIC-keys b2 / Y"),
  L1("L1", "q", "KeyQ", 81, 4, "ANBERNIC-keys b4 / L1"),
  L2("L2", "1", "Digit1", 49, 6, "ANBERNIC-keys b9 / L2"),
  R1("R1", "e", "KeyE", 69, 5, "ANBERNIC-keys b5 / R1"),
  R2("R2", "2", "Digit2", 50, 7, "ANBERNIC-keys b10 / R2"),
  SELECT("SELECT", "Shift", "ShiftRight", 16, 8, "ANBERNIC-keys b6 / SELECT"),
  START("START", "Enter", "Enter", 13, 9, "ANBERNIC-keys b7 / START"),
  MENU("MENU", "Escape", "Escape", 27, 16, "ANBERNIC-keys b8 / MENU"),
  VOL_UP("VOL+", "Equal", "Equal", 187, -1, "KEY_VOLUMEUP"),
  VOL_DOWN("VOL-", "Minus", "Minus", 189, -1, "KEY_VOLUMEDOWN"),
}

enum class AnbernicAppType(val badge: String) {
  WEB_BUNDLE("HTML5 / CANVAS"),
  LOVE2D_LUA("LÖVE2D / LUA"),
  PYTHON_PYGAME("PYTHON / PYGAME"),
  SHELL_SCRIPT("SHELL / TUI"),
  CHIP8_ROM("CHIP-8 VM"),
  ANBERNIC_PACKAGE("NATIVE / ELF PKG"),
}

enum class DisplayFilter(val label: String) {
  CRISP_IPS("IPS Crisp"),
  LCD_GRID("LCD Subpixel"),
  CRT_SCANLINES("CRT Scanlines"),
  DMG_GREEN("DMG Olive"),
}

enum class ShellColorway(val palette: ShellPalette) {
  SILVER(SilverShell),
  DMG_GRAY(DmgGrayShell),
  COBALT(CobaltBlueShell),
  SMOKE_BLACK(SmokeBlackShell),
  GLACIER(GlacierClearShell),
}

enum class LogLevel(val tag: String) {
  INFO("INFO"),
  WARN("WARN"),
  ERROR("ERR"),
  INPUT("HID"),
}

data class ConsoleLogEntry(
  val id: Long,
  val timestamp: String,
  val level: LogLevel,
  val message: String,
)

data class AnbernicAppEntry(
  val id: String,
  val name: String,
  val version: String = "1.0",
  val author: String = "Developer",
  val type: AnbernicAppType,
  val sourceFileName: String,
  val localDirPath: String = "",
  val entryFile: String = "index.html",
  val launchScript: String = "",
  val description: String = "",
  val detectedBindings: List<String> = emptyList(),
  val packageFiles: List<String> = emptyList(),
  val isBuiltIn: Boolean = false,
  val importedAtMillis: Long = 0L,
)

data class EmulatorUiState(
  val apps: List<AnbernicAppEntry> = emptyList(),
  val activeApp: AnbernicAppEntry? = null,
  val pressedButtons: Set<SpButton> = emptySet(),
  val logs: List<ConsoleLogEntry> = emptyList(),
  val shellColorway: ShellColorway = ShellColorway.SILVER,
  val displayFilter: DisplayFilter = DisplayFilter.CRISP_IPS,
  val integerScaling: Boolean = true,
  val hapticsEnabled: Boolean = true,
  val soundEnabled: Boolean = true,
  val showFpsHud: Boolean = true,
  val lidClosed: Boolean = false,
  val volumeLevel: Int = 75,
  val isBooting: Boolean = false,
  val appLaunchNonce: Int = 0,
  val importMessage: String? = null,
)
