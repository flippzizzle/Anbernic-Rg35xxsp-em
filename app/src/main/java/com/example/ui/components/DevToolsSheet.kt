package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.DisplayFilter
import com.example.model.EmulatorUiState
import com.example.model.LogLevel
import com.example.model.ShellColorway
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
fun DevToolsSheet(
  state: EmulatorUiState,
  onSelectColorway: (ShellColorway) -> Unit,
  onSelectFilter: (DisplayFilter) -> Unit,
  onToggleHaptics: () -> Unit,
  onToggleSound: () -> Unit,
  onToggleFpsHud: () -> Unit,
  onClearLogs: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var selectedTab by remember { mutableIntStateOf(0) }
  val context = LocalContext.current

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = WorkbenchSurface,
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Hardware & Dev Inspector", style = MaterialTheme.typography.titleMedium)
        if (selectedTab == 0) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
              onClick = {
                val dump = state.logs.joinToString("\n") { "${it.timestamp} [${it.level.tag}] ${it.message}" }
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("SP App Lab Console", dump))
              }
            ) {
              Icon(
                Icons.Filled.ContentCopy,
                contentDescription = "Copy console logs",
                tint = WorkbenchTextSecondary,
              )
            }
            IconButton(onClick = onClearLogs) {
              Icon(
                Icons.Filled.ClearAll,
                contentDescription = "Clear console logs",
                tint = WorkbenchTextSecondary,
              )
            }
          }
        }
      }

      PrimaryTabRow(selectedTabIndex = selectedTab, containerColor = WorkbenchSurface) {
        Tab(
          selected = selectedTab == 0,
          onClick = { selectedTab = 0 },
          text = { Text("Console (${state.logs.size})") },
        )
        Tab(
          selected = selectedTab == 1,
          onClick = { selectedTab = 1 },
          text = { Text("Shell & Display") },
        )
      }

      Spacer(modifier = Modifier.height(10.dp))

      if (selectedTab == 0) {
        SelectionContainer {
          LazyColumn(
            modifier =
              Modifier
                .fillMaxWidth()
                .height(340.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF070A0F))
                .border(1.dp, WorkbenchBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            if (state.logs.isEmpty()) {
              item {
                Text(
                  text = "Console buffer empty. Interact with buttons or app stdout.",
                  fontFamily = JetBrainsMonoFontFamily,
                  fontSize = 11.sp,
                  color = WorkbenchTextSecondary,
                )
              }
            } else {
              items(state.logs.asReversed(), key = { it.id }) { entry ->
                val tagColor =
                  when (entry.level) {
                    LogLevel.INFO -> AccentCyan
                    LogLevel.WARN -> AccentAmber
                    LogLevel.ERROR -> AccentRose
                    LogLevel.INPUT -> AccentEmerald
                  }
                val isMultiline = entry.message.contains('\n')
                if (isMultiline) {
                  Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                      text = "${entry.timestamp} [${entry.level.tag}]",
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 10.sp,
                      color = tagColor,
                    )
                    Text(
                      text = entry.message,
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 10.sp,
                      lineHeight = 14.sp,
                      color = if (entry.level == LogLevel.ERROR) Color(0xFFFECDD3) else Color(0xFFE2E8F0),
                      modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                  }
                } else {
                  Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                      text = "${entry.timestamp} [${entry.level.tag}] ",
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 10.sp,
                      color = tagColor,
                    )
                    Text(
                      text = entry.message,
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 10.sp,
                      color = Color(0xFFE2E8F0),
                    )
                  }
                }
              }
            }
          }
        }
      } else {
        Column(
          modifier = Modifier.fillMaxWidth().height(340.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text("RG35XXSP Shell Colorway", style = MaterialTheme.typography.titleSmall)
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            ShellColorway.entries.forEach { colorway ->
              val selected = colorway == state.shellColorway
              Row(
                modifier =
                  Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                      if (selected) AccentCyan.copy(alpha = 0.16f) else WorkbenchSurfaceElevated
                    )
                    .border(
                      1.dp,
                      if (selected) AccentCyan else WorkbenchBorder,
                      RoundedCornerShape(10.dp),
                    )
                    .clickable { onSelectColorway(colorway) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Box(
                  modifier =
                    Modifier
                      .size(16.dp)
                      .clip(CircleShape)
                      .background(colorway.palette.bodyTop)
                      .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = colorway.palette.displayName,
                  style = MaterialTheme.typography.labelMedium,
                )
              }
            }
          }

          Text("3.5\" IPS Display Shader", style = MaterialTheme.typography.titleSmall)
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            DisplayFilter.entries.forEach { filter ->
              FilterChip(
                selected = filter == state.displayFilter,
                onClick = { onSelectFilter(filter) },
                label = { Text(filter.label) },
              )
            }
          }

          SettingToggleRow("Tactile Haptic Feedback", state.hapticsEnabled, onToggleHaptics)
          SettingToggleRow("Emulator Audio & Chimes", state.soundEnabled, onToggleSound)
          SettingToggleRow("640×480 Telemetry Overlay", state.showFpsHud, onToggleFpsHud)
        }
      }
      Spacer(modifier = Modifier.height(16.dp))
    }
  }
}

@Composable
private fun SettingToggleRow(
  label: String,
  checked: Boolean,
  onToggle: () -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(10.dp))
        .background(WorkbenchSurfaceElevated)
        .clickable(onClick = onToggle)
        .padding(horizontal = 12.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text = label, style = MaterialTheme.typography.bodyLarge)
    Switch(checked = checked, onCheckedChange = { onToggle() })
  }
}
