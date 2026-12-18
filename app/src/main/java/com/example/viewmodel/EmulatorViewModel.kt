package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppLibraryRepository
import com.example.data.HardwarePreferences
import com.example.engine.Chip8Engine
import com.example.engine.RetroBuzzerAudio
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import com.example.model.ConsoleLogEntry
import com.example.model.DisplayFilter
import com.example.model.EmulatorUiState
import com.example.model.LogLevel
import com.example.model.ShellColorway
import com.example.model.SpButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ButtonDispatchEvent(val button: SpButton, val isDown: Boolean)

data class Chip8FrameSnapshot(
  val width: Int = 64,
  val height: Int = 32,
  val pixels: BooleanArray = BooleanArray(64 * 32),
  val cycles: Long = 0L,
)

class EmulatorViewModel(application: Application) : AndroidViewModel(application) {

  private val repository = AppLibraryRepository(application.applicationContext)
  private val chip8 = Chip8Engine()
  private val buzzer = RetroBuzzerAudio()
  private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

  private val _uiState = MutableStateFlow(EmulatorUiState())
  val uiState: StateFlow<EmulatorUiState> = _uiState.asStateFlow()

  private val _buttonEvents = MutableSharedFlow<ButtonDispatchEvent>(extraBufferCapacity = 64)
  val buttonEvents: SharedFlow<ButtonDispatchEvent> = _buttonEvents.asSharedFlow()

  private val _chip8Frame = MutableStateFlow(Chip8FrameSnapshot())
  val chip8Frame: StateFlow<Chip8FrameSnapshot> = _chip8Frame.asStateFlow()

  private var chip8Job: Job? = null
  private var bootJob: Job? = null
  private var nextLogId = 1L

  init {
    val prefs = repository.loadPreferences()
    val apps = repository.loadAllApps()
    val initialApp = apps.firstOrNull { it.id == prefs.lastActiveAppId } ?: apps.firstOrNull()

    _uiState.value =
      EmulatorUiState(
        apps = apps,
        activeApp = initialApp,
        shellColorway = prefs.shellColorway,
        displayFilter = prefs.displayFilter,
        integerScaling = prefs.integerScaling,
        hapticsEnabled = prefs.hapticsEnabled,
        soundEnabled = prefs.soundEnabled,
        showFpsHud = prefs.showFpsHud,
      )

    appendLog(LogLevel.INFO, "RG35XXSP Virtual Hardware initialized (640x480 4:3 IPS)")
    initialApp?.let { launchApp(it, playBoot = true) }
  }

  fun launchApp(app: AnbernicAppEntry, playBoot: Boolean = true) {
    chip8Job?.cancel()
    bootJob?.cancel()

    _uiState.update {
      it.copy(
        activeApp = app,
        lidClosed = false,
        pressedButtons = emptySet(),
        isBooting = playBoot,
        appLaunchNonce = it.appLaunchNonce + 1,
      )
    }

    persistPrefs()
    appendLog(LogLevel.INFO, "Mounting [${app.type.badge}] ${app.name} (${app.sourceFileName})")

    if (playBoot && _uiState.value.soundEnabled) {
      buzzer.playTone(freqHz = 660.0, durationMs = 55, volumeScale = _uiState.value.volumeLevel / 100f)
    }

    if (app.type == AnbernicAppType.CHIP8_ROM) {
      startChip8App(app)
    }

    if (playBoot) {
      bootJob =
        viewModelScope.launch {
          delay(420)
          _uiState.update { it.copy(isBooting = false) }
        }
    }
  }

  fun restartActiveApp() {
    val current = _uiState.value.activeApp ?: return
    launchApp(current, playBoot = true)
  }

  private fun startChip8App(app: AnbernicAppEntry) {
    val romBytes =
      if (app.isBuiltIn) {
        Chip8Engine.BUILT_IN_PADDLE_ROM
      } else {
        val file = File(app.localDirPath, app.entryFile)
        if (file.exists()) file.readBytes() else Chip8Engine.BUILT_IN_PADDLE_ROM
      }
    chip8.loadRom(romBytes)
    _chip8Frame.value =
      Chip8FrameSnapshot(
        width = chip8.width,
        height = chip8.height,
        pixels = chip8.snapshotPixels(),
        cycles = chip8.totalCycles,
      )

    chip8Job =
      viewModelScope.launch(Dispatchers.Default) {
        while (isActive) {
          if (!_uiState.value.lidClosed && !_uiState.value.isBooting) {
            chip8.updateInputs(_uiState.value.pressedButtons)
            val beep = chip8.stepFrame(cyclesPerFrame = 11)
            if (beep && _uiState.value.soundEnabled) {
              buzzer.playTone(
                freqHz = 520.0,
                durationMs = 45,
                volumeScale = _uiState.value.volumeLevel / 100f,
              )
            }
            _chip8Frame.value =
              Chip8FrameSnapshot(
                width = chip8.width,
                height = chip8.height,
                pixels = chip8.snapshotPixels(),
                cycles = chip8.totalCycles,
              )
          }
          delay(16L)
        }
      }
  }

