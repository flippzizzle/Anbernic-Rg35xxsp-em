package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.engine.BuiltInApps
import com.example.engine.ShellScreenState
import com.example.engine.WebBridgeHtmlInjector
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import com.example.model.DisplayFilter
import com.example.model.LogLevel
import com.example.model.SpButton
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SilkscreenFontFamily
import com.example.viewmodel.ButtonDispatchEvent
import com.example.viewmodel.Chip8FrameSnapshot
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.flow.SharedFlow

@Composable
fun VirtualScreenHost(
  activeApp: AnbernicAppEntry?,
  appLaunchNonce: Int,
  isBooting: Boolean,
  lidClosed: Boolean,
  displayFilter: DisplayFilter,
  showFpsHud: Boolean,
  volumeLevel: Int,
  pressedButtons: Set<SpButton>,
  chip8Frame: Chip8FrameSnapshot,
  runtimeBitmap: Bitmap?,
  runtimeFrameTick: Long,
  shellState: ShellScreenState,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onLog: (LogLevel, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .aspectRatio(4f / 3f)
        .clip(RoundedCornerShape(6.dp))
        .background(Color(0xFF05070B)),
  ) {
    if (activeApp != null) {
      when (activeApp.type) {
        AnbernicAppType.WEB_BUNDLE -> {
          WebBundleScreen(
            app = activeApp,
            launchNonce = appLaunchNonce,
            buttonEvents = buttonEvents,
            onLog = onLog,
            modifier = Modifier.fillMaxSize(),
          )
        }
        AnbernicAppType.LOVE2D_LUA, AnbernicAppType.PYTHON_PYGAME -> {
          BitmapRuntimeScreen(
            bitmap = runtimeBitmap,
            frameTick = runtimeFrameTick,
            modifier = Modifier.fillMaxSize(),
          )
        }
        AnbernicAppType.SHELL_SCRIPT -> {
          ShellScriptScreen(
            app = activeApp,
            shellState = shellState,
            modifier = Modifier.fillMaxSize(),
          )
        }
        AnbernicAppType.CHIP8_ROM -> {
          Chip8Screen(
            frame = chip8Frame,
            dmgTint = displayFilter == DisplayFilter.DMG_GREEN,
            modifier = Modifier.fillMaxSize(),
          )
        }
        AnbernicAppType.ANBERNIC_PACKAGE -> {
          AnbernicPackageSimScreen(
            app = activeApp,
            pressedButtons = pressedButtons,
            buttonEvents = buttonEvents,
            onLog = onLog,
            modifier = Modifier.fillMaxSize(),
          )
        }
      }
    } else {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
          text = "NO CARTRIDGE LOADED",
          fontFamily = SilkscreenFontFamily,
          color = Color(0xFF64748B),
          fontSize = 13.sp,
        )
      }
    }

    DisplayFilterOverlay(filter = displayFilter, modifier = Modifier.fillMaxSize())

    if (showFpsHud && !isBooting && !lidClosed) {
      Row(
        modifier =
          Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "640x480",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = AccentCyan,
        )
        Text(
          text = "VOL $volumeLevel%",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = Color(0xFFCBD5E1),
        )
      }
    }

    AnimatedVisibility(
      visible = isBooting,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.fillMaxSize(),
    ) {
      Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF06080E)),
        contentAlignment = Alignment.Center,
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text(
            text = "SP-OS // RG35XXSP",
            fontFamily = SilkscreenFontFamily,
            fontSize = 15.sp,
            color = AccentCyan,
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "BOOTING ${activeApp?.name?.uppercase() ?: "APP"}...",
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = Color(0xFF94A3B8),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    if (lidClosed) {
      Box(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "SLEEP MODE",
          fontFamily = SilkscreenFontFamily,
          fontSize = 11.sp,
          color = Color(0xFF334155),
        )
      }
    }
  }
}

@Composable
private fun BitmapRuntimeScreen(
  bitmap: Bitmap?,
  frameTick: Long,
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier.background(Color.Black), contentAlignment = Alignment.Center) {
    if (bitmap != null) {
      val img = remember(bitmap, frameTick) {
        runCatching {
          synchronized(bitmap) {
            if (!bitmap.isRecycled) bitmap.copy(Bitmap.Config.ARGB_8888, false)?.asImageBitmap() else null
          }
        }.getOrNull()
      }
      if (img != null) {
        Image(
          bitmap = img,
          contentDescription = "640x480 runtime display",
          contentScale = ContentScale.FillBounds,
          filterQuality = FilterQuality.None,
          modifier = Modifier.fillMaxSize(),
        )
      }
    } else {
      Text(
        text = "STARTING RUNTIME...",
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 11.sp,
        color = AccentCyan,
      )
    }
  }
}

