package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppLibraryRepository
import com.example.data.HardwarePreferences
import com.example.engine.Chip8Engine
import com.example.engine.EmbeddedPythonRuntime
import com.example.engine.Love2dRuntime
import com.example.engine.RetroBuzzerAudio
import com.example.engine.ShellScriptRuntime
import com.example.engine.ShellScreenState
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
import java.util.concurrent.atomic.AtomicLong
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

  private val _runtimeBitmap = MutableStateFlow<Bitmap?>(null)
  val runtimeBitmap: StateFlow<Bitmap?> = _runtimeBitmap.asStateFlow()

  private val _runtimeFrameTick = MutableStateFlow(0L)
  val runtimeFrameTick: StateFlow<Long> = _runtimeFrameTick.asStateFlow()

  private val _shellState = MutableStateFlow(ShellScreenState())
  val shellState: StateFlow<ShellScreenState> = _shellState.asStateFlow()

  private var runtimeJob: Job? = null
  private var secondaryJob: Job? = null
  private var bootJob: Job? = null
  private var healthJob: Job? = null
  private val nextLogId = AtomicLong(1L)

  private var activeLoveRuntime: Love2dRuntime? = null
  private var activePythonRuntime: EmbeddedPythonRuntime? = null
  private var activeShellRuntime: ShellScriptRuntime? = null

  init {
    val prefs = repository.loadPreferences()
    val apps = repository.loadAllApps()
    val crashedBootAppId = repository.getPendingBootAppId()
    val lastCrashTrace = repository.consumeLastCrashTrace()

    val fallbackApp = apps.firstOrNull { it.id == "builtin_hw_tester" } ?: apps.firstOrNull()
    val requestedApp = apps.firstOrNull { it.id == prefs.lastActiveAppId } ?: fallbackApp
    val initialApp =
      if (crashedBootAppId != null && crashedBootAppId == requestedApp?.id && requestedApp.isBuiltIn.not()) {
        repository.clearPendingBoot()
        fallbackApp
      } else {
        if (crashedBootAppId != null) repository.clearPendingBoot()
        requestedApp
      }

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
    if (lastCrashTrace != null) {
      appendLog(LogLevel.ERROR, "Recovered from previous crash:\n$lastCrashTrace")
    }
    if (crashedBootAppId != null && initialApp?.id != crashedBootAppId) {
      val crashedName = apps.firstOrNull { it.id == crashedBootAppId }?.name ?: crashedBootAppId
      val notice = "Safe mode: '$crashedName' crashed on last start — switched to Hardware Tester"
      _uiState.update { it.copy(importMessage = notice) }
      appendLog(LogLevel.WARN, notice)
    }

    initialApp?.let { launchApp(it, playBoot = true, coldStartDelayMs = if (it.isBuiltIn) 0L else 250L) }
  }

  fun launchApp(app: AnbernicAppEntry, playBoot: Boolean = true, coldStartDelayMs: Long = 0L) {
    stopActiveRuntimes()
    bootJob?.cancel()
    healthJob?.cancel()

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
    if (!app.isBuiltIn) {
      repository.markAppBooting(app.id)
      healthJob =
        viewModelScope.launch {
          delay(3000L + coldStartDelayMs)
          repository.clearPendingBoot()
        }
    } else {
      repository.clearPendingBoot()
    }
    appendLog(LogLevel.INFO, "Launching [${app.type.badge}] ${app.name} (${app.entryFile})")

    if (playBoot && _uiState.value.soundEnabled) {
      buzzer.playTone(freqHz = 660.0, durationMs = 55, volumeScale = _uiState.value.volumeLevel / 100f)
    }

    when (app.type) {
      AnbernicAppType.CHIP8_ROM -> startChip8App(app)
      AnbernicAppType.LOVE2D_LUA -> startLove2dApp(app)
      AnbernicAppType.PYTHON_PYGAME -> startPygameApp(app, coldStartDelayMs)
      AnbernicAppType.SHELL_SCRIPT -> startShellScriptApp(app)
      AnbernicAppType.WEB_BUNDLE, AnbernicAppType.ANBERNIC_PACKAGE -> Unit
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

  private fun stopActiveRuntimes() {
    runtimeJob?.cancel()
    secondaryJob?.cancel()
    healthJob?.cancel()
    activePythonRuntime?.stop()
    activeLoveRuntime = null
    activePythonRuntime = null
    activeShellRuntime = null
    _runtimeBitmap.value = null
  }

  private fun startLove2dApp(app: AnbernicAppEntry) {
    val dir = File(app.localDirPath)
    val love = Love2dRuntime(dir, app.entryFile, ::appendLog)
    activeLoveRuntime = love
    runtimeJob =
      viewModelScope.launch(Dispatchers.Default) {
        love.start()
        _runtimeBitmap.value = love.getDisplayBitmap()
        _runtimeFrameTick.value = System.nanoTime()
        var lastNs = System.nanoTime()
        while (isActive) {
          val nowNs = System.nanoTime()
          val dt = (nowNs - lastNs) / 1_000_000_000f
          lastNs = nowNs
          if (!_uiState.value.lidClosed && !_uiState.value.isBooting) {
            _runtimeBitmap.value = love.stepFrame(dt)
            _runtimeFrameTick.value = nowNs
          }
          delay(16L)
        }
      }
  }

  private fun startPygameApp(app: AnbernicAppEntry, coldStartDelayMs: Long = 0L) {
    val dir = File(app.localDirPath)
    lateinit var py: EmbeddedPythonRuntime
    py = EmbeddedPythonRuntime(
      context = getApplication<Application>().applicationContext,
      appDir = dir,
      entryFile = app.entryFile,
      onLog = ::appendLog,
      onFramePresented = { bmp ->
        if (!_uiState.value.lidClosed && activePythonRuntime === py) {
          _runtimeBitmap.value = bmp
          _runtimeFrameTick.value = System.nanoTime()
        }
      },
    )
    activePythonRuntime = py
    _runtimeBitmap.value = py.getDisplayBitmap()
    _runtimeFrameTick.value = System.nanoTime()

    runtimeJob =
      viewModelScope.launch(Dispatchers.Default) {
        if (coldStartDelayMs > 0L) {
          delay(coldStartDelayMs)
        }
        py.runBlocking()
        if (activePythonRuntime === py) {
          _runtimeBitmap.value = py.getDisplayBitmap()
          _runtimeFrameTick.value = System.nanoTime()
        }
      }
  }

  private fun startShellScriptApp(app: AnbernicAppEntry) {
    val dir = File(app.localDirPath)
    val sh = ShellScriptRuntime(dir, app.launchScript, ::appendLog)
    activeShellRuntime = sh
    _shellState.value = sh.start()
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

    runtimeJob =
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

    activeLoveRuntime?.onButtonEvent(button, isDown)
    activePythonRuntime?.onButtonEvent(button, isDown)
    if (isDown) {
      activeShellRuntime?.let { _shellState.value = it.handleButton(button) }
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

  fun importAppFromUri(uri: android.net.Uri) {
    viewModelScope.launch(Dispatchers.IO) {
      val result = repository.importApp(uri)
      result
        .onSuccess { entry ->
          val all = repository.loadAllApps()
          _uiState.update {
            it.copy(apps = all, importMessage = "Running ${entry.name} (${entry.type.badge})")
          }
          appendLog(LogLevel.INFO, "Imported: ${entry.sourceFileName} -> ${entry.type.badge} (${entry.entryFile})")
          launchApp(entry, playBoot = true)
        }
        .onFailure { err ->
          val msg = err.message ?: "Failed to parse selected file."
          _uiState.update { it.copy(importMessage = "Import failed: $msg") }
          appendLog(LogLevel.ERROR, "Import error: $msg")
        }
    }
  }

  fun importDirectoryFromUri(treeUri: android.net.Uri) {
    viewModelScope.launch(Dispatchers.IO) {
      val result = repository.importDirectory(treeUri)
      result
        .onSuccess { importedList ->
          val primary = importedList.firstOrNull()
          val all = repository.loadAllApps()
          val banner =
            if (importedList.size > 1) {
              "Installed ${importedList.size} apps to Virtual SD — running ${primary?.name}"
            } else {
              "Installed ${primary?.name ?: "app"} to Virtual SD (${primary?.type?.badge})"
            }
          _uiState.update { it.copy(apps = all, importMessage = banner) }
          importedList.forEach { entry ->
            appendLog(LogLevel.INFO, "SD Install: ${entry.name} -> ${entry.type.badge} (${entry.entryFile})")
          }
          if (primary != null) {
            launchApp(primary, playBoot = true)
          }
        }
        .onFailure { err ->
          val msg = err.message ?: "Failed to install selected folder."
          _uiState.update { it.copy(importMessage = "Folder install failed: $msg") }
          appendLog(LogLevel.ERROR, "Folder install error: $msg")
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
    val ts = synchronized(timeFormat) { timeFormat.format(Date()) }
    val entry =
      ConsoleLogEntry(
        id = nextLogId.getAndIncrement(),
        timestamp = ts,
        level = level,
        message = message,
      )
    _uiState.update { state ->
      val combined = (state.logs + entry).takeLast(400)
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
    stopActiveRuntimes()
    repository.clearPendingBoot()
    bootJob?.cancel()
  }
}
