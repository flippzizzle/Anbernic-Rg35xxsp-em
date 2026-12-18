package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.EmulatorUiState
import com.example.model.LogLevel
import com.example.model.SpButton
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ShellPalette
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.viewmodel.ButtonDispatchEvent
import com.example.viewmodel.Chip8FrameSnapshot
import kotlin.math.abs
import kotlinx.coroutines.flow.SharedFlow

@Composable
fun Rg35xxSpConsole(
  state: EmulatorUiState,
  chip8Frame: Chip8FrameSnapshot,
  runtimeBitmap: android.graphics.Bitmap?,
  runtimeFrameTick: Long,
  shellState: com.example.engine.ShellScreenState,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onButtonState: (SpButton, Boolean) -> Unit,
  onDpadDirections: (Set<SpButton>) -> Unit,
  onToggleLid: () -> Unit,
  onLog: (LogLevel, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = state.shellColorway.palette

  BoxWithConstraints(
    modifier = modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    val isLandscape = maxWidth > maxHeight && maxWidth > 540.dp

    if (isLandscape && !state.lidClosed) {
      LandscapeConsoleLayout(
        state = state,
        palette = palette,
        chip8Frame = chip8Frame,
        runtimeBitmap = runtimeBitmap,
        runtimeFrameTick = runtimeFrameTick,
        shellState = shellState,
        buttonEvents = buttonEvents,
        onButtonState = onButtonState,
        onDpadDirections = onDpadDirections,
        onLog = onLog,
      )
    } else {
      PortraitClamshellLayout(
        state = state,
        palette = palette,
        chip8Frame = chip8Frame,
        runtimeBitmap = runtimeBitmap,
        runtimeFrameTick = runtimeFrameTick,
        shellState = shellState,
        buttonEvents = buttonEvents,
        onButtonState = onButtonState,
        onDpadDirections = onDpadDirections,
        onToggleLid = onToggleLid,
        onLog = onLog,
      )
    }
  }
}

@Composable
private fun PortraitClamshellLayout(
  state: EmulatorUiState,
  palette: ShellPalette,
  chip8Frame: Chip8FrameSnapshot,
  runtimeBitmap: android.graphics.Bitmap?,
  runtimeFrameTick: Long,
  shellState: com.example.engine.ShellScreenState,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onButtonState: (SpButton, Boolean) -> Unit,
  onDpadDirections: (Set<SpButton>) -> Unit,
  onToggleLid: () -> Unit,
  onLog: (LogLevel, String) -> Unit,
) {
  AnimatedContent(
    targetState = state.lidClosed,
    label = "clamshell_lid_transition",
  ) { closed ->
    if (closed) {
      ClosedClamshellView(
        palette = palette,
        onOpenLid = onToggleLid,
        modifier = Modifier.widthIn(max = 420.dp).padding(horizontal = 16.dp),
      )
    } else {
      Column(
        modifier =
          Modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        // TOP CLAMSHELL LID (Screen Half)
        TopScreenHalf(
          state = state,
          palette = palette,
          chip8Frame = chip8Frame,
          runtimeBitmap = runtimeBitmap,
          runtimeFrameTick = runtimeFrameTick,
          shellState = shellState,
          buttonEvents = buttonEvents,
          onLog = onLog,
        )

        // CENTER CYLINDRICAL HINGE BARREL
        ClamshellHingeBarrel(palette = palette, lidClosed = false)

        // BOTTOM CONTROLLER DECK
        BottomControllerDeck(
          palette = palette,
          pressedButtons = state.pressedButtons,
          hapticsEnabled = state.hapticsEnabled,
          onButtonState = onButtonState,
          onDpadDirections = onDpadDirections,
        )
      }
    }
  }
}

@Composable
private fun TopScreenHalf(
  state: EmulatorUiState,
  palette: ShellPalette,
  chip8Frame: Chip8FrameSnapshot,
  runtimeBitmap: android.graphics.Bitmap?,
  runtimeFrameTick: Long,
  shellState: com.example.engine.ShellScreenState,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onLog: (LogLevel, String) -> Unit,
) {
  val shellBrush = Brush.verticalGradient(listOf(palette.bodyTop, palette.bodyBottom))
  Box(
    modifier =
      Modifier
        .fillMaxWidth()
        .shadow(12.dp, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
        .background(shellBrush)
        .border(
          width = 1.5.dp,
          color = palette.bodyHighlight.copy(alpha = 0.65f),
          shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp),
        )
        .drawBehind {
          if (palette.isTranslucent) {
            drawTranslucentPcbPattern(size, palette.bodyHighlight)
          }
        }
        .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
  ) {
    // Inner dark glass display bezel
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(14.dp))
          .background(palette.bezelOuter)
          .border(1.5.dp, palette.bezelInner, RoundedCornerShape(14.dp))
          .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      // Top corner bumper pads + tiny camera/sensor accent
      Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RubberBumperDot(palette)
        Box(
          modifier =
            Modifier
              .width(34.dp)
              .height(4.dp)
              .clip(CircleShape)
              .background(Color.White.copy(alpha = 0.1f)),
        )
        RubberBumperDot(palette)
      }

      // 4:3 640x480 IPS Virtual Screen
      VirtualScreenHost(
        activeApp = state.activeApp,
        appLaunchNonce = state.appLaunchNonce,
        isBooting = state.isBooting,
        lidClosed = state.lidClosed,
        displayFilter = state.displayFilter,
        showFpsHud = state.showFpsHud,
        volumeLevel = state.volumeLevel,
        pressedButtons = state.pressedButtons,
        chip8Frame = chip8Frame,
        runtimeBitmap = runtimeBitmap,
        runtimeFrameTick = runtimeFrameTick,
        shellState = shellState,
        buttonEvents = buttonEvents,
        onLog = onLog,
        modifier = Modifier.border(2.dp, Color.Black, RoundedCornerShape(6.dp)),
      )

      // Bottom Bezel Silkscreen + corner bumpers
      Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RubberBumperDot(palette)
        Text(
          text = "RG35XXSP  •  3.5\" IPS 640×480",
          fontFamily = SpaceGroteskFontFamily,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
          letterSpacing = 1.1.sp,
          color = Color(0xFF94A3B8),
        )
        RubberBumperDot(palette)
      }
    }
  }
}