@Composable
private fun ShellScriptScreen(
  app: AnbernicAppEntry,
  shellState: ShellScreenState,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()
  Column(
    modifier =
      modifier
        .background(Color(0xFF060A12))
        .padding(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(end = 112.dp),
      horizontalArrangement = Arrangement.Start,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "SH // ${app.entryFile}",
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 10.sp,
        color = AccentEmerald,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Spacer(modifier = Modifier.height(6.dp))

    if (shellState.menuOptions.isNotEmpty()) {
      Column(
        modifier =
          Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF0E1729))
            .border(1.5.dp, AccentCyan, RoundedCornerShape(6.dp))
            .padding(10.dp),
      ) {
        Text(
          text = shellState.menuTitle ?: "SELECT OPTION",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 12.sp,
          fontWeight = FontWeight.Bold,
          color = AccentCyan,
        )
        Spacer(modifier = Modifier.height(8.dp))
        shellState.menuOptions.forEachIndexed { idx, (key, label) ->
          val sel = idx == shellState.selectedMenuIndex
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .background(if (sel) AccentCyan.copy(alpha = 0.25f) else Color.Transparent)
                .padding(horizontal = 6.dp, vertical = 4.dp),
          ) {
            Text(
              text = if (sel) "▶ [$key] $label" else "  [$key] $label",
              fontFamily = JetBrainsMonoFontFamily,
              fontSize = 11.sp,
              color = if (sel) Color.White else Color(0xFFCBD5E1),
            )
          }
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
          text = "[UP/DN] Move  [A] Confirm  [B] Cancel",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = AccentAmber,
        )
      }
    } else {
      Column(
        modifier =
          Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(scrollState),
      ) {
        shellState.lines.forEach { line ->
          Text(
            text = line,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 11.sp,
            color = Color(0xFFE2E8F0),
            lineHeight = 15.sp,
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Press [A] or [START] to re-run script",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = Color(0xFF64748B),
        )
        Text(
          text = if (shellState.isRunning) "RUNNING" else "EXIT ${shellState.exitCode ?: 0}",
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 9.sp,
          color = if (shellState.isRunning) AccentCyan else AccentAmber,
        )
      }
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebBundleScreen(
  app: AnbernicAppEntry,
  launchNonce: Int,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onLog: (LogLevel, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var webViewRef by remember { mutableStateOf<WebView?>(null) }

  LaunchedEffect(webViewRef, buttonEvents) {
    val wv = webViewRef ?: return@LaunchedEffect
    buttonEvents.collect { ev ->
      val b = ev.button
      val js =
        "if(window.__spDispatchButton){window.__spDispatchButton('${b.name}',${ev.isDown},'${b.webKey}','${b.webCode}',${b.webKeyCode},${b.gamepadIndex});}"
      wv.evaluateJavascript(js, null)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      webViewRef?.apply {
        stopLoading()
        removeJavascriptInterface("AndroidLogBridge")
        destroy()
      }
      webViewRef = null
    }
  }

  AndroidView(
    modifier = modifier,
    factory = { ctx ->
      WebView(ctx).apply {
        setBackgroundColor(AndroidColor.BLACK)
        settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          mediaPlaybackRequiresUserGesture = false
          useWideViewPort = true
          loadWithOverviewMode = true
          cacheMode = WebSettings.LOAD_NO_CACHE
          allowFileAccess = false
          allowContentAccess = false
        }
        addJavascriptInterface(
          object {
            @JavascriptInterface
            fun log(level: String, message: String) {
              val parsed =
                when (level.uppercase()) {
                  "WARN" -> LogLevel.WARN
                  "ERROR" -> LogLevel.ERROR
                  else -> LogLevel.INFO
                }
              post { onLog(parsed, message) }
            }
          },
          "AndroidLogBridge",
        )
        webViewClient =
          object : WebViewClient() {
            override fun shouldInterceptRequest(
              view: WebView?,
              request: WebResourceRequest?,
            ): WebResourceResponse? {
              val url = request?.url?.toString() ?: return null
              if (!url.startsWith(WebBridgeHtmlInjector.VIRTUAL_ORIGIN)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
              }
              val relPath =
                url.removePrefix(WebBridgeHtmlInjector.VIRTUAL_ORIGIN)
                  .substringBefore('?')
                  .substringBefore('#')
                  .ifBlank { app.entryFile }

              if (app.isBuiltIn) {
                val html = BuiltInApps.getBuiltInHtml(app.id) ?: return null
                val injected = WebBridgeHtmlInjector.injectIntoHtml(html)
                return WebResourceResponse(
                  "text/html",
                  "utf-8",
                  ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8)),
                )
              }

              val rootDir = File(app.localDirPath)
              val entryDir = File(rootDir, app.entryFile).parentFile ?: rootDir
              val candidateRoot = File(rootDir, relPath)
              val candidateEntryDir = File(entryDir, relPath)
              val targetFile =
                when {
                  candidateRoot.canonicalPath.startsWith(rootDir.canonicalPath) && candidateRoot.exists() && candidateRoot.isFile -> candidateRoot
                  candidateEntryDir.canonicalPath.startsWith(rootDir.canonicalPath) && candidateEntryDir.exists() && candidateEntryDir.isFile -> candidateEntryDir
                  else -> null
                }
                  ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

              val mime = guessMimeType(targetFile.name)
              return if (mime == "text/html") {
                val injected = WebBridgeHtmlInjector.injectIntoHtml(targetFile.readText())
                WebResourceResponse(
                  "text/html",
                  "utf-8",
                  ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8)),
                )
              } else {
                WebResourceResponse(mime, "utf-8", FileInputStream(targetFile))
              }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
              super.onPageFinished(view, url)
              view?.evaluateJavascript(WebBridgeHtmlInjector.bridgeScript, null)
            }
          }
        webViewRef = this
      }
    },
    update = { wv ->
      val targetUrl = WebBridgeHtmlInjector.VIRTUAL_ORIGIN + app.entryFile
      val tagKey = "${app.id}#$launchNonce"
      if (wv.tag != tagKey) {
        wv.tag = tagKey
        if (URLUtil.isHttpsUrl(targetUrl)) {
          wv.loadUrl(targetUrl)
        }
      }
    },
  )
}

