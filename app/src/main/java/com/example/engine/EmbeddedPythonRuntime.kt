package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File

/**
 * Real embedded CPython 3.11 runtime powered by Chaquopy.
 * Executes complete, unmodified imported Python games using genuine CPython bytecode,
 * standard library, and ctypes, while routing display/font/input calls through [SpDisplayBackend].
 */
class EmbeddedPythonRuntime(
  private val context: Context,
  private val appDir: File,
  private val entryFile: String,
  private val onLog: (LogLevel, String) -> Unit,
  private val onFramePresented: (Bitmap) -> Unit = {},
) {
  companion object {
    private val initLock = Any()

    fun ensurePythonStarted(context: Context): Python {
      synchronized(initLock) {
        if (!Python.isStarted()) {
          Python.start(AndroidPlatform(context.applicationContext))
        }
        return Python.getInstance()
      }
    }
  }

  val backend = SpDisplayBackend(onLog = onLog, onFramePresented = onFramePresented)

  @Volatile var isRunning: Boolean = false
    private set

  @Volatile var errorMessage: String? = null
    private set

  @Volatile var fullTraceback: String? = null
    private set

  fun getDisplayBitmap(): Bitmap = backend.getDisplayBitmap()

  fun onButtonEvent(button: SpButton, isDown: Boolean) {
    backend.onButtonEvent(button, isDown)
  }

  fun stop() {
    backend.requestStop()
  }

  fun runBlocking() {
    isRunning = true
    errorMessage = null
    fullTraceback = null

    try {
      val py = ensurePythonStarted(context)
      val runner = py.getModule("sp_runner")
      val entryPath = resolveEntryFile(appDir, entryFile)
      if (!entryPath.exists()) {
        val msg = "Entry script not found: ${entryPath.absolutePath}"
        errorMessage = msg
        fullTraceback = msg
        onLog(LogLevel.ERROR, msg)
        backend.renderDiagnosticError("ENTRY SCRIPT MISSING", msg)
        return
      }

      onLog(
        LogLevel.INFO,
        "CPython ${py.getModule("sys").get("version")?.toString()?.substringBefore(" ") ?: "3.11"} running: ${entryPath.name}",
      )

      val result = runner.callAttr(
        "run_game",
        appDir.absolutePath,
        entryPath.absolutePath,
        backend,
      )

      val status = result?.callAttr("get", "status")?.toString() ?: "ok"
      if (status == "error") {
        val summary = result?.callAttr("get", "summary")?.toString() ?: "Python runtime error"
        val tb = result?.callAttr("get", "traceback")?.toString() ?: summary
        errorMessage = summary
        fullTraceback = tb
        onLog(LogLevel.ERROR, "Python error: $summary\n$tb")
        backend.renderDiagnosticError("CPYTHON ERROR", tb)
      }
    } catch (e: PyException) {
      val tb = e.message ?: "Chaquopy PyException"
      errorMessage = tb.lineSequence().lastOrNull { it.isNotBlank() } ?: tb
      fullTraceback = tb
      onLog(LogLevel.ERROR, "CPython exception:\n$tb")
      backend.renderDiagnosticError("CPYTHON EXCEPTION", tb)
    } catch (t: Throwable) {
      val msg = "${t::class.simpleName}: ${t.message ?: "Runtime failure"}"
      errorMessage = msg
      fullTraceback = t.stackTraceToString()
      onLog(LogLevel.ERROR, "Embedded runtime failure:\n$fullTraceback")
      backend.renderDiagnosticError("RUNTIME FAILURE", fullTraceback ?: msg)
    } finally {
      isRunning = false
    }
  }

  private fun resolveEntryFile(root: File, rel: String): File {
    val clean = rel.replace('\\', '/').trimStart('/')
    val direct = File(root, clean)
    if (direct.exists()) return direct
    val nested = root.walkTopDown().maxDepth(4).firstOrNull {
      it.isFile && it.name.equals(File(clean).name, ignoreCase = true)
    }
    return nested ?: direct
  }
}