@Composable
private fun ClamshellHingeBarrel(palette: ShellPalette, lidClosed: Boolean) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .height(22.dp)
        .padding(horizontal = 4.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(
          Brush.verticalGradient(
            listOf(palette.bodyHighlight, palette.hingeColor, palette.bodyShadow)
          )
        )
        .border(1.dp, palette.bodyShadow.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
        .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    // Left hinge seam
    Box(
      modifier =
        Modifier
          .width(2.dp)
          .fillMaxHeight()
          .background(palette.bodyShadow.copy(alpha = 0.7f)),
    )

    // Center hinge knuckle + Power/Status LEDs
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Box(
        modifier =
          Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(if (lidClosed) AccentAmber else AccentEmerald)
            .border(1.dp, Color.Black.copy(alpha = 0.45f), CircleShape),
      )
      Text(
        text = if (lidClosed) "SLEEP" else "POWER",
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 8.sp,
        fontWeight = FontWeight.Bold,
        color = palette.silkscreenText,
      )
    }

    // Right hinge seam
    Box(
      modifier =
        Modifier
          .width(2.dp)
          .fillMaxHeight()
          .background(palette.bodyShadow.copy(alpha = 0.7f)),
    )
  }
}

@Composable
private fun BottomControllerDeck(
  palette: ShellPalette,
  pressedButtons: Set<SpButton>,
  hapticsEnabled: Boolean,
  onButtonState: (SpButton, Boolean) -> Unit,
  onDpadDirections: (Set<SpButton>) -> Unit,
) {
  val shellBrush = Brush.verticalGradient(listOf(palette.bodyTop, palette.bodyBottom))
  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .shadow(14.dp, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 28.dp, bottomEnd = 28.dp))
        .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 28.dp, bottomEnd = 28.dp))
        .background(shellBrush)
        .border(
          width = 1.5.dp,
          color = palette.bodyHighlight.copy(alpha = 0.6f),
          shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 28.dp, bottomEnd = 28.dp),
        )
        .drawBehind {
          if (palette.isTranslucent) {
            drawTranslucentPcbPattern(size, palette.bodyHighlight)
          }
        }
        .padding(horizontal = 14.dp, vertical = 10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    // SHOULDER TRIGGER BAR (L2, L1, MENU, R1, R2)
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShoulderTriggerButton(
          button = SpButton.L2,
          palette = palette,
          isPressed = SpButton.L2 in pressedButtons,
          hapticsEnabled = hapticsEnabled,
          onStateChange = onButtonState,
        )
        ShoulderTriggerButton(
          button = SpButton.L1,
          palette = palette,
          isPressed = SpButton.L1 in pressedButtons,
          hapticsEnabled = hapticsEnabled,
          onStateChange = onButtonState,
        )
      }

      MenuCenterButton(
        palette = palette,
        isPressed = SpButton.MENU in pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onStateChange = onButtonState,
      )

      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShoulderTriggerButton(
          button = SpButton.R1,
          palette = palette,
          isPressed = SpButton.R1 in pressedButtons,
          hapticsEnabled = hapticsEnabled,
          onStateChange = onButtonState,
        )
        ShoulderTriggerButton(
          button = SpButton.R2,
          palette = palette,
          isPressed = SpButton.R2 in pressedButtons,
          hapticsEnabled = hapticsEnabled,
          onStateChange = onButtonState,
        )
      }
    }

    Spacer(modifier = Modifier.height(10.dp))

    // PRIMARY CONTROLS ROW: Cross D-Pad (left) & Y/X/B/A Diamond (right)
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      CrossDpad(
        palette = palette,
        pressedButtons = pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onDirectionsChange = onDpadDirections,
      )

      FaceButtonDiamond(
        palette = palette,
        pressedButtons = pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onButtonState = onButtonState,
      )
    }

    Spacer(modifier = Modifier.height(10.dp))

    // BOTTOM UTILITY ROW: VOL- | SELECT | Speaker Grille | START | VOL+
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      UtilityPillButton(
        button = SpButton.VOL_DOWN,
        displayLabel = "V-",
        palette = palette,
        isPressed = SpButton.VOL_DOWN in pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onStateChange = onButtonState,
        width = 48.dp,
      )

      UtilityPillButton(
        button = SpButton.SELECT,
        displayLabel = "SELECT",
        palette = palette,
        isPressed = SpButton.SELECT in pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onStateChange = onButtonState,
        width = 68.dp,
      )

      SpeakerGrille(palette = palette)

      UtilityPillButton(
        button = SpButton.START,
        displayLabel = "START",
        palette = palette,
        isPressed = SpButton.START in pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onStateChange = onButtonState,
        width = 68.dp,
      )

      UtilityPillButton(
        button = SpButton.VOL_UP,
        displayLabel = "V+",
        palette = palette,
        isPressed = SpButton.VOL_UP in pressedButtons,
        hapticsEnabled = hapticsEnabled,
        onStateChange = onButtonState,
        width = 48.dp,
      )
    }
  }
}