@Composable
private fun Chip8Screen(
  frame: Chip8FrameSnapshot,
  dmgTint: Boolean,
  modifier: Modifier = Modifier,
) {
  val bgColor = if (dmgTint) Color(0xFF1A2816) else Color(0xFF070C14)
  val fgColor = if (dmgTint) Color(0xFF9BBC0F) else Color(0xFF38BDF8)

  Box(modifier = modifier.background(bgColor)) {
    Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
      val cols = frame.width.coerceAtLeast(1)
      val rows = frame.height.coerceAtLeast(1)
      val cellW = size.width / cols
      val cellH = size.height / rows
      for (y in 0 until rows) {
        for (x in 0 until cols) {
          val idx = y * cols + x
          if (idx < frame.pixels.size && frame.pixels[idx]) {
            drawRect(
              color = fgColor,
              topLeft = Offset(x * cellW, y * cellH),
              size = Size(cellW + 0.5f, cellH + 0.5f),
            )
          }
        }
      }
    }
    Text(
      text = "CHIP-8 ${frame.width}x${frame.height}  CYC:${frame.cycles}",
      fontFamily = JetBrainsMonoFontFamily,
      fontSize = 9.sp,
      color = fgColor.copy(alpha = 0.7f),
      modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
    )
  }
}

@Composable
private fun AnbernicPackageSimScreen(
  app: AnbernicAppEntry,
  pressedButtons: Set<SpButton>,
  buttonEvents: SharedFlow<ButtonDispatchEvent>,
  onLog: (LogLevel, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var activeTab by remember(app.id) { mutableIntStateOf(0) }
  val tabs = listOf("SUMMARY", "LAUNCH.SH", "FILES", "GPTOKEYB")
  val scrollState = rememberScrollState()

  LaunchedEffect(buttonEvents, app.id) {
    buttonEvents.collect { ev ->
      if (!ev.isDown) return@collect
      when (ev.button) {
        SpButton.L1, SpButton.LEFT -> activeTab = (activeTab - 1 + tabs.size) % tabs.size
        SpButton.R1, SpButton.RIGHT -> activeTab = (activeTab + 1) % tabs.size
        SpButton.DOWN -> scrollState.animateScrollTo(scrollState.value + 90)
        SpButton.UP -> scrollState.animateScrollTo((scrollState.value - 90).coerceAtLeast(0))
        SpButton.A ->
          onLog(
            LogLevel.INFO,
            "Simulating ${app.entryFile.ifBlank { app.sourceFileName }} on RG35XXSP (/mnt/mmc/Roms/APPS/)",
          )
        else -> Unit
      }
    }
  }

  Column(
    modifier =
      modifier
        .background(Color(0xFF0B111C))
        .padding(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(end = 112.dp),
      horizontalArrangement = Arrangement.Start,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = app.name.uppercase(),
        fontFamily = SilkscreenFontFamily,
        fontSize = 12.sp,
        color = AccentCyan,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
    }

    Spacer(modifier = Modifier.height(6.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      tabs.forEachIndexed { idx, label ->
        val selected = idx == activeTab
        Box(
          modifier =
            Modifier
              .clip(RoundedCornerShape(4.dp))
              .background(if (selected) AccentCyan.copy(alpha = 0.22f) else Color(0xFF151E2E))
              .border(
                width = 1.dp,
                color = if (selected) AccentCyan else Color(0xFF28354A),
                shape = RoundedCornerShape(4.dp),
              )
              .padding(horizontal = 6.dp, vertical = 3.dp),
        ) {
          Text(
            text = label,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) AccentCyan else Color(0xFF94A3B8),
          )
        }
      }
      Spacer(modifier = Modifier.weight(1f))
      Text(
        text = "[L1/R1] TAB",
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 9.sp,
        color = Color(0xFF94A3B8),
        modifier = Modifier.align(Alignment.CenterVertically),
      )
    }

    Spacer(modifier = Modifier.height(8.dp))

    Column(
      modifier =
        Modifier
          .weight(1f)
          .fillMaxWidth()
          .clip(RoundedCornerShape(4.dp))
          .background(Color(0xFF070A11))
          .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(4.dp))
          .padding(8.dp)
          .verticalScroll(scrollState),
    ) {
      when (activeTab) {
        0 -> {
          Text(
            text = "NATIVE / ELF PACKAGE DETECTED",
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = AccentAmber,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "Source: ${app.sourceFileName}\nEntry: ${app.entryFile.ifBlank { "N/A" }}\nDetected: ${app.detectedBindings.joinToString(", ")}\n\n${app.description}",
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = Color(0xFFE2E8F0),
            lineHeight = 14.sp,
          )
        }
        1 -> {
          Text(
            text = app.launchScript.ifBlank { "# No .sh script content found." },
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = Color(0xFFCBD5E1),
            lineHeight = 14.sp,
          )
        }
        2 -> {
          app.packageFiles.forEach { f ->
            Text(
              text = "├─ $f",
              fontFamily = JetBrainsMonoFontFamily,
              fontSize = 10.sp,
              color = Color(0xFFCBD5E1),
            )
          }
        }
        3 -> {
          Text(
            text = "LIVE RG35XXSP SDL / GPTOKEYB TESTER",
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = AccentCyan,
          )
          Spacer(modifier = Modifier.height(6.dp))
          val activeNames = pressedButtons.joinToString(" + ") { "${it.label} (${it.sdlName})" }
          Text(
            text = if (activeNames.isBlank()) "Press any hardware button to verify SDL mapping..." else activeNames,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = if (activeNames.isBlank()) Color(0xFF94A3B8) else AccentEmerald,
          )
        }
      }
    }
  }
}

