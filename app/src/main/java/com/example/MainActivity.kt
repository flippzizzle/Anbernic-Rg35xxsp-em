package com.example

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FlipToBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.SpButton
import com.example.ui.components.AppLibrarySheet
import com.example.ui.components.DevToolsSheet
import com.example.ui.components.Rg35xxSpConsole
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SpAppLabTheme
import com.example.ui.theme.WorkbenchBg
import com.example.ui.theme.WorkbenchBorder
import com.example.ui.theme.WorkbenchSurface
import com.example.ui.theme.WorkbenchTextSecondary
import com.example.viewmodel.EmulatorViewModel

class MainActivity : ComponentActivity() {

  private val viewModel: EmulatorViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    installCrashTraceRecorder()
    enableEdgeToEdge()
    setContent {
      SpAppLabTheme {
        SpAppLabRoot(viewModel = viewModel)
      }
    }
  }

  private fun installCrashTraceRecorder() {
    if (crashHandlerInstalled) return
    crashHandlerInstalled = true
    val repo = com.example.data.AppLibraryRepository(applicationContext)
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
      runCatching { repo.saveLastCrashTrace("[${thread.name}] ${throwable.stackTraceToString()}") }
      previous?.uncaughtException(thread, throwable)
    }
  }

  companion object {
    @Volatile private var crashHandlerInstalled = false
  }

  // Forward physical Bluetooth controller / keyboard presses directly into the RG35XXSP
  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    val mapped = mapAndroidKeyToSpButton(keyCode)
    if (mapped != null) {
      if (event?.repeatCount == 0) viewModel.setButtonState(mapped, true)
      return true
    }
    return super.onKeyDown(keyCode, event)
  }

  override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
    val mapped = mapAndroidKeyToSpButton(keyCode)
    if (mapped != null) {
      viewModel.setButtonState(mapped, false)
      return true
    }
    return super.onKeyUp(keyCode, event)
  }

  private fun mapAndroidKeyToSpButton(keyCode: Int): SpButton? =
    when (keyCode) {
      KeyEvent.KEYCODE_DPAD_UP -> SpButton.UP
      KeyEvent.KEYCODE_DPAD_DOWN -> SpButton.DOWN
      KeyEvent.KEYCODE_DPAD_LEFT -> SpButton.LEFT
      KeyEvent.KEYCODE_DPAD_RIGHT -> SpButton.RIGHT
      KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z -> SpButton.A
      KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X -> SpButton.B
      KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A -> SpButton.X
      KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S -> SpButton.Y
      KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_Q -> SpButton.L1
      KeyEvent.KEYCODE_BUTTON_L2 -> SpButton.L2
      KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_E -> SpButton.R1
      KeyEvent.KEYCODE_BUTTON_R2 -> SpButton.R2
      KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> SpButton.START
      KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_RIGHT -> SpButton.SELECT
      KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_ESCAPE -> SpButton.MENU
      else -> null
    }
}