  fun setButtonState(button: SpButton, isDown: Boolean) {
    val currentPressed = _uiState.value.pressedButtons
    val alreadyDown = button in currentPressed
    if (alreadyDown == isDown) return

    val updated = if (isDown) currentPressed + button else currentPressed - button
    _uiState.update { state ->
      val nextVol =
        when {
          isDown && button == SpButton.VOL_UP -> (state.volumeLevel + 10).coerceAtMost(100)
          isDown && button == SpButton.VOL_DOWN -> (state.volumeLevel - 10).coerceAtLeast(0)
          else -> state.volumeLevel
        }
      state.copy(pressedButtons = updated, volumeLevel = nextVol)
    }

    _buttonEvents.tryEmit(ButtonDispatchEvent(button, isDown))
    if (isDown) {
      appendLog(LogLevel.INPUT, "${button.label} -> ${button.webCode} (${button.sdlName})")
    }
  }

  fun setDpadDirections(activeDirs: Set<SpButton>) {
    val allDirs = setOf(SpButton.UP, SpButton.DOWN, SpButton.LEFT, SpButton.RIGHT)
    allDirs.forEach { dir ->
      val shouldBeDown = dir in activeDirs
      val isCurrentlyDown = dir in _uiState.value.pressedButtons
      if (shouldBeDown != isCurrentlyDown) {
        setButtonState(dir, shouldBeDown)
      }
    }
  }

  fun importAppFromUri(uri: Uri) {
    viewModelScope.launch(Dispatchers.IO) {
      val result = repository.importApp(uri)
      result
        .onSuccess { entry ->
          val all = repository.loadAllApps()
          _uiState.update {
            it.copy(apps = all, importMessage = "Loaded ${entry.name} (${entry.type.badge})")
          }
          appendLog(LogLevel.INFO, "Imported package: ${entry.sourceFileName} -> ${entry.name}")
          launchApp(entry, playBoot = true)
        }
        .onFailure { err ->
          val msg = err.message ?: "Failed to parse selected file."
          _uiState.update { it.copy(importMessage = "Import failed: $msg") }
          appendLog(LogLevel.ERROR, "Import error: $msg")
        }
    }
  }

  fun deleteApp(appId: String) {
    viewModelScope.launch(Dispatchers.IO) {
      val remaining = repository.deleteImportedApp(appId)
      val wasActive = _uiState.value.activeApp?.id == appId
      _uiState.update { it.copy(apps = remaining) }
      appendLog(LogLevel.WARN, "Removed imported app ($appId)")
      if (wasActive) {
        remaining.firstOrNull()?.let { launchApp(it, playBoot = true) }
      }
    }
  }

  fun clearImportMessage() {
    _uiState.update { it.copy(importMessage = null) }
  }

  fun toggleLidClosed() {
    val next = !_uiState.value.lidClosed
    _uiState.update { it.copy(lidClosed = next, pressedButtons = emptySet()) }
    appendLog(
      LogLevel.INFO,
      if (next) "Clamshell lid CLOSED — device entered sleep/suspend"
      else "Clamshell lid OPEN — resumed 640x480 IPS display",
    )
  }

  fun setShellColorway(colorway: ShellColorway) {
    _uiState.update { it.copy(shellColorway = colorway) }
    persistPrefs()
  }

  fun setDisplayFilter(filter: DisplayFilter) {
    _uiState.update { it.copy(displayFilter = filter) }
    persistPrefs()
  }

  fun toggleIntegerScaling() {
    _uiState.update { it.copy(integerScaling = !it.integerScaling) }
    persistPrefs()
  }

  fun toggleHaptics() {
    _uiState.update { it.copy(hapticsEnabled = !it.hapticsEnabled) }
    persistPrefs()
  }

  fun toggleSound() {
    _uiState.update { it.copy(soundEnabled = !it.soundEnabled) }
    persistPrefs()
  }

  fun toggleFpsHud() {
    _uiState.update { it.copy(showFpsHud = !it.showFpsHud) }
    persistPrefs()
  }

  fun appendLog(level: LogLevel, message: String) {
    val entry =
      ConsoleLogEntry(
        id = nextLogId++,
        timestamp = timeFormat.format(Date()),
        level = level,
        message = message,
      )
    _uiState.update { state ->
      val combined = (state.logs + entry).takeLast(160)
      state.copy(logs = combined)
    }
  }

  fun clearLogs() {
    _uiState.update { it.copy(logs = emptyList()) }
  }

  private fun persistPrefs() {
    val s = _uiState.value
    repository.savePreferences(
      HardwarePreferences(
        shellColorway = s.shellColorway,
        displayFilter = s.displayFilter,
        integerScaling = s.integerScaling,
        hapticsEnabled = s.hapticsEnabled,
        soundEnabled = s.soundEnabled,
        showFpsHud = s.showFpsHud,
        lastActiveAppId = s.activeApp?.id ?: "builtin_hw_tester",
      )
    )
  }

  override fun onCleared() {
    super.onCleared()
    chip8Job?.cancel()
    bootJob?.cancel()
  }
}