@Composable
private fun DisplayFilterOverlay(filter: DisplayFilter, modifier: Modifier = Modifier) {
  if (filter == DisplayFilter.CRISP_IPS) return
  Canvas(modifier = modifier) {
    when (filter) {
      DisplayFilter.CRT_SCANLINES -> {
        var y = 0f
        while (y < size.height) {
          drawLine(
            color = Color.Black.copy(alpha = 0.24f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1.5f,
          )
          y += 4f
        }
      }
      DisplayFilter.LCD_GRID -> {
        var y = 0f
        while (y < size.height) {
          drawLine(
            color = Color.Black.copy(alpha = 0.14f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1f,
          )
          y += 3f
        }
        var x = 0f
        while (x < size.width) {
          drawLine(
            color = Color.Black.copy(alpha = 0.10f),
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = 1f,
          )
          x += 3f
        }
      }
      DisplayFilter.DMG_GREEN -> {
        drawRect(color = Color(0xFF8BAC0F).copy(alpha = 0.16f))
      }
      DisplayFilter.CRISP_IPS -> Unit
    }
  }
}

private fun guessMimeType(fileName: String): String {
  return when (fileName.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html"
    "js", "mjs" -> "application/javascript"
    "css" -> "text/css"
    "json" -> "application/json"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "svg" -> "image/svg+xml"
    "webp" -> "image/webp"
    "wav" -> "audio/wav"
    "mp3" -> "audio/mpeg"
    "ogg" -> "audio/ogg"
    "woff2" -> "font/woff2"
    "ttf" -> "font/ttf"
    else -> "application/octet-stream"
  }
}