@Composable
private fun LandscapeConsoleLayout(
  state: EmulatorUiState,
  palette: ShellPalette,
  chip8Frame: Chip8FrameSnapshot,
  runtimeBitmap: android.graphics.Bitmap?,
  runtimeFrameTick: Long,
  shellState: com.example.engine.ShellScreenState,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onButtonState: (SpButton, Boolean) -> Unit,
  onDpadDirections: (Set<SpButton>) -> Unit,
  onLog: (LogLevel, String) -> Unit,
) {
  val shellBrush = Brush.verticalGradient(listOf(palette.bodyTop, palette.bodyBottom))
  Row(
    modifier =
      Modifier
        .fillMaxSize()
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .shadow(14.dp, RoundedCornerShape(24.dp))
        .clip(RoundedCornerShape(24.dp))
        .background(shellBrush)
        .border(1.5.dp, palette.bodyHighlight.copy(alpha = 0.6f), RoundedCornerShape(24.dp))
        .padding(12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Left Wing
    Column(
      modifier = Modifier.weight(0.28f).fillMaxHeight(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShoulderTriggerButton(SpButton.L2, palette, SpButton.L2 in state.pressedButtons, state.hapticsEnabled, onButtonState)
        ShoulderTriggerButton(SpButton.L1, palette, SpButton.L1 in state.pressedButtons, state.hapticsEnabled, onButtonState)
      }
      CrossDpad(palette, state.pressedButtons, state.hapticsEnabled, onDpadDirections)
      UtilityPillButton(SpButton.SELECT, "SELECT", palette, SpButton.SELECT in state.pressedButtons, state.hapticsEnabled, onButtonState, 72.dp)
    }

    // Center 4:3 Screen Bezel
    Box(
      modifier =
        Modifier
          .weight(0.44f)
          .fillMaxHeight()
          .clip(RoundedCornerShape(14.dp))
          .background(palette.bezelOuter)
          .padding(8.dp),
      contentAlignment = Alignment.Center,
    ) {
      VirtualScreenHost(
        activeApp = state.activeApp,
        appLaunchNonce = state.appLaunchNonce,
        isBooting = state.isBooting,
        lidClosed = state.lidClosed,
        displayFilter = state.displayFilter,
        showFpsHud = state.showFpsHud,
        volumeLevel = state.volumeLevel,
        pressedButtons = state.pressedButtons,
        chip8Frame = chip8Frame,
        runtimeBitmap = runtimeBitmap,
        runtimeFrameTick = runtimeFrameTick,
        shellState = shellState,
        buttonEvents = buttonEvents,
        onLog = onLog,
      )
    }

    // Right Wing
    Column(
      modifier = Modifier.weight(0.28f).fillMaxHeight(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ShoulderTriggerButton(SpButton.R1, palette, SpButton.R1 in state.pressedButtons, state.hapticsEnabled, onButtonState)
        ShoulderTriggerButton(SpButton.R2, palette, SpButton.R2 in state.pressedButtons, state.hapticsEnabled, onButtonState)
      }
      FaceButtonDiamond(palette, state.pressedButtons, state.hapticsEnabled, onButtonState)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        MenuCenterButton(palette, SpButton.MENU in state.pressedButtons, state.hapticsEnabled, onButtonState)
        UtilityPillButton(SpButton.START, "START", palette, SpButton.START in state.pressedButtons, state.hapticsEnabled, onButtonState, 72.dp)
      }
    }
  }
}

