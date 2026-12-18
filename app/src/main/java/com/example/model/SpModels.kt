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
  A("A", "z", "KeyZ", 90, 1, "SDL_CONTROLLER_BUTTON_B (RG A)"),
  B("B", "x", "KeyX", 88, 0, "SDL_CONTROLLER_BUTTON_A (RG B)"),
  X("X", "a", "KeyA", 65, 3, "SDL_CONTROLLER_BUTTON_Y (RG X)"),
  Y("Y", "s", "KeyS", 83, 2, "SDL_CONTROLLER_BUTTON_X (RG Y)"),
  L1("L1", "q", "KeyQ", 81, 4, "SDL_CONTROLLER_BUTTON_LEFTSHOULDER"),
  L2("L2", "1", "Digit1", 49, 6, "SDL_CONTROLLER_AXIS_TRIGGERLEFT"),
  R1("R1", "e", "KeyE", 69, 5, "SDL_CONTROLLER_BUTTON_RIGHTSHOULDER"),
  R2("R2", "2", "Digit2", 50, 7, "SDL_CONTROLLER_AXIS_TRIGGERRIGHT"),
  SELECT("SELECT", "Shift", "ShiftRight", 16, 8, "SDL_CONTROLLER_BUTTON_BACK"),
  START("START", "Enter", "Enter", 13, 9, "SDL_CONTROLLER_BUTTON_START"),
  MENU("MENU", "Escape", "Escape", 27, 16, "SDL_CONTROLLER_BUTTON_GUIDE"),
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
