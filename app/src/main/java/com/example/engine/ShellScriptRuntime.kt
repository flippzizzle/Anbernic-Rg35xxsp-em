package com.example.engine

import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File

data class ShellScreenState(
  val lines: List<String> = emptyList(),
  val menuTitle: String? = null,
  val menuOptions: List<Pair<String, String>> = emptyList(),
  val selectedMenuIndex: Int = 0,
  val isRunning: Boolean = false,
  val exitCode: Int? = null,
)

/**
 * Sandboxed Anbernic Bash / MuOS / StockOS Shell Script Runner.
 * Executes echo, printf, clear, sleep, ls, cat, uname, variables, and dialog/whiptail TUI menus
 * inside the 640x480 virtual screen with live D-Pad + A/B interaction.
 */
class ShellScriptRuntime(
  private val appDir: File,
  private val scriptText: String,
  private val onLog: (LogLevel, String) -> Unit,
) {
  private val envVars =
    mutableMapOf(
      "HOME" to "/mnt/mmc",
      "PWD" to "/mnt/mmc/Roms/APPS",
      "USER" to "root",
      "DEVICE" to "RG35XXSP",
      "RES" to "640x480",
    )

  private val outputLines = mutableListOf<String>()
  private var pendingMenuVar: String? = null
  private var scriptLines: List<String> = emptyList()
  private var cursor = 0

  var state = ShellScreenState(isRunning = true)
    private set

  fun start(): ShellScreenState {
    outputLines.clear()
    scriptLines = scriptText.replace("\r\n", "\n").split('\n')
    cursor = 0
    pendingMenuVar = null
    stepUntilPauseOrDone()
    return state
  }

  fun handleButton(button: SpButton): ShellScreenState {
    if (state.menuOptions.isNotEmpty()) {
      when (button) {
        SpButton.UP -> {
          val nextIdx = (state.selectedMenuIndex - 1 + state.menuOptions.size) % state.menuOptions.size
          state = state.copy(selectedMenuIndex = nextIdx)
        }
        SpButton.DOWN -> {
          val nextIdx = (state.selectedMenuIndex + 1) % state.menuOptions.size
          state = state.copy(selectedMenuIndex = nextIdx)
        }
        SpButton.A, SpButton.START -> {
          val chosen = state.menuOptions[state.selectedMenuIndex].first
          pendingMenuVar?.let { envVars[it] = chosen }
          pendingMenuVar = null
          appendOut("> Selected: $chosen")
          state = state.copy(menuTitle = null, menuOptions = emptyList(), selectedMenuIndex = 0)
          stepUntilPauseOrDone()
        }
        SpButton.B -> {
          pendingMenuVar = null
          state = state.copy(menuTitle = null, menuOptions = emptyList(), selectedMenuIndex = 0, isRunning = false, exitCode = 1)
        }
        else -> Unit
      }
    } else if (button == SpButton.A || button == SpButton.START) {
      start()
    }
    return state
  }

  private fun stepUntilPauseOrDone() {
    while (cursor < scriptLines.size) {
      val raw = scriptLines[cursor++].trim()
      if (raw.isEmpty() || raw.startsWith("#")) continue

      // Check for dialog / whiptail menu
      if (raw.contains("dialog ") || raw.contains("whiptail ")) {
        val assignMatch = Regex("^([A-Za-z_][A-Za-z0-9_]*)=\\$\\((.*)\\)$").find(raw)
        val cmd = assignMatch?.groupValues?.getOrNull(2) ?: raw
        pendingMenuVar = assignMatch?.groupValues?.getOrNull(1)
        val menuParsed = parseMenuArgs(cmd)
        if (menuParsed != null) {
          state =
            ShellScreenState(
              lines = outputLines.toList(),
              menuTitle = menuParsed.first,
              menuOptions = menuParsed.second,
              selectedMenuIndex = 0,
              isRunning = true,
            )
          return
        }
      }

      executeSingleLine(raw)
    }

    val hints = AnbernicPackageParser.extractTargetPathsFromShell(scriptText)
      .filter { it.contains('/') || it.endsWith(".py", true) || it.endsWith(".lua", true) }
    if (hints.isNotEmpty() && outputLines.none { it.contains("Detected Anbernic launcher") }) {
      val expected = hints.first()
      val existsInAppDir = File(appDir, expected).exists()
      if (!existsInAppDir) {
        appendOut("")
        appendOut("Launcher expects: $expected")
        appendOut("Install the project folder via [Apps -> SD Folder]")
        appendOut("or load a .zip containing $expected.")
      }
    }

    state =
      ShellScreenState(
        lines = outputLines.toList(),
        isRunning = false,
        exitCode = 0,
      )
  }

  private fun executeSingleLine(raw: String) {
    val line = raw.removePrefix("export ").trim()

    // Skip raw bash control-flow syntax lines gracefully
    if (line.startsWith("if ") || line == "then" || line == "fi" || line == "else" ||
      line.startsWith("elif ") || line.startsWith("for ") || line == "do" || line == "done" ||
      line.startsWith("while ") || line.startsWith("case ") || line == "esac"
    ) {
      return
    }

    // Variable assignment VAR=value
    val assign = Regex("^([A-Za-z_][A-Za-z0-9_]*)=(.*)$").matchEntire(line)
    if (assign != null && !line.startsWith("echo ")) {
      val k = assign.groupValues[1]
      val v = expandVars(unquote(assign.groupValues[2].trim()))
      envVars[k] = v
      return
    }

    val expanded = expandVars(line)
    when {
      expanded == "clear" -> outputLines.clear()
      expanded.startsWith("echo ") -> {
        val msg = unquote(expanded.removePrefix("echo ").removePrefix("-e ").trim())
        appendOut(msg)
      }
      expanded.startsWith("printf ") -> {
        val msg = unquote(expanded.removePrefix("printf ").trim()).replace("\\n", "")
        appendOut(msg)
      }
      expanded == "pwd" -> appendOut(envVars["PWD"] ?: "/mnt/mmc/Roms/APPS")
      expanded == "whoami" -> appendOut("root")
      expanded.startsWith("uname") -> appendOut("Linux rg35xxsp 4.9.170 aarch64 GNU/Linux")
      expanded == "ls" || expanded.startsWith("ls ") -> {
        val files = appDir.listFiles()?.joinToString("  ") { it.name } ?: "(empty)"
        appendOut(files)
      }
      expanded.startsWith("cat ") -> {
        val target = expanded.removePrefix("cat ").trim()
        val f = File(appDir, target)
        if (f.canonicalPath.startsWith(appDir.canonicalPath) && f.exists() && f.isFile) {
          f.readLines().take(12).forEach { appendOut(it) }
        } else {
          appendOut("cat: $target: No such file")
        }
      }
      expanded.startsWith("sleep ") -> appendOut("[sleep ${expanded.removePrefix("sleep ").trim()}s]")
      expanded.startsWith("exit") -> {
        cursor = scriptLines.size
        appendOut("[script exited]")
      }
      else -> appendOut("$ $expanded")
    }
  }

  private fun parseMenuArgs(cmd: String): Pair<String, List<Pair<String, String>>>? {
    val tokens = Regex("\"([^\"]*)\"|'([^']*)'|(\\S+)").findAll(cmd).map {
      it.groupValues[1].ifEmpty { it.groupValues[2].ifEmpty { it.groupValues[3] } }
    }.toList()
    val menuIdx = tokens.indexOf("--menu")
    if (menuIdx < 0 || menuIdx + 4 >= tokens.size) return null
    val title = tokens[menuIdx + 1]
    val items = mutableListOf<Pair<String, String>>()
    var i = menuIdx + 5
    while (i + 1 < tokens.size) {
      items.add(tokens[i] to tokens[i + 1])
      i += 2
    }
    if (items.isEmpty()) return null
    return title to items
  }

  private fun appendOut(msg: String) {
    outputLines.add(msg)
    if (outputLines.size > 80) outputLines.removeAt(0)
    onLog(LogLevel.INFO, msg)
  }

  private fun expandVars(s: String): String {
    var out = s
    envVars.forEach { (k, v) ->
      out = out.replace("\${$k}", v).replace("$$k", v)
    }
    return out
  }

  private fun unquote(s: String): String {
    if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
      return s.substring(1, s.length - 1)
    }
    return s
  }
}