@Composable
private fun ClosedClamshellView(
  palette: ShellPalette,
  onOpenLid: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shellBrush = Brush.verticalGradient(listOf(palette.bodyTop, palette.bodyBottom))
  Column(
    modifier = modifier,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    ClamshellHingeBarrel(palette = palette, lidClosed = true)
    Box(
      modifier =
        Modifier
          .fillMaxWidth()
          .height(260.dp)
          .shadow(16.dp, RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp, topStart = 6.dp, topEnd = 6.dp))
          .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp, topStart = 6.dp, topEnd = 6.dp))
          .background(shellBrush)
          .border(1.5.dp, palette.bodyHighlight.copy(alpha = 0.6f), RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp, topStart = 6.dp, topEnd = 6.dp))
          .clickable(onClick = onOpenLid)
          .testTag("open_lid_button")
          .semantics { contentDescription = "Open RG35XXSP lid" }
          .padding(24.dp),
      contentAlignment = Alignment.Center,
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
          modifier =
            Modifier
              .width(120.dp)
              .height(42.dp)
              .clip(RoundedCornerShape(10.dp))
              .border(1.5.dp, palette.bodyShadow.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "RG35XXSP",
            fontFamily = SpaceGroteskFontFamily,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.6.sp,
            color = palette.silkscreenText,
          )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
          text = "LID CLOSED (SLEEP MODE) — TAP TO OPEN",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 11.sp,
          color = palette.silkscreenText,
        )
      }
    }
  }
}