@Composable
private fun SpAppLabRoot(viewModel: EmulatorViewModel) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val chip8Frame by viewModel.chip8Frame.collectAsStateWithLifecycle()
  val runtimeBitmap by viewModel.runtimeBitmap.collectAsStateWithLifecycle()
  val runtimeFrameTick by viewModel.runtimeFrameTick.collectAsStateWithLifecycle()
  val shellState by viewModel.shellState.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }

  var showLibrarySheet by remember { mutableStateOf(false) }
  var showDevToolsSheet by remember { mutableStateOf(false) }

  val filePickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        viewModel.importAppFromUri(uri)
      }
    }

  val folderPickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
      if (treeUri != null) {
        viewModel.importDirectoryFromUri(treeUri)
      }
    }

  LaunchedEffect(state.importMessage) {
    val msg = state.importMessage
    if (msg != null) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearImportMessage()
    }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize().background(WorkbenchBg),
    containerColor = WorkbenchBg,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
  ) { innerPadding ->
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
      // Compact Hardware Workbench Toolbar
      WorkbenchTopBar(
        activeAppName = state.activeApp?.name ?: "No App",
        activeAppBadge = state.activeApp?.type?.badge ?: "IDLE",
        lidClosed = state.lidClosed,
        onOpenLibrary = { showLibrarySheet = true },
        onPickFile = {
          filePickerLauncher.launch(
            arrayOf(
              "application/zip",
              "application/x-zip-compressed",
              "text/html",
              "text/plain",
              "application/octet-stream",
              "*/*",
            )
          )
        },
        onRestartApp = { viewModel.restartActiveApp() },
        onToggleLid = { viewModel.toggleLidClosed() },
        onOpenDevTools = { showDevToolsSheet = true },
      )

      // Centerpiece RG35XXSP Handheld Shell
      Rg35xxSpConsole(
        state = state,
        chip8Frame = chip8Frame,
        runtimeBitmap = runtimeBitmap,
        runtimeFrameTick = runtimeFrameTick,
        shellState = shellState,
        buttonEvents = viewModel.buttonEvents,
        onButtonState = viewModel::setButtonState,
        onDpadDirections = viewModel::setDpadDirections,
        onToggleLid = viewModel::toggleLidClosed,
        onLog = viewModel::appendLog,
        modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp),
      )
    }
  }

  if (showLibrarySheet) {
    AppLibrarySheet(
      apps = state.apps,
      activeAppId = state.activeApp?.id,
      onSelectApp = { app -> viewModel.launchApp(app, playBoot = true) },
      onDeleteApp = { id -> viewModel.deleteApp(id) },
      onPickFile = {
        showLibrarySheet = false
        filePickerLauncher.launch(arrayOf("*/*"))
      },
      onPickFolder = {
        showLibrarySheet = false
        folderPickerLauncher.launch(null)
      },
      onDismiss = { showLibrarySheet = false },
    )
  }

  if (showDevToolsSheet) {
    DevToolsSheet(
      state = state,
      onSelectColorway = viewModel::setShellColorway,
      onSelectFilter = viewModel::setDisplayFilter,
      onToggleHaptics = viewModel::toggleHaptics,
      onToggleSound = viewModel::toggleSound,
      onToggleFpsHud = viewModel::toggleFpsHud,
      onClearLogs = viewModel::clearLogs,
      onDismiss = { showDevToolsSheet = false },
    )
  }
}

@Composable
private fun WorkbenchTopBar(
  activeAppName: String,
  activeAppBadge: String,
  lidClosed: Boolean,
  onOpenLibrary: () -> Unit,
  onPickFile: () -> Unit,
  onRestartApp: () -> Unit,
  onToggleLid: () -> Unit,
  onOpenDevTools: () -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(14.dp))
        .background(WorkbenchSurface)
        .border(1.dp, WorkbenchBorder, RoundedCornerShape(14.dp))
        .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(
      modifier =
        Modifier
          .weight(1f)
          .clip(RoundedCornerShape(8.dp))
          .clickable(onClick = onOpenLibrary)
          .testTag("app_switcher_pill")
          .padding(horizontal = 6.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        Icons.Filled.Apps,
        contentDescription = stringResource(R.string.cd_app_library),
        tint = AccentCyan,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(8.dp))
      Column {
        Text(
          text = activeAppName,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "$activeAppBadge • TAP FOR APPS",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = WorkbenchTextSecondary,
          maxLines = 1,
        )
      }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(
        onClick = onPickFile,
        modifier = Modifier.testTag("load_app_button"),
      ) {
        Icon(
          Icons.Filled.FolderOpen,
          contentDescription = stringResource(R.string.cd_load_app),
          tint = AccentCyan,
          modifier = Modifier.size(20.dp),
        )
      }
      IconButton(
        onClick = onRestartApp,
        modifier = Modifier.testTag("reset_app_button"),
      ) {
        Icon(
          Icons.Filled.Refresh,
          contentDescription = stringResource(R.string.cd_reset_app),
          tint = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.size(20.dp),
        )
      }
      IconButton(
        onClick = onToggleLid,
        modifier = Modifier.testTag("toggle_lid_button"),
      ) {
        Icon(
          Icons.Filled.FlipToBack,
          contentDescription = stringResource(R.string.cd_close_lid),
          tint = if (lidClosed) AccentCyan else MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.size(20.dp),
        )
      }
      IconButton(
        onClick = onOpenDevTools,
        modifier = Modifier.testTag("dev_inspector_button"),
      ) {
        Icon(
          Icons.Filled.Terminal,
          contentDescription = stringResource(R.string.cd_dev_inspector),
          tint = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.size(20.dp),
        )
      }
    }
  }
}
