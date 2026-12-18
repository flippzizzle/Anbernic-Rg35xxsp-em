package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.AccentRose
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.WorkbenchBorder
import com.example.ui.theme.WorkbenchSurface
import com.example.ui.theme.WorkbenchSurfaceElevated
import com.example.ui.theme.WorkbenchTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLibrarySheet(
  apps: List<AnbernicAppEntry>,
  activeAppId: String?,
  onSelectApp: (AnbernicAppEntry) -> Unit,
  onDeleteApp: (String) -> Unit,
  onPickFile: () -> Unit,
  onPickFolder: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var selectedTab by remember { mutableIntStateOf(0) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = WorkbenchSurface,
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
      Column(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = "Anbernic App Cartridge Bay",
          style = MaterialTheme.typography.titleMedium,
        )
        Text(
          text = "Load .zip/.love/.py/.lua/.html files or install an APPS folder",
          style = MaterialTheme.typography.bodyMedium,
          color = WorkbenchTextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = onPickFile,
            modifier = Modifier.weight(1f).testTag("sheet_load_file_button"),
          ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Load Zip / File")
          }
          OutlinedButton(
            onClick = onPickFolder,
            modifier = Modifier.weight(1f).testTag("sheet_install_folder_button"),
          ) {
            Icon(Icons.Filled.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("SD Folder")
          }
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      PrimaryTabRow(selectedTabIndex = selectedTab, containerColor = WorkbenchSurface) {
        Tab(
          selected = selectedTab == 0,
          onClick = { selectedTab = 0 },
          text = { Text("Apps (${apps.size})") },
        )
        Tab(
          selected = selectedTab == 1,
          onClick = { selectedTab = 1 },
          text = { Text("Install & SDK Guide") },
        )
      }

      Spacer(modifier = Modifier.height(10.dp))

      if (selectedTab == 0) {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().height(380.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(apps, key = { it.id }) { app ->
            val isActive = app.id == activeAppId
            AppCartridgeCard(
              app = app,
              isActive = isActive,
              onSelect = {
                onSelectApp(app)
                onDismiss()
              },
              onDelete = { onDeleteApp(app.id) },
            )
          }
        }
      } else {
        SdkQuickGuideView(modifier = Modifier.fillMaxWidth().height(380.dp))
      }
      Spacer(modifier = Modifier.height(16.dp))
    }
  }
}

@Composable
private fun AppCartridgeCard(
  app: AnbernicAppEntry,
  isActive: Boolean,
  onSelect: () -> Unit,
  onDelete: () -> Unit,
) {
  val accent =
    when (app.type) {
      AnbernicAppType.WEB_BUNDLE -> AccentCyan
      AnbernicAppType.LOVE2D_LUA -> AccentEmerald
      AnbernicAppType.PYTHON_PYGAME -> AccentCyan
      AnbernicAppType.SHELL_SCRIPT -> AccentEmerald
      AnbernicAppType.CHIP8_ROM -> AccentAmber
      AnbernicAppType.ANBERNIC_PACKAGE -> AccentRose
    }
  val icon =
    when (app.type) {
      AnbernicAppType.WEB_BUNDLE -> Icons.Filled.Web
      AnbernicAppType.LOVE2D_LUA -> Icons.Filled.Gamepad
      AnbernicAppType.PYTHON_PYGAME -> Icons.Filled.Code
      AnbernicAppType.SHELL_SCRIPT -> Icons.Filled.Terminal
      AnbernicAppType.CHIP8_ROM -> Icons.Filled.Memory
      AnbernicAppType.ANBERNIC_PACKAGE -> Icons.Filled.Terminal
    }

  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(12.dp))
        .background(if (isActive) accent.copy(alpha = 0.14f) else WorkbenchSurfaceElevated)
        .border(
          width = 1.dp,
          color = if (isActive) accent else WorkbenchBorder,
          shape = RoundedCornerShape(12.dp),
        )
        .clickable(onClick = onSelect)
        .padding(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier =
        Modifier
          .size(40.dp)
          .clip(RoundedCornerShape(8.dp))
          .background(accent.copy(alpha = 0.18f)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
    }
    Spacer(modifier = Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = app.name,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = app.type.badge,
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          fontWeight = FontWeight.Bold,
          color = accent,
        )
      }
      Text(
        text = app.description,
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    if (!app.isBuiltIn) {
      IconButton(onClick = onDelete) {
        Icon(
          Icons.Filled.Delete,
          contentDescription = "Delete ${app.name}",
          tint = WorkbenchTextSecondary,
          modifier = Modifier.size(20.dp),
        )
      }
    }
    IconButton(onClick = onSelect) {
      Icon(
        Icons.Filled.PlayArrow,
        contentDescription = "Run ${app.name}",
        tint = accent,
        modifier = Modifier.size(22.dp),
      )
    }
  }
}

@Composable
private fun SdkQuickGuideView(modifier: Modifier = Modifier) {
  LazyColumn(
    modifier =
      modifier
        .clip(RoundedCornerShape(10.dp))
        .background(WorkbenchSurfaceElevated)
        .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item {
      Text(
        text = "Option A: Load a .zip or single file",
        style = MaterialTheme.typography.titleSmall,
        color = AccentCyan,
      )
      Text(
        text =
          "Tap the top-bar Folder icon or 'Load Zip / File'. Zip archives with subfolders (e.g., MyApp/game.py or MyApp/main.lua) are extracted automatically and launched at 640x480.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
    item {
      Text(
        text = "Option B: Install to Virtual SD (like a real Anbernic)",
        style = MaterialTheme.typography.titleSmall,
        color = AccentEmerald,
      )
      Text(
        text =
          "Tap 'SD Folder' and select your project folder (e.g., Equine Studio/) or your entire Roms/APPS/ folder. Files are copied to the Virtual Anbernic SD Card so .sh launchers and companion folders link and run together.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
    item {
      Text(
        text = "1. LÖVE2D / Lua (.love, .lua, or .zip with main.lua)",
        style = MaterialTheme.typography.titleSmall,
        color = AccentEmerald,
      )
      Text(
        text =
          "Executes real Lua code via LuaJ VM with love.graphics, love.keyboard, love.joystick, love.filesystem, and PNG images from your zip.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
    item {
      Text(
        text = "2. Python / Pygame (.py or .zip with main.py / launch.sh)",
        style = MaterialTheme.typography.titleSmall,
        color = AccentCyan,
      )
      Text(
        text =
          "Executes Python + pygame.display / draw / event / key / font / image at 640x480 mapped to the RG35XXSP controls.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
    item {
      Text(
        text = "3. HTML5 / Canvas (.html or .zip with index.html)",
        style = MaterialTheme.typography.titleSmall,
        color = AccentCyan,
      )
      Text(
        text =
          "Runs at 640x480 with KeyboardEvents (Arrows, Z=A, X=B, A=X, S=Y, Q=L1, E=R1, Enter=Start, Shift=Select), navigator.getGamepads()[0], and window.RG35XXSP.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
    item {
      Text(
        text = "4. Shell / Dialog TUI (.sh) & CHIP-8 (.ch8)",
        style = MaterialTheme.typography.titleSmall,
        color = AccentAmber,
      )
      Text(
        text =
          "Runs shell scripts with interactive dialog/whiptail D-Pad menus or CHIP-8 binary ROMs. Note: compiled ARM64 Linux ELF binaries cannot run directly on Android and show a compatibility report instead.",
        style = MaterialTheme.typography.bodyMedium,
        color = WorkbenchTextSecondary,
      )
    }
  }
}
