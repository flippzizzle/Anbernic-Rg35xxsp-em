package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Studio Workbench Surface Palette
val WorkbenchBg = Color(0xFF0E1117)
val WorkbenchSurface = Color(0xFF161B24)
val WorkbenchSurfaceElevated = Color(0xFF1F2633)
val WorkbenchBorder = Color(0xFF2D3748)
val WorkbenchTextPrimary = Color(0xFFF0F4F8)
val WorkbenchTextSecondary = Color(0xFF94A3B8)

val AccentCyan = Color(0xFF38BDF8)
val AccentAmber = Color(0xFFF59E0B)
val AccentEmerald = Color(0xFF10B981)
val AccentRose = Color(0xFFF43F5E)

// Authentic RG35XXSP Shell Colorways
data class ShellPalette(
  val id: String,
  val displayName: String,
  val bodyTop: Color,
  val bodyBottom: Color,
  val bodyHighlight: Color,
  val bodyShadow: Color,
  val hingeColor: Color,
  val bezelOuter: Color,
  val bezelInner: Color,
  val dpadBody: Color,
  val dpadPressed: Color,
  val dishColor: Color,
  val faceButtonPrimary: Color,
  val faceButtonSecondary: Color,
  val faceButtonLabel: Color,
  val utilityButton: Color,
  val shoulderButton: Color,
  val silkscreenText: Color,
  val isTranslucent: Boolean = false,
)

val SilverShell =
  ShellPalette(
    id = "silver",
    displayName = "Retro Silver",
    bodyTop = Color(0xFFD6DAE0),
    bodyBottom = Color(0xFFB3B9C2),
    bodyHighlight = Color(0xFFEEF1F5),
    bodyShadow = Color(0xFF7D8591),
    hingeColor = Color(0xFFA8AFBA),
    bezelOuter = Color(0xFF1A1D22),
    bezelInner = Color(0xFF0D0F12),
    dpadBody = Color(0xFF24272D),
    dpadPressed = Color(0xFF14161A),
    dishColor = Color(0xFFC2C8D1),
    faceButtonPrimary = Color(0xFF252830),
    faceButtonSecondary = Color(0xFF252830),
    faceButtonLabel = Color(0xFFE5E9F0),
    utilityButton = Color(0xFF333842),
    shoulderButton = Color(0xFF9EA5B0),
    silkscreenText = Color(0xFF47505E),
  )

val DmgGrayShell =
  ShellPalette(
    id = "dmg_gray",
    displayName = "DMG Classic",
    bodyTop = Color(0xFFC9C4B8),
    bodyBottom = Color(0xFFAEA89A),
    bodyHighlight = Color(0xFFE0DCD2),
    bodyShadow = Color(0xFF787368),
    hingeColor = Color(0xFFA39E91),
    bezelOuter = Color(0xFF3D4047),
    bezelInner = Color(0xFF181A1E),
    dpadBody = Color(0xFF202226),
    dpadPressed = Color(0xFF111215),
    dishColor = Color(0xFFB8B2A5),
    faceButtonPrimary = Color(0xFF8C1D40),
    faceButtonSecondary = Color(0xFF6B1531),
    faceButtonLabel = Color(0xFFF5ECEF),
    utilityButton = Color(0xFF54514C),
    shoulderButton = Color(0xFF8E887B),
    silkscreenText = Color(0xFF3B3832),
  )

val CobaltBlueShell =
  ShellPalette(
    id = "cobalt",
    displayName = "Cobalt Blue",
    bodyTop = Color(0xFF1E40AF),
    bodyBottom = Color(0xFF172E7C),
    bodyHighlight = Color(0xFF3B66D8),
    bodyShadow = Color(0xFF0E1D52),
    hingeColor = Color(0xFF1A3694),
    bezelOuter = Color(0xFF12151C),
    bezelInner = Color(0xFF090B0E),
    dpadBody = Color(0xFF1B1F27),
    dpadPressed = Color(0xFF0E1015),
    dishColor = Color(0xFF16328A),
    faceButtonPrimary = Color(0xFF1D222B),
    faceButtonSecondary = Color(0xFF1D222B),
    faceButtonLabel = Color(0xFF93C5FD),
    utilityButton = Color(0xFF252D3D),
    shoulderButton = Color(0xFF142B73),
    silkscreenText = Color(0xFF93C5FD),
  )

val SmokeBlackShell =
  ShellPalette(
    id = "smoke_black",
    displayName = "Smoke Trans",
    bodyTop = Color(0xFF2A2E37),
    bodyBottom = Color(0xFF1B1E24),
    bodyHighlight = Color(0xFF424854),
    bodyShadow = Color(0xFF0F1115),
    hingeColor = Color(0xFF23262E),
    bezelOuter = Color(0xFF111317),
    bezelInner = Color(0xFF07080A),
    dpadBody = Color(0xFF16181D),
    dpadPressed = Color(0xFF0B0C0E),
    dishColor = Color(0xFF21242C),
    faceButtonPrimary = Color(0xFF191B21),
    faceButtonSecondary = Color(0xFF191B21),
    faceButtonLabel = Color(0xFF38BDF8),
    utilityButton = Color(0xFF2A2E38),
    shoulderButton = Color(0xFF1E222A),
    silkscreenText = Color(0xFF7A8599),
    isTranslucent = true,
  )

val GlacierClearShell =
  ShellPalette(
    id = "glacier",
    displayName = "Glacier Clear",
    bodyTop = Color(0xFFCFE4F2),
    bodyBottom = Color(0xFFACC9DC),
    bodyHighlight = Color(0xFFEAF5FC),
    bodyShadow = Color(0xFF6B8DA6),
    hingeColor = Color(0xFF9EC0D6),
    bezelOuter = Color(0xFF1A222B),
    bezelInner = Color(0xFF0B0F14),
    dpadBody = Color(0xFF28313B),
    dpadPressed = Color(0xFF161B21),
    dishColor = Color(0xFFBAD5E7),
    faceButtonPrimary = Color(0xFF2D3642),
    faceButtonSecondary = Color(0xFF2D3642),
    faceButtonLabel = Color(0xFFE0F2FE),
    utilityButton = Color(0xFF445261),
    shoulderButton = Color(0xFF8DB0C7),
    silkscreenText = Color(0xFF395266),
    isTranslucent = true,
  )