@Composable
private fun CrossDpad(
  palette: ShellPalette,
  pressedButtons: Set<SpButton>,
  hapticsEnabled: Boolean,
  onDirectionsChange: (Set<SpButton>) -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  val dpadSize = 148.dp
  val armThickness = 46.dp

  Box(
    modifier =
      Modifier
        .size(dpadSize)
        .clip(CircleShape)
        .background(palette.dishColor.copy(alpha = 0.72f))
        .border(1.dp, palette.bodyShadow.copy(alpha = 0.35f), CircleShape)
        .testTag("dpad_control")
        .semantics { contentDescription = "Directional pad" }
        .pointerInput(hapticsEnabled) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            var prevDirs = computeDpadDirs(down.position, size.width.toFloat(), size.height.toFloat())
            onDirectionsChange(prevDirs)
            if (prevDirs.isNotEmpty() && hapticsEnabled) {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }

            while (true) {
              val event = awaitPointerEvent()
              if (event.type == PointerEventType.Release || event.changes.none { it.pressed }) {
                onDirectionsChange(emptySet())
                break
              }
              val activeChange = event.changes.firstOrNull { it.pressed }
              if (activeChange != null) {
                activeChange.consume()
                val nextDirs =
                  computeDpadDirs(activeChange.position, size.width.toFloat(), size.height.toFloat())
                if (nextDirs != prevDirs) {
                  if ((nextDirs - prevDirs).isNotEmpty() && hapticsEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                  }
                  prevDirs = nextDirs
                  onDirectionsChange(nextDirs)
                }
              }
            }
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    val up = SpButton.UP in pressedButtons
    val down = SpButton.DOWN in pressedButtons
    val left = SpButton.LEFT in pressedButtons
    val right = SpButton.RIGHT in pressedButtons

    // Vertical cross bar
    Box(
      modifier =
        Modifier
          .width(armThickness)
          .height(dpadSize - 14.dp)
          .shadow(4.dp, RoundedCornerShape(8.dp))
          .clip(RoundedCornerShape(8.dp))
          .background(palette.dpadBody)
          .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp)),
    )
    // Horizontal cross bar
    Box(
      modifier =
        Modifier
          .width(dpadSize - 14.dp)
          .height(armThickness)
          .shadow(4.dp, RoundedCornerShape(8.dp))
          .clip(RoundedCornerShape(8.dp))
          .background(palette.dpadBody)
          .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp)),
    )

    // Direction highlights & arrows
    DpadArrowLabel("▲", up, Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
    DpadArrowLabel("▼", down, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
    DpadArrowLabel("◀", left, Modifier.align(Alignment.CenterStart).padding(start = 14.dp))
    DpadArrowLabel("▶", right, Modifier.align(Alignment.CenterEnd).padding(end = 14.dp))

    // Center recessed pivot dimple
    Box(
      modifier =
        Modifier
          .size(22.dp)
          .clip(CircleShape)
          .background(palette.dpadPressed)
          .border(1.dp, Color.White.copy(alpha = 0.05f), CircleShape),
    )
  }
}

@Composable
private fun DpadArrowLabel(symbol: String, pressed: Boolean, modifier: Modifier) {
  Text(
    text = symbol,
    fontSize = 12.sp,
    color = if (pressed) Color(0xFF38BDF8) else Color(0xFF7B8494),
    modifier = modifier,
  )
}

private fun computeDpadDirs(pos: Offset, width: Float, height: Float): Set<SpButton> {
  val cx = width / 2f
  val cy = height / 2f
  val dx = pos.x - cx
  val dy = pos.y - cy
  val deadZone = minOf(width, height) * 0.11f
  if (abs(dx) < deadZone && abs(dy) < deadZone) return emptySet()

  val result = mutableSetOf<SpButton>()
  val threshold = minOf(width, height) * 0.15f
  if (dy < -threshold) result += SpButton.UP
  if (dy > threshold) result += SpButton.DOWN
  if (dx < -threshold) result += SpButton.LEFT
  if (dx > threshold) result += SpButton.RIGHT

  if (result.isEmpty()) {
    if (abs(dx) > abs(dy)) {
      result += if (dx < 0) SpButton.LEFT else SpButton.RIGHT
    } else {
      result += if (dy < 0) SpButton.UP else SpButton.DOWN
    }
  }
  return result
}

@Composable
private fun FaceButtonDiamond(
  palette: ShellPalette,
  pressedButtons: Set<SpButton>,
  hapticsEnabled: Boolean,
  onButtonState: (SpButton, Boolean) -> Unit,
) {
  Box(
    modifier =
      Modifier
        .size(148.dp)
        .clip(CircleShape)
        .background(palette.dishColor.copy(alpha = 0.65f))
        .border(1.dp, palette.bodyShadow.copy(alpha = 0.3f), CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    // Top: X
    TactileRoundButton(
      button = SpButton.X,
      color = palette.faceButtonSecondary,
      labelColor = palette.faceButtonLabel,
      isPressed = SpButton.X in pressedButtons,
      hapticsEnabled = hapticsEnabled,
      onStateChange = onButtonState,
      modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
    )
    // Left: Y
    TactileRoundButton(
      button = SpButton.Y,
      color = palette.faceButtonSecondary,
      labelColor = palette.faceButtonLabel,
      isPressed = SpButton.Y in pressedButtons,
      hapticsEnabled = hapticsEnabled,
      onStateChange = onButtonState,
      modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
    )
    // Right: A
    TactileRoundButton(
      button = SpButton.A,
      color = palette.faceButtonPrimary,
      labelColor = palette.faceButtonLabel,
      isPressed = SpButton.A in pressedButtons,
      hapticsEnabled = hapticsEnabled,
      onStateChange = onButtonState,
      modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
    )
    // Bottom: B
    TactileRoundButton(
      button = SpButton.B,
      color = palette.faceButtonPrimary,
      labelColor = palette.faceButtonLabel,
      isPressed = SpButton.B in pressedButtons,
      hapticsEnabled = hapticsEnabled,
      onStateChange = onButtonState,
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
    )
  }
}

@Composable
private fun TactileRoundButton(
  button: SpButton,
  color: Color,
  labelColor: Color,
  isPressed: Boolean,
  hapticsEnabled: Boolean,
  onStateChange: (SpButton, Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val haptic = LocalHapticFeedback.current
  val pressOffset by animateDpAsState(
    targetValue = if (isPressed) 2.dp else 0.dp,
    animationSpec = spring(stiffness = 900f),
    label = "btn_offset_${button.name}",
  )

  Box(
    modifier =
      modifier
        .size(48.dp)
        .testTag("btn_${button.name.lowercase()}")
        .semantics { contentDescription = "${button.label} button" }
        .pointerInput(button, hapticsEnabled) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            onStateChange(button, true)
            if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            waitForUpOrCancellation()
            onStateChange(button, false)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .offset(y = pressOffset)
          .size(42.dp)
          .shadow(if (isPressed) 1.dp else 5.dp, CircleShape)
          .clip(CircleShape)
          .background(
            Brush.verticalGradient(
              listOf(
                if (isPressed) color.copy(alpha = 0.85f) else color,
                if (isPressed) color else color.copy(alpha = 0.82f),
              )
            )
          )
          .border(
            width = 1.dp,
            color = if (isPressed) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.16f),
            shape = CircleShape,
          ),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = button.label,
        fontFamily = SpaceGroteskFontFamily,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = if (isPressed) Color(0xFF38BDF8) else labelColor,
      )
    }
  }
}

@Composable
private fun ShoulderTriggerButton(
  button: SpButton,
  palette: ShellPalette,
  isPressed: Boolean,
  hapticsEnabled: Boolean,
  onStateChange: (SpButton, Boolean) -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  Box(
    modifier =
      Modifier
        .minimumInteractiveComponentSize()
        .width(56.dp)
        .height(48.dp)
        .testTag("btn_${button.name.lowercase()}")
        .semantics { contentDescription = "${button.label} shoulder trigger" }
        .pointerInput(button, hapticsEnabled) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            onStateChange(button, true)
            if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            waitForUpOrCancellation()
            onStateChange(button, false)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .width(52.dp)
          .height(30.dp)
          .shadow(if (isPressed) 1.dp else 4.dp, RoundedCornerShape(8.dp))
          .clip(RoundedCornerShape(8.dp))
          .background(if (isPressed) palette.dpadPressed else palette.shoulderButton)
          .border(
            width = 1.dp,
            color = if (isPressed) Color(0xFF38BDF8) else palette.bodyHighlight.copy(alpha = 0.6f),
            shape = RoundedCornerShape(8.dp),
          ),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = button.label,
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = if (isPressed) Color(0xFF38BDF8) else palette.silkscreenText,
      )
    }
  }
}

@Composable
private fun MenuCenterButton(
  palette: ShellPalette,
  isPressed: Boolean,
  hapticsEnabled: Boolean,
  onStateChange: (SpButton, Boolean) -> Unit,
) {
  val haptic = LocalHapticFeedback.current
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .testTag("btn_menu")
        .semantics { contentDescription = "Menu button" }
        .pointerInput(hapticsEnabled) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            onStateChange(SpButton.MENU, true)
            if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            waitForUpOrCancellation()
            onStateChange(SpButton.MENU, false)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier
          .size(32.dp)
          .shadow(if (isPressed) 1.dp else 4.dp, CircleShape)
          .clip(CircleShape)
          .background(if (isPressed) palette.dpadPressed else palette.utilityButton)
          .border(
            width = 1.dp,
            color = if (isPressed) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.2f),
            shape = CircleShape,
          ),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = "M",
        fontFamily = SpaceGroteskFontFamily,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = if (isPressed) Color(0xFF38BDF8) else Color(0xFFE2E8F0),
      )
    }
  }
}

@Composable
private fun UtilityPillButton(
  button: SpButton,
  displayLabel: String,
  palette: ShellPalette,
  isPressed: Boolean,
  hapticsEnabled: Boolean,
  onStateChange: (SpButton, Boolean) -> Unit,
  width: Dp,
) {
  val haptic = LocalHapticFeedback.current
  Box(
    modifier =
      Modifier
        .minimumInteractiveComponentSize()
        .width(width)
        .height(48.dp)
        .testTag("btn_${button.name.lowercase()}")
        .semantics { contentDescription = "${button.label} button" }
        .pointerInput(button, hapticsEnabled) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            onStateChange(button, true)
            if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            waitForUpOrCancellation()
            onStateChange(button, false)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Box(
        modifier =
          Modifier
            .width(width - 6.dp)
            .height(16.dp)
            .shadow(if (isPressed) 0.dp else 3.dp, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPressed) palette.dpadPressed else palette.utilityButton)
            .border(
              1.dp,
              if (isPressed) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.14f),
              RoundedCornerShape(8.dp),
            ),
      )
      Spacer(modifier = Modifier.height(3.dp))
      Text(
        text = displayLabel,
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 8.sp,
        fontWeight = FontWeight.Bold,
        color = if (isPressed) Color(0xFF38BDF8) else palette.silkscreenText,
      )
    }
  }
}

@Composable
private fun SpeakerGrille(palette: ShellPalette) {
  Canvas(modifier = Modifier.size(width = 46.dp, height = 24.dp)) {
    val cols = 5
    val rows = 3
    val dx = size.width / (cols + 1)
    val dy = size.height / (rows + 1)
    for (r in 1..rows) {
      for (c in 1..cols) {
        drawCircle(
          color = palette.bodyShadow.copy(alpha = 0.85f),
          radius = 2.2.dp.toPx(),
          center = Offset(c * dx, r * dy),
        )
      }
    }
  }
}

@Composable
private fun RubberBumperDot(palette: ShellPalette) {
  Box(
    modifier =
      Modifier
        .size(6.dp)
        .clip(CircleShape)
        .background(palette.bodyShadow.copy(alpha = 0.7f)),
  )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTranslucentPcbPattern(
  size: Size,
  highlight: Color,
) {
  val traceColor = highlight.copy(alpha = 0.08f)
  drawRoundRect(
    color = traceColor,
    topLeft = Offset(18f, 18f),
    size = Size(size.width - 36f, size.height - 36f),
    cornerRadius = CornerRadius(18f, 18f),
    style = Stroke(width = 1.5f),
  )
  var y = 40f
  while (y < size.height - 30f) {
    drawLine(
      color = traceColor,
      start = Offset(24f, y),
      end = Offset(size.width * 0.45f, y),
      strokeWidth = 1f,
    )
    y += 42f
  }
}
