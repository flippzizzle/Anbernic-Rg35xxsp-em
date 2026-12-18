package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin Python 3 + Pygame 640x480 Runtime.
 * Executes Python / Pygame Anbernic scripts without native .so binaries.
 */
class PygameMiniRuntime(
  private val appDir: File,
  private val entryFile: String,
  private val onLog: (LogLevel, String) -> Unit,
) {
  companion object {
    const val SCREEN_W = 640
    const val SCREEN_H = 480

    private const val PY_QUIT = 256
    private const val PY_KEYDOWN = 768
    private const val PY_KEYUP = 769
    private const val PY_JOYBUTTONDOWN = 1539
    private const val PY_JOYBUTTONUP = 1540
  }

  private val frontBitmap = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
  private var displaySurface: PySurface = PySurface(SCREEN_W, SCREEN_H)
  private val terminalLines = mutableListOf<String>()
  private var hasDisplayInit = false

  @Volatile var isRunning: Boolean = false
    private set

  @Volatile var errorMessage: String? = null
    private set

  private val startMs = System.currentTimeMillis()
  private val eventQueue = ConcurrentLinkedQueue<PyObject>()
  private val pressedKeyCodes = mutableSetOf<Int>()

  fun getDisplayBitmap(): Bitmap = frontBitmap

  fun stop() {
    isRunning = false
  }

  fun onButtonEvent(button: SpButton, isDown: Boolean) {
    val code = spButtonToPyKeyCode(button)
    synchronized(pressedKeyCodes) {
      if (isDown) pressedKeyCodes.add(code) else pressedKeyCodes.remove(code)
    }
    val evObj =
      PyObject(
        "Event",
        mutableMapOf(
          "type" to (if (isDown) PY_KEYDOWN else PY_KEYUP),
          "key" to code,
          "button" to button.gamepadIndex,
          "name" to button.label,
        ),
      )
    eventQueue.add(evObj)
  }

  /** Runs blocking in a background coroutine/thread until stopped or script exits. */
  fun runBlocking() {
    isRunning = true
    errorMessage = null
    terminalLines.clear()
    hasDisplayInit = false

    try {
      val file = resolveSafeFile(entryFile) ?: error("Python file not found: $entryFile")
      val source = file.readText()
      val stmts = PyParser(PyLexer(source).tokenize()).parseModule()
      val env = PyEnv(parent = null)
      installBuiltins(env, file.parentFile ?: appDir)
      execBlock(stmts, env)
      if (!hasDisplayInit) {
        renderTerminalBitmap()
      }
    } catch (_: StopSignal) {
      // Normal exit via sys.exit() or pygame.quit()
    } catch (t: Throwable) {
      errorMessage = t.message ?: t.toString()
      onLog(LogLevel.ERROR, "Python error: $errorMessage")
      renderErrorBitmap(errorMessage!!)
    } finally {
      isRunning = false
    }
  }

  private fun copySurfaceToFront(surface: PySurface) {
    synchronized(frontBitmap) {
      val c = Canvas(frontBitmap)
      c.drawColor(Color.BLACK)
      c.drawBitmap(surface.bitmap, 0f, 0f, null)
    }
  }

  private fun renderTerminalBitmap() {
    val bmp = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    c.drawColor(Color.rgb(9, 13, 22))
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      typeface = Typeface.MONOSPACE
      textSize = 15f
      color = Color.rgb(56, 189, 248)
    }
    c.drawText("PYTHON STDOUT (640x480)", 16f, 28f, p)
    p.textSize = 13f
    p.color = Color.rgb(226, 232, 240)
    synchronized(terminalLines) {
      terminalLines.takeLast(22).forEachIndexed { i, line ->
        c.drawText(line, 16f, 54f + i * 18f, p)
      }
    }
    synchronized(frontBitmap) {
      Canvas(frontBitmap).drawBitmap(bmp, 0f, 0f, null)
    }
    bmp.recycle()
  }

  private fun renderErrorBitmap(msg: String) {
    val bmp = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    c.drawColor(Color.rgb(42, 14, 24))
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      typeface = Typeface.MONOSPACE
      textSize = 17f
      color = Color.rgb(244, 63, 94)
    }
    c.drawText("PYTHON / PYGAME ERROR", 20f, 40f, p)
    p.textSize = 13f
    p.color = Color.rgb(248, 250, 252)
    msg.chunked(66).take(16).forEachIndexed { idx, chunk ->
      c.drawText(chunk, 20f, 74f + idx * 18f, p)
    }
    synchronized(frontBitmap) {
      Canvas(frontBitmap).drawBitmap(bmp, 0f, 0f, null)
    }
    bmp.recycle()
  }

  // ==================== RUNTIME TYPES & BUILTINS ====================

  private class StopSignal : RuntimeException()
  private class ReturnSignal(val value: Any?) : RuntimeException()
  private class BreakSignal : RuntimeException()
  private class ContinueSignal : RuntimeException()

  private class PyEnv(val parent: PyEnv?) {
    val vars = mutableMapOf<String, Any?>()
    fun get(name: String): Any? {
      if (vars.containsKey(name)) return vars[name]
      return parent?.get(name)
    }
    fun has(name: String): Boolean = vars.containsKey(name) || (parent?.has(name) == true)
    fun setLocal(name: String, value: Any?) { vars[name] = value }
    fun assign(name: String, value: Any?) {
      if (vars.containsKey(name) || parent == null || !parent.has(name)) {
        vars[name] = value
      } else {
        parent.assign(name, value)
      }
    }
  }

  private fun interface PyCallable {
    fun call(args: List<Any?>, kwargs: Map<String, Any?>): Any?
  }

  private class PyObject(val typeName: String, val fields: MutableMap<String, Any?> = mutableMapOf())

  private class PySurface(val width: Int, val height: Int) {
    val bitmap: Bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas: Canvas = Canvas(bitmap)
    var alpha: Int = 255
  }

  private class PyRect(var x: Float, var y: Float, var w: Float, var h: Float)

  private fun installBuiltins(env: PyEnv, dirRoot: File) {
    env.setLocal("True", true)
    env.setLocal("False", false)
    env.setLocal("None", null)
    env.setLocal("__name__", "__main__")

    env.setLocal("print", PyCallable { args, _ ->
      val line = args.joinToString(" ") { pyStr(it) }
      synchronized(terminalLines) {
        terminalLines.add(line)
        if (terminalLines.size > 40) terminalLines.removeAt(0)
      }
      onLog(LogLevel.INFO, line)
      if (!hasDisplayInit) renderTerminalBitmap()
      null
    })
    env.setLocal("len", PyCallable { args, _ ->
      when (val v = args.firstOrNull()) {
        is List<*> -> v.size
        is Map<*, *> -> v.size
        is String -> v.length
        else -> 0
      }
    })
    env.setLocal("range", PyCallable { args, _ ->
      val start: Int
      val stop: Int
      val step: Int
      when (args.size) {
        1 -> { start = 0; stop = toInt(args[0]); step = 1 }
        2 -> { start = toInt(args[0]); stop = toInt(args[1]); step = 1 }
        else -> { start = toInt(args[0]); stop = toInt(args[1]); step = toInt(args[2]).takeIf { it != 0 } ?: 1 }
      }
      val list = mutableListOf<Any?>()
      var i = start
      if (step > 0) while (i < stop) { list.add(i); i += step }
      else while (i > stop) { list.add(i); i += step }
      list
    })
    env.setLocal("int", PyCallable { args, _ ->
      when (val v = args.firstOrNull()) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is String -> v.trim().toDoubleOrNull()?.toInt() ?: 0
        else -> 0
      }
    })
    env.setLocal("float", PyCallable { args, _ -> toDouble(args.firstOrNull()) })
    env.setLocal("str", PyCallable { args, _ -> pyStr(args.firstOrNull()) })
    env.setLocal("bool", PyCallable { args, _ -> isTruthy(args.firstOrNull()) })
    env.setLocal("abs", PyCallable { args, _ ->
      val v = args.firstOrNull()
      if (v is Int) abs(v) else abs(toDouble(v))
    })
    env.setLocal("min", PyCallable { args, _ ->
      val items = if (args.size == 1 && args[0] is List<*>) (args[0] as List<*>) else args
      items.minByOrNull { toDouble(it) }
    })
    env.setLocal("max", PyCallable { args, _ ->
      val items = if (args.size == 1 && args[0] is List<*>) (args[0] as List<*>) else args
      items.maxByOrNull { toDouble(it) }
    })
    env.setLocal("round", PyCallable { args, _ -> kotlin.math.round(toDouble(args.firstOrNull())).toInt() })
    env.setLocal("enumerate", PyCallable { args, _ ->
      val list = (args.firstOrNull() as? List<*>) ?: emptyList<Any?>()
      list.mapIndexed { idx, v -> mutableListOf<Any?>(idx, v) }.toMutableList()
    })
    env.setLocal("list", PyCallable { args, _ ->
      (args.firstOrNull() as? List<*>)?.toMutableList() ?: mutableListOf<Any?>()
    })
    env.setLocal("dict", PyCallable { _, _ -> mutableMapOf<Any?, Any?>() })

    // Modules cache
    val modules = mutableMapOf<String, PyObject>()
    modules["math"] = buildMathModule()
    modules["random"] = buildRandomModule()
    modules["time"] = buildTimeModule()
    modules["sys"] = buildSysModule()
    modules["os"] = buildOsModule(dirRoot)
    modules["pygame"] = buildPygameModule(dirRoot)
    env.setLocal("__modules__", modules)
    env.setLocal("__dirRoot__", dirRoot)
  }

  private fun buildMathModule() = PyObject("module", mutableMapOf(
    "pi" to Math.PI,
    "sin" to PyCallable { a, _ -> sin(toDouble(a[0])) },
    "cos" to PyCallable { a, _ -> cos(toDouble(a[0])) },
    "sqrt" to PyCallable { a, _ -> sqrt(toDouble(a[0])) },
    "floor" to PyCallable { a, _ -> floor(toDouble(a[0])).toInt() },
    "pow" to PyCallable { a, _ -> toDouble(a[0]).pow(toDouble(a[1])) },
  ))

  private fun buildRandomModule() = PyObject("module", mutableMapOf(
    "randint" to PyCallable { a, _ ->
      val lo = toInt(a[0]); val hi = toInt(a[1]).coerceAtLeast(lo)
      Random.nextInt(lo, hi + 1)
    },
    "random" to PyCallable { _, _ -> Random.nextDouble() },
    "choice" to PyCallable { a, _ ->
      val list = a[0] as? List<*>
      if (list.isNullOrEmpty()) null else list[Random.nextInt(list.size)]
    },
  ))

  private fun buildTimeModule() = PyObject("module", mutableMapOf(
    "time" to PyCallable { _, _ -> System.currentTimeMillis() / 1000.0 },
    "sleep" to PyCallable { a, _ ->
      val ms = (toDouble(a[0]) * 1000.0).toLong().coerceIn(0L, 5000L)
      if (ms > 0 && isRunning) Thread.sleep(ms)
      null
    },
  ))

  private fun buildSysModule() = PyObject("module", mutableMapOf(
    "exit" to PyCallable { _, _ -> throw StopSignal() },
    "argv" to mutableListOf<Any?>("main.py"),
  ))

  private fun buildOsModule(dirRoot: File): PyObject {
    val pathObj = PyObject("module", mutableMapOf(
      "join" to PyCallable { a, _ -> a.joinToString("/") { pyStr(it).trimEnd('/') } },
      "exists" to PyCallable { a, _ -> resolveSafeFile(pyStr(a[0]), dirRoot)?.exists() == true },
      "dirname" to PyCallable { a, _ -> File(pyStr(a[0])).parent ?: "" },
    ))
    return PyObject("module", mutableMapOf("path" to pathObj))
  }

  private fun buildPygameModule(dirRoot: File): PyObject {
    val displayMod = PyObject("module", mutableMapOf(
      "set_mode" to PyCallable { args, _ ->
        val sz = args.firstOrNull() as? List<*>
        val w = if (sz != null && sz.size >= 2) toInt(sz[0]).coerceIn(64, 1280) else SCREEN_W
        val h = if (sz != null && sz.size >= 2) toInt(sz[1]).coerceIn(64, 960) else SCREEN_H
        displaySurface = PySurface(w, h)
        hasDisplayInit = true
        copySurfaceToFront(displaySurface)
        displaySurface
      },
      "set_caption" to PyCallable { _, _ -> null },
      "flip" to PyCallable { _, _ ->
        copySurfaceToFront(displaySurface)
        if (!isRunning) throw StopSignal()
        null
      },
      "update" to PyCallable { _, _ ->
        copySurfaceToFront(displaySurface)
        if (!isRunning) throw StopSignal()
        null
      },
    ))

    val timeMod = PyObject("module", mutableMapOf(
      "get_ticks" to PyCallable { _, _ -> (System.currentTimeMillis() - startMs).toInt() },
      "wait" to PyCallable { a, _ ->
        Thread.sleep(toInt(a.firstOrNull()).toLong().coerceIn(0L, 2000L))
        null
      },
      "Clock" to PyCallable { _, _ ->
        var lastTick = System.currentTimeMillis()
        PyObject("Clock", mutableMapOf(
          "tick" to PyCallable { a, _ ->
            if (!isRunning) throw StopSignal()
            val fps = toInt(a.firstOrNull()).coerceIn(1, 120)
            val targetMs = 1000L / fps
            val now = System.currentTimeMillis()
            val elapsed = now - lastTick
            if (elapsed < targetMs) Thread.sleep(targetMs - elapsed)
            val after = System.currentTimeMillis()
            val dt = (after - lastTick).toInt()
            lastTick = after
            dt
          }
        ))
      },
    ))

    val eventMod = PyObject("module", mutableMapOf(
      "get" to PyCallable { _, _ ->
        if (!isRunning) throw StopSignal()
        val list = mutableListOf<Any?>()
        while (true) {
          val ev = eventQueue.poll() ?: break
          list.add(ev)
        }
        list
      }
    ))

    val keyMod = PyObject("module", mutableMapOf(
      "get_pressed" to PyCallable { _, _ ->
        PyObject("KeyState", mutableMapOf("__pressed__" to true))
      }
    ))

    val drawMod = PyObject("module", mutableMapOf(
      "rect" to PyCallable { args, kwargs ->
        val surf = args[0] as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args[1])
        val rect = toPyRect(args[2])
        val width = if (args.size >= 4) toInt(args[3]) else toInt(kwargs["width"] ?: 0)
        val radius = if (args.size >= 5) toInt(args[4]) else toInt(kwargs["border_radius"] ?: 0)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          style = if (width > 0) Paint.Style.STROKE else Paint.Style.FILL
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        val rf = RectF(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h)
        if (radius > 0) surf.canvas.drawRoundRect(rf, radius.toFloat(), radius.toFloat(), p)
        else surf.canvas.drawRect(rf, p)
        rect
      },
      "circle" to PyCallable { args, _ ->
        val surf = args[0] as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args[1])
        val center = args[2] as? List<*> ?: listOf(0, 0)
        val radius = toDouble(args[3]).toFloat()
        val width = if (args.size >= 5) toInt(args[4]) else 0
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          style = if (width > 0) Paint.Style.STROKE else Paint.Style.FILL
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        surf.canvas.drawCircle(toDouble(center[0]).toFloat(), toDouble(center[1]).toFloat(), radius, p)
        null
      },
      "line" to PyCallable { args, _ ->
        val surf = args[0] as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args[1])
        val p1 = args[2] as? List<*> ?: listOf(0, 0)
        val p2 = args[3] as? List<*> ?: listOf(0, 0)
        val width = if (args.size >= 5) toInt(args[4]) else 1
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        surf.canvas.drawLine(toDouble(p1[0]).toFloat(), toDouble(p1[1]).toFloat(), toDouble(p2[0]).toFloat(), toDouble(p2[1]).toFloat(), p)
        null
      },
      "polygon" to PyCallable { args, _ ->
        val surf = args[0] as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args[1])
        val pts = args[2] as? List<*> ?: return@PyCallable null
        val width = if (args.size >= 4) toInt(args[3]) else 0
        if (pts.size >= 3) {
          val path = Path()
          pts.forEachIndexed { idx, pt ->
            val xy = pt as? List<*> ?: return@forEachIndexed
            val px = toDouble(xy[0]).toFloat(); val py = toDouble(xy[1]).toFloat()
            if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
          }
          path.close()
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = if (width > 0) Paint.Style.STROKE else Paint.Style.FILL
            strokeWidth = width.toFloat().coerceAtLeast(1f)
          }
          surf.canvas.drawPath(path, p)
        }
        null
      },
    ))

    val makeFont = { sizePx: Float ->
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = sizePx.coerceIn(8f, 96f)
      }
      PyObject("Font", mutableMapOf(
        "render" to PyCallable { args, _ ->
          val text = pyStr(args.getOrNull(0))
          val col = parsePyColor(args.getOrNull(2))
          paint.color = col
          val w = paint.measureText(text).toInt().coerceAtLeast(1)
          val h = (paint.textSize * 1.3f).toInt().coerceAtLeast(1)
          val s = PySurface(w, h)
          s.canvas.drawText(text, 0f, paint.textSize, paint)
          s
        },
        "size" to PyCallable { args, _ ->
          val text = pyStr(args.getOrNull(0))
          mutableListOf<Any?>(paint.measureText(text).toInt(), (paint.textSize * 1.3f).toInt())
        },
      ))
    }

    val fontMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "Font" to PyCallable { args, _ -> makeFont(toDouble(args.getOrNull(1) ?: 20).toFloat()) },
      "SysFont" to PyCallable { args, _ -> makeFont(toDouble(args.getOrNull(1) ?: 20).toFloat()) },
    ))

    val imageMod = PyObject("module", mutableMapOf(
      "load" to PyCallable { args, _ ->
        val f = resolveSafeFile(pyStr(args[0]), dirRoot)
        val bmp = if (f != null && f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        if (bmp != null) {
          val s = PySurface(bmp.width, bmp.height)
          s.canvas.drawBitmap(bmp, 0f, 0f, null)
          bmp.recycle()
          s
        } else {
          PySurface(32, 32)
        }
      }
    ))

    val joystickMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "get_count" to PyCallable { _, _ -> 1 },
      "Joystick" to PyCallable { _, _ ->
        PyObject("Joystick", mutableMapOf(
          "init" to PyCallable { _, _ -> null },
          "get_name" to PyCallable { _, _ -> "Anbernic RG35XXSP" },
          "get_button" to PyCallable { a, _ ->
            val idx = toInt(a.firstOrNull())
            val btn = SpButton.entries.firstOrNull { it.gamepadIndex == idx }
            if (btn != null) isKeyDown(spButtonToPyKeyCode(btn)) else false
          },
        ))
      },
    ))

    val fields = mutableMapOf<String, Any?>(
      "init" to PyCallable { _, _ -> mutableListOf(6, 0) },
      "quit" to PyCallable { _, _ -> throw StopSignal() },
      "display" to displayMod,
      "time" to timeMod,
      "event" to eventMod,
      "key" to keyMod,
      "draw" to drawMod,
      "font" to fontMod,
      "image" to imageMod,
      "joystick" to joystickMod,
      "Surface" to PyCallable { args, _ ->
        val sz = args.firstOrNull() as? List<*>
        PySurface(toInt(sz?.getOrNull(0) ?: 64), toInt(sz?.getOrNull(1) ?: 64))
      },
      "Rect" to PyCallable { args, _ -> toPyRect(args) },
      "Color" to PyCallable { args, _ -> parsePyColor(args) },
      "QUIT" to PY_QUIT,
      "KEYDOWN" to PY_KEYDOWN,
      "KEYUP" to PY_KEYUP,
      "JOYBUTTONDOWN" to PY_JOYBUTTONDOWN,
      "JOYBUTTONUP" to PY_JOYBUTTONUP,
      "SRCALPHA" to 65536,
      // Standard key constants
      "K_UP" to 273, "K_DOWN" to 274, "K_RIGHT" to 275, "K_LEFT" to 276,
      "K_z" to 122, "K_x" to 120, "K_a" to 97, "K_s" to 115,
      "K_q" to 113, "K_e" to 101, "K_1" to 49, "K_2" to 50,
      "K_RETURN" to 13, "K_RSHIFT" to 303, "K_LSHIFT" to 304,
      "K_ESCAPE" to 27, "K_SPACE" to 32,
    )
    return PyObject("module", fields)
  }

  private fun isKeyDown(code: Int): Boolean = synchronized(pressedKeyCodes) { code in pressedKeyCodes }

  private fun spButtonToPyKeyCode(b: SpButton): Int =
    when (b) {
      SpButton.UP -> 273
      SpButton.DOWN -> 274
      SpButton.RIGHT -> 275
      SpButton.LEFT -> 276
      SpButton.A -> 122 // z
      SpButton.B -> 120 // x
      SpButton.X -> 97  // a
      SpButton.Y -> 115 // s
      SpButton.L1 -> 113 // q
      SpButton.L2 -> 49  // 1
      SpButton.R1 -> 101 // e
      SpButton.R2 -> 50  // 2
      SpButton.SELECT -> 303
      SpButton.START -> 13
      SpButton.MENU -> 27
      SpButton.VOL_UP -> 61
      SpButton.VOL_DOWN -> 45
    }

  private fun parsePyColor(v: Any?): Int {
    if (v is Int) return v
    if (v is List<*>) {
      val r = toInt(v.getOrNull(0)).coerceIn(0, 255)
      val g = toInt(v.getOrNull(1)).coerceIn(0, 255)
      val b = toInt(v.getOrNull(2)).coerceIn(0, 255)
      val a = if (v.size >= 4) toInt(v[3]).coerceIn(0, 255) else 255
      return Color.argb(a, r, g, b)
    }
    if (v is String) {
      return runCatching { Color.parseColor(v) }.getOrDefault(Color.WHITE)
    }
    return Color.WHITE
  }

  private fun toPyRect(v: Any?): PyRect {
    if (v is PyRect) return v
    if (v is List<*>) {
      if (v.size >= 4) return PyRect(toDouble(v[0]).toFloat(), toDouble(v[1]).toFloat(), toDouble(v[2]).toFloat(), toDouble(v[3]).toFloat())
      if (v.size == 2 && v[0] is List<*> && v[1] is List<*>) {
        val p = v[0] as List<*>; val s = v[1] as List<*>
        return PyRect(toDouble(p[0]).toFloat(), toDouble(p[1]).toFloat(), toDouble(s[0]).toFloat(), toDouble(s[1]).toFloat())
      }
    }
    return PyRect(0f, 0f, 0f, 0f)
  }

  private fun resolveSafeFile(relPath: String, base: File = appDir): File? {
    val clean = relPath.trimStart('/')
    val candidate = if (clean.isEmpty()) base else File(base, clean)
    if (candidate.canonicalPath.startsWith(appDir.canonicalPath) && candidate.exists()) return candidate
    val fallback = File(appDir, clean)
    return if (fallback.canonicalPath.startsWith(appDir.canonicalPath)) fallback else null
  }

  // ==================== LEXER ====================
  private enum class TokType { IDENT, NUMBER, STRING, FSTRING, OP, NEWLINE, INDENT, DEDENT, EOF }
  private data class Token(val type: TokType, val text: String, val line: Int)

  private class PyLexer(private val src: String) {
    fun tokenize(): List<Token> {
      val tokens = mutableListOf<Token>()
      val indents = ArrayDeque<Int>().apply { addLast(0) }
      val lines = src.replace("\r\n", "\n").split('\n')
      var parenDepth = 0

      for ((lineIdx, rawLine) in lines.withIndex()) {
        val lineNo = lineIdx + 1
        var i = 0
        while (i < rawLine.length && (rawLine[i] == ' ' || rawLine[i] == '\t')) {
          i += if (rawLine[i] == '\t') 4 else 1
        }
        val indentCount = rawLine.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 4 else 1 }
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

        if (parenDepth == 0) {
          val cur = indents.last()
          if (indentCount > cur) {
            indents.addLast(indentCount)
            tokens.add(Token(TokType.INDENT, "", lineNo))
          } else {
            while (indentCount < indents.last()) {
              indents.removeLast()
              tokens.add(Token(TokType.DEDENT, "", lineNo))
            }
          }
        }

        var pos = rawLine.indexOfFirst { it != ' ' && it != '\t' }
        if (pos < 0) continue

        while (pos < rawLine.length) {
          val ch = rawLine[pos]
          if (ch == ' ' || ch == '\t') { pos++; continue }
          if (ch == '#') break

          // f-string
          if ((ch == 'f' || ch == 'F') && pos + 1 < rawLine.length && (rawLine[pos + 1] == '"' || rawLine[pos + 1] == '\'')) {
            val quote = rawLine[pos + 1]
            val end = findStringEnd(rawLine, pos + 2, quote)
            tokens.add(Token(TokType.FSTRING, unescape(rawLine.substring(pos + 2, end)), lineNo))
            pos = end + 1
            continue
          }

          if (ch == '"' || ch == '\'') {
            val end = findStringEnd(rawLine, pos + 1, ch)
            tokens.add(Token(TokType.STRING, unescape(rawLine.substring(pos + 1, end)), lineNo))
            pos = end + 1
            continue
          }

          if (ch.isDigit() || (ch == '.' && pos + 1 < rawLine.length && rawLine[pos + 1].isDigit())) {
            val start = pos
            while (pos < rawLine.length && (rawLine[pos].isLetterOrDigit() || rawLine[pos] == '.')) pos++
            tokens.add(Token(TokType.NUMBER, rawLine.substring(start, pos), lineNo))
            continue
          }

          if (ch.isLetter() || ch == '_') {
            val start = pos
            while (pos < rawLine.length && (rawLine[pos].isLetterOrDigit() || rawLine[pos] == '_')) pos++
            tokens.add(Token(TokType.IDENT, rawLine.substring(start, pos), lineNo))
            continue
          }

          val two = if (pos + 1 < rawLine.length) rawLine.substring(pos, pos + 2) else ""
          if (two in setOf("==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "//", "**", "%=")) {
            tokens.add(Token(TokType.OP, two, lineNo))
            pos += 2
            continue
          }

          if (ch in setOf('(', '[', '{')) parenDepth++
          if (ch in setOf(')', ']', '}')) parenDepth = (parenDepth - 1).coerceAtLeast(0)
          tokens.add(Token(TokType.OP, ch.toString(), lineNo))
          pos++
        }
        if (parenDepth == 0) tokens.add(Token(TokType.NEWLINE, "", lineNo))
      }
      while (indents.size > 1) {
        indents.removeLast()
        tokens.add(Token(TokType.DEDENT, "", lines.size))
      }
      tokens.add(Token(TokType.EOF, "", lines.size))
      return tokens
    }

    private fun findStringEnd(s: String, start: Int, quote: Char): Int {
      var i = start
      while (i < s.length) {
        if (s[i] == '\\') { i += 2; continue }
        if (s[i] == quote) return i
        i++
      }
      return s.length
    }

    private fun unescape(s: String): String =
      s.replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\'", "'")
  }

  // ==================== AST & PARSER ====================
  private sealed interface Stmt
  private data class ExprStmt(val expr: Expr) : Stmt
  private data class AssignStmt(val target: Expr, val op: String, val value: Expr) : Stmt
  private data class IfStmt(val branches: List<Pair<Expr, List<Stmt>>>, val elseBody: List<Stmt>) : Stmt
  private data class WhileStmt(val cond: Expr, val body: List<Stmt>) : Stmt
  private data class ForStmt(val targets: List<String>, val iter: Expr, val body: List<Stmt>) : Stmt
  private data class DefStmt(val name: String, val params: List<Pair<String, Expr?>>, val body: List<Stmt>) : Stmt
  private data class ClassStmt(val name: String, val body: List<Stmt>) : Stmt
  private data class ReturnStmt(val value: Expr?) : Stmt
  private data class ImportStmt(val module: String, val alias: String?, val names: List<Pair<String, String>>) : Stmt
  private data object BreakStmt : Stmt
  private data object ContinueStmt : Stmt
  private data object PassStmt : Stmt
  private data class TryStmt(val tryBody: List<Stmt>, val exceptBody: List<Stmt>) : Stmt

  private sealed interface Expr
  private data class LitExpr(val value: Any?) : Expr
  private data class FStringExpr(val template: String) : Expr
  private data class VarExpr(val name: String) : Expr
  private data class ListExpr(val items: List<Expr>) : Expr
  private data class DictExpr(val entries: List<Pair<Expr, Expr>>) : Expr
  private data class AttrExpr(val obj: Expr, val attr: String) : Expr
  private data class IndexExpr(val obj: Expr, val index: Expr) : Expr
  private data class CallExpr(val fn: Expr, val args: List<Pair<String?, Expr>>) : Expr
  private data class UnaryExpr(val op: String, val expr: Expr) : Expr
  private data class BinExpr(val left: Expr, val op: String, val right: Expr) : Expr

  private class PyParser(private val toks: List<Token>) {
    private var idx = 0
    private fun peek(offset: Int = 0): Token = toks.getOrElse(idx + offset) { toks.last() }
    private fun next(): Token = toks[idx++]
    private fun matchOp(op: String): Boolean {
      if (peek().type == TokType.OP && peek().text == op) { idx++; return true }
      return false
    }
    private fun matchKw(kw: String): Boolean {
      if (peek().type == TokType.IDENT && peek().text == kw) { idx++; return true }
      return false
    }
    private fun skipNewlines() { while (peek().type == TokType.NEWLINE) next() }

    fun parseModule(): List<Stmt> {
      val list = mutableListOf<Stmt>()
      skipNewlines()
      while (peek().type != TokType.EOF) {
        list.add(parseStmt())
        skipNewlines()
      }
      return list
    }

    private fun parseBlock(): List<Stmt> {
      skipNewlines()
      if (peek().type == TokType.INDENT) {
        next()
        val list = mutableListOf<Stmt>()
        skipNewlines()
        while (peek().type != TokType.DEDENT && peek().type != TokType.EOF) {
          list.add(parseStmt())
          skipNewlines()
        }
        if (peek().type == TokType.DEDENT) next()
        return list
      }
      return listOf(parseStmt())
    }

    private fun parseStmt(): Stmt {
      skipNewlines()
      val t = peek()
      if (t.type == TokType.IDENT) {
        when (t.text) {
          "if" -> {
            next()
            val branches = mutableListOf<Pair<Expr, List<Stmt>>>()
            val c1 = parseExpr(); matchOp(":"); branches.add(c1 to parseBlock())
            skipNewlines()
            while (matchKw("elif")) {
              val c = parseExpr(); matchOp(":"); branches.add(c to parseBlock())
              skipNewlines()
            }
            val elseBody = if (matchKw("else")) { matchOp(":"); parseBlock() } else emptyList()
            return IfStmt(branches, elseBody)
          }
          "while" -> {
            next()
            val cond = parseExpr(); matchOp(":")
            return WhileStmt(cond, parseBlock())
          }
          "for" -> {
            next()
            val targets = mutableListOf(next().text)
            while (matchOp(",")) targets.add(next().text)
            matchKw("in")
            val iter = parseExpr(); matchOp(":")
            return ForStmt(targets, iter, parseBlock())
          }
          "def" -> {
            next()
            val name = next().text
            matchOp("(")
            val params = mutableListOf<Pair<String, Expr?>>()
            while (!matchOp(")") && peek().type != TokType.EOF) {
              val pName = next().text
              val defVal = if (matchOp("=")) parseExpr() else null
              params.add(pName to defVal)
              matchOp(",")
            }
            matchOp(":")
            return DefStmt(name, params, parseBlock())
          }
          "class" -> {
            next()
            val name = next().text
            if (matchOp("(")) { while (!matchOp(")") && peek().type != TokType.EOF) next() }
            matchOp(":")
            return ClassStmt(name, parseBlock())
          }
          "return" -> {
            next()
            val expr = if (peek().type == TokType.NEWLINE || peek().type == TokType.EOF || peek().type == TokType.DEDENT) null else parseTupleOrExpr()
            return ReturnStmt(expr)
          }
          "break" -> { next(); return BreakStmt }
          "continue" -> { next(); return ContinueStmt }
          "pass" -> { next(); return PassStmt }
          "global" -> {
            next()
            while (peek().type != TokType.NEWLINE && peek().type != TokType.EOF) next()
            return PassStmt
          }
          "try" -> {
            next(); matchOp(":")
            val tb = parseBlock()
            skipNewlines()
            var eb = emptyList<Stmt>()
            while (matchKw("except")) {
              while (peek().type != TokType.OP || peek().text != ":") {
                if (peek().type == TokType.EOF) break
                next()
              }
              matchOp(":")
              eb = parseBlock()
              skipNewlines()
            }
            return TryStmt(tb, eb)
          }
          "import" -> {
            next()
            val mod = readDottedName()
            val alias = if (matchKw("as")) next().text else null
            return ImportStmt(mod, alias, emptyList())
          }
          "from" -> {
            next()
            val mod = readDottedName()
            matchKw("import")
            val names = mutableListOf<Pair<String, String>>()
            if (matchOp("*")) {
              names.add("*" to "*")
            } else {
              do {
                val n = next().text
                val a = if (matchKw("as")) next().text else n
                names.add(n to a)
              } while (matchOp(","))
            }
            return ImportStmt(mod, null, names)
          }
        }
      }

      val lhs = parseTupleOrExpr()
      val op = peek()
      if (op.type == TokType.OP && op.text in setOf("=", "+=", "-=", "*=", "/=", "%=", "//=")) {
        next()
        val rhs = parseTupleOrExpr()
        return AssignStmt(lhs, op.text, rhs)
      }
      return ExprStmt(lhs)
    }

    private fun readDottedName(): String {
      val sb = StringBuilder(next().text)
      while (matchOp(".")) sb.append('.').append(next().text)
      return sb.toString()
    }

    private fun parseTupleOrExpr(): Expr {
      val first = parseExpr()
      if (!matchOp(",")) return first
      val items = mutableListOf(first)
      while (peek().type != TokType.NEWLINE && peek().type != TokType.OP || (peek().text !in setOf(")", "]", "=", ":"))) {
        if (peek().type == TokType.NEWLINE || peek().type == TokType.EOF || peek().type == TokType.DEDENT) break
        if (peek().type == TokType.OP && peek().text in setOf("=", "+=", "-=", "*=", "/=")) break
        items.add(parseExpr())
        if (!matchOp(",")) break
      }
      return ListExpr(items)
    }

    private fun parseExpr(): Expr = parseOr()

    private fun parseOr(): Expr {
      var e = parseAnd()
      while (matchKw("or")) e = BinExpr(e, "or", parseAnd())
      return e
    }

    private fun parseAnd(): Expr {
      var e = parseNot()
      while (matchKw("and")) e = BinExpr(e, "and", parseNot())
      return e
    }

    private fun parseNot(): Expr = if (matchKw("not")) UnaryExpr("not", parseNot()) else parseCmp()

    private fun parseCmp(): Expr {
      var e = parseAdd()
      while (true) {
        val t = peek()
        val op =
          when {
            t.type == TokType.OP && t.text in setOf("==", "!=", "<", "<=", ">", ">=") -> { next(); t.text }
            t.type == TokType.IDENT && t.text == "in" -> { next(); "in" }
            t.type == TokType.IDENT && t.text == "not" && peek(1).text == "in" -> { next(); next(); "not in" }
            t.type == TokType.IDENT && t.text == "is" -> { next(); if (matchKw("not")) "is not" else "is" }
            else -> break
          }
        e = BinExpr(e, op, parseAdd())
      }
      return e
    }

    private fun parseAdd(): Expr {
      var e = parseMul()
      while (peek().type == TokType.OP && peek().text in setOf("+", "-")) {
        val op = next().text
        e = BinExpr(e, op, parseMul())
      }
      return e
    }

    private fun parseMul(): Expr {
      var e = parseUnary()
      while (peek().type == TokType.OP && peek().text in setOf("*", "/", "//", "%", "**")) {
        val op = next().text
        e = BinExpr(e, op, parseUnary())
      }
      return e
    }

    private fun parseUnary(): Expr {
      if (peek().type == TokType.OP && peek().text in setOf("-", "+")) {
        return UnaryExpr(next().text, parseUnary())
      }
      return parsePostfix()
    }

    private fun parsePostfix(): Expr {
      var e = parsePrimary()
      while (true) {
        when {
          matchOp(".") -> e = AttrExpr(e, next().text)
          matchOp("[") -> {
            val idxExpr = parseExpr()
            matchOp("]")
            e = IndexExpr(e, idxExpr)
          }
          matchOp("(") -> {
            val args = mutableListOf<Pair<String?, Expr>>()
            while (!matchOp(")") && peek().type != TokType.EOF) {
              if (peek().type == TokType.IDENT && peek(1).type == TokType.OP && peek(1).text == "=") {
                val k = next().text; next()
                args.add(k to parseExpr())
              } else {
                args.add(null to parseExpr())
              }
              matchOp(",")
            }
            e = CallExpr(e, args)
          }
          else -> break
        }
      }
      return e
    }

    private fun parsePrimary(): Expr {
      val t = peek()
      return when (t.type) {
        TokType.NUMBER -> {
          next()
          if (t.text.contains('.')) LitExpr(t.text.toDoubleOrNull() ?: 0.0)
          else LitExpr(t.text.toIntOrNull() ?: 0)
        }
        TokType.STRING -> { next(); LitExpr(t.text) }
        TokType.FSTRING -> { next(); FStringExpr(t.text) }
        TokType.IDENT -> { next(); VarExpr(t.text) }
        TokType.OP -> {
          when (t.text) {
            "(" -> {
              next()
              if (matchOp(")")) return ListExpr(emptyList())
              val inner = parseTupleOrExpr()
              matchOp(")")
              inner
            }
            "[" -> {
              next()
              val items = mutableListOf<Expr>()
              while (!matchOp("]") && peek().type != TokType.EOF) {
                items.add(parseExpr())
                matchOp(",")
              }
              ListExpr(items)
            }
            "{" -> {
              next()
              val entries = mutableListOf<Pair<Expr, Expr>>()
              while (!matchOp("}") && peek().type != TokType.EOF) {
                val k = parseExpr(); matchOp(":"); val v = parseExpr()
                entries.add(k to v)
                matchOp(",")
              }
              DictExpr(entries)
            }
            else -> { next(); LitExpr(null) }
          }
        }
        else -> { next(); LitExpr(null) }
      }
    }
  }

  // ==================== EVALUATOR ====================
  private fun execBlock(stmts: List<Stmt>, env: PyEnv) {
    for (s in stmts) {
      if (!isRunning) throw StopSignal()
      execStmt(s, env)
    }
  }

  private fun execStmt(s: Stmt, env: PyEnv) {
    when (s) {
      is ExprStmt -> evalExpr(s.expr, env)
      is AssignStmt -> execAssign(s.target, s.op, s.value, env)
      is IfStmt -> {
        for ((cond, body) in s.branches) {
          if (isTruthy(evalExpr(cond, env))) {
            execBlock(body, env)
            return
          }
        }
        execBlock(s.elseBody, env)
      }
      is WhileStmt -> {
        while (isRunning && isTruthy(evalExpr(s.cond, env))) {
          try {
            execBlock(s.body, env)
          } catch (_: BreakSignal) {
            break
          } catch (_: ContinueSignal) {
            continue
          }
        }
      }
      is ForStmt -> {
        val iterable = evalExpr(s.iter, env)
        val items: List<Any?> =
          when (iterable) {
            is List<*> -> iterable.toList()
            is Map<*, *> -> iterable.keys.toList()
            is String -> iterable.map { it.toString() }
            else -> emptyList()
          }
        for (item in items) {
          if (!isRunning) throw StopSignal()
          if (s.targets.size == 1) {
            env.assign(s.targets[0], item)
          } else if (item is List<*>) {
            s.targets.forEachIndexed { i, name -> env.assign(name, item.getOrNull(i)) }
          }
          try {
            execBlock(s.body, env)
          } catch (_: BreakSignal) {
            break
          } catch (_: ContinueSignal) {
            continue
          }
        }
      }
      is DefStmt -> {
        val fn = PyCallable { args, kwargs ->
          val local = PyEnv(env)
          s.params.forEachIndexed { i, (pName, defExpr) ->
            val v =
              when {
                i < args.size -> args[i]
                kwargs.containsKey(pName) -> kwargs[pName]
                defExpr != null -> evalExpr(defExpr, env)
                else -> null
              }
            local.setLocal(pName, v)
          }
          try {
            execBlock(s.body, local)
            null
          } catch (r: ReturnSignal) {
            r.value
          }
        }
        env.setLocal(s.name, fn)
      }
      is ClassStmt -> {
        val classEnv = PyEnv(env)
        execBlock(s.body, classEnv)
        val constructor = PyCallable { args, kwargs ->
          val instance = PyObject(s.name, mutableMapOf())
          classEnv.vars.forEach { (k, v) ->
            if (v is PyCallable) {
              instance.fields[k] = PyCallable { cArgs, cKw -> v.call(listOf(instance) + cArgs, cKw) }
            } else {
              instance.fields[k] = v
            }
          }
          val init = instance.fields["__init__"] as? PyCallable
          init?.call(args, kwargs)
          instance
        }
        env.setLocal(s.name, constructor)
      }
      is ReturnStmt -> throw ReturnSignal(s.value?.let { evalExpr(it, env) })
      BreakStmt -> throw BreakSignal()
      ContinueStmt -> throw ContinueSignal()
      PassStmt -> Unit
      is TryStmt -> {
        try {
          execBlock(s.tryBody, env)
        } catch (sig: StopSignal) {
          throw sig
        } catch (sig: ReturnSignal) {
          throw sig
        } catch (_: Throwable) {
          execBlock(s.exceptBody, env)
        }
      }
      is ImportStmt -> execImport(s, env)
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun execImport(s: ImportStmt, env: PyEnv) {
    val modules = env.get("__modules__") as? MutableMap<String, PyObject> ?: return
    val rootModName = s.module.substringBefore('.')
    val modObj =
      modules[s.module]
        ?: modules[rootModName]
        ?: run {
          val dirRoot = env.get("__dirRoot__") as? File
          val pyFile = dirRoot?.let { resolveSafeFile("${s.module.replace('.', '/')}.py", it) }
          if (pyFile != null && pyFile.exists()) {
            val modEnv = PyEnv(null)
            installBuiltins(modEnv, pyFile.parentFile ?: dirRoot)
            val parsed = PyParser(PyLexer(pyFile.readText()).tokenize()).parseModule()
            execBlock(parsed, modEnv)
            PyObject(s.module, modEnv.vars).also { modules[s.module] = it }
          } else {
            PyObject(s.module)
          }
        }

    if (s.names.isEmpty()) {
      env.setLocal(s.alias ?: rootModName, modules[rootModName] ?: modObj)
    } else {
      for ((orig, alias) in s.names) {
        if (orig == "*") {
          modObj.fields.forEach { (k, v) -> env.setLocal(k, v) }
        } else {
          env.setLocal(alias, modObj.fields[orig])
        }
      }
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun execAssign(target: Expr, op: String, valueExpr: Expr, env: PyEnv) {
    val rhs = evalExpr(valueExpr, env)
    if (target is ListExpr && op == "=" && rhs is List<*>) {
      target.items.forEachIndexed { idx, tExpr ->
        if (tExpr is VarExpr) env.assign(tExpr.name, rhs.getOrNull(idx))
      }
      return
    }
    val finalVal =
      if (op == "=") rhs
      else {
        val cur = evalExpr(target, env)
        evalBinOp(cur, op.dropLast(1), rhs)
      }
    when (target) {
      is VarExpr -> env.assign(target.name, finalVal)
      is AttrExpr -> {
        val o = evalExpr(target.obj, env)
        if (o is PyObject) o.fields[target.attr] = finalVal
        else if (o is PyRect) when (target.attr) {
          "x" -> o.x = toDouble(finalVal).toFloat()
          "y" -> o.y = toDouble(finalVal).toFloat()
          "w", "width" -> o.w = toDouble(finalVal).toFloat()
          "h", "height" -> o.h = toDouble(finalVal).toFloat()
        }
      }
      is IndexExpr -> {
        val container = evalExpr(target.obj, env)
        val idxVal = evalExpr(target.index, env)
        if (container is MutableList<*>) {
          val list = container as MutableList<Any?>
          val i = toInt(idxVal).let { if (it < 0) list.size + it else it }
          if (i in list.indices) list[i] = finalVal
        } else if (container is MutableMap<*, *>) {
          (container as MutableMap<Any?, Any?>)[idxVal] = finalVal
        }
      }
      else -> Unit
    }
  }

  private fun evalExpr(e: Expr, env: PyEnv): Any? {
    return when (e) {
      is LitExpr -> e.value
      is FStringExpr -> evalFString(e.template, env)
      is VarExpr -> env.get(e.name)
      is ListExpr -> e.items.map { evalExpr(it, env) }.toMutableList()
      is DictExpr -> e.entries.associate { (k, v) -> evalExpr(k, env) to evalExpr(v, env) }.toMutableMap()
      is AttrExpr -> evalAttr(evalExpr(e.obj, env), e.attr)
      is IndexExpr -> evalIndex(evalExpr(e.obj, env), evalExpr(e.index, env))
      is CallExpr -> {
        val fn = evalExpr(e.fn, env) as? PyCallable
        val posArgs = e.args.filter { it.first == null }.map { evalExpr(it.second, env) }
        val kwArgs = e.args.filter { it.first != null }.associate { it.first!! to evalExpr(it.second, env) }
        fn?.call(posArgs, kwArgs)
      }
      is UnaryExpr -> {
        val v = evalExpr(e.expr, env)
        when (e.op) {
          "not" -> !isTruthy(v)
          "-" -> if (v is Int) -v else -toDouble(v)
          else -> v
        }
      }
      is BinExpr -> {
        if (e.op == "and") {
          val l = evalExpr(e.left, env)
          return if (!isTruthy(l)) l else evalExpr(e.right, env)
        }
        if (e.op == "or") {
          val l = evalExpr(e.left, env)
          return if (isTruthy(l)) l else evalExpr(e.right, env)
        }
        evalBinOp(evalExpr(e.left, env), e.op, evalExpr(e.right, env))
      }
    }
  }

  private fun evalFString(template: String, env: PyEnv): String {
    return Regex("\\{([^}]+)\\}").replace(template) { m ->
      val exprStr = m.groupValues[1].trim()
      val parsed = PyParser(PyLexer(exprStr).tokenize()).parseModule().firstOrNull()
      val v = if (parsed is ExprStmt) evalExpr(parsed.expr, env) else env.get(exprStr)
      pyStr(v)
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun evalAttr(obj: Any?, attr: String): Any? {
    return when (obj) {
      is PyObject -> obj.fields[attr]
      is PySurface -> when (attr) {
        "fill" -> PyCallable { args, _ -> obj.canvas.drawColor(parsePyColor(args.firstOrNull())); null }
        "blit" -> PyCallable { args, _ ->
          val src = args[0] as? PySurface ?: return@PyCallable null
          val pos = args.getOrNull(1)
          var dx = 0f; var dy = 0f
          if (pos is PyRect) { dx = pos.x; dy = pos.y }
          else if (pos is List<*> && pos.size >= 2) { dx = toDouble(pos[0]).toFloat(); dy = toDouble(pos[1]).toFloat() }
          val p = Paint().apply { alpha = src.alpha }
          obj.canvas.drawBitmap(src.bitmap, dx, dy, p)
          null
        }
        "get_width" -> PyCallable { _, _ -> obj.width }
        "get_height" -> PyCallable { _, _ -> obj.height }
        "get_rect" -> PyCallable { _, kw ->
          val r = PyRect(0f, 0f, obj.width.toFloat(), obj.height.toFloat())
          kw["topleft"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat(); r.y = toDouble(l[1]).toFloat() } }
          kw["center"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat() - r.w / 2f; r.y = toDouble(l[1]).toFloat() - r.h / 2f } }
          r
        }
        "set_alpha" -> PyCallable { a, _ -> obj.alpha = toInt(a.firstOrNull()).coerceIn(0, 255); null }
        else -> null
      }
      is PyRect -> when (attr) {
        "x", "left" -> obj.x.toInt()
        "y", "top" -> obj.y.toInt()
        "w", "width" -> obj.w.toInt()
        "h", "height" -> obj.h.toInt()
        "right" -> (obj.x + obj.w).toInt()
        "bottom" -> (obj.y + obj.h).toInt()
        "centerx" -> (obj.x + obj.w / 2f).toInt()
        "centery" -> (obj.y + obj.h / 2f).toInt()
        "center" -> mutableListOf((obj.x + obj.w / 2f).toInt(), (obj.y + obj.h / 2f).toInt())
        "colliderect" -> PyCallable { args, _ ->
          val o = toPyRect(args.firstOrNull())
          obj.x < o.x + o.w && obj.x + obj.w > o.x && obj.y < o.y + o.h && obj.y + obj.h > o.y
        }
        "collidepoint" -> PyCallable { args, _ ->
          val pt = args.firstOrNull() as? List<*> ?: return@PyCallable false
          val px = toDouble(pt.getOrNull(0)).toFloat(); val py = toDouble(pt.getOrNull(1)).toFloat()
          px >= obj.x && px <= obj.x + obj.w && py >= obj.y && py <= obj.y + obj.h
        }
        "move_ip" -> PyCallable { args, _ ->
          obj.x += toDouble(args.getOrNull(0)).toFloat()
          obj.y += toDouble(args.getOrNull(1)).toFloat()
          null
        }
        else -> null
      }
      is MutableList<*> -> when (attr) {
        "append" -> PyCallable { a, _ -> (obj as MutableList<Any?>).add(a.firstOrNull()); null }
        "pop" -> PyCallable { a, _ ->
          val l = obj as MutableList<Any?>
          if (l.isEmpty()) null else l.removeAt(if (a.isEmpty()) l.lastIndex else toInt(a[0]))
        }
        "clear" -> PyCallable { _, _ -> (obj as MutableList<Any?>).clear(); null }
        else -> null
      }
      is String -> when (attr) {
        "upper" -> PyCallable { _, _ -> obj.uppercase() }
        "lower" -> PyCallable { _, _ -> obj.lowercase() }
        "strip" -> PyCallable { _, _ -> obj.trim() }
        "split" -> PyCallable { a, _ -> obj.split(pyStr(a.firstOrNull() ?: " ")).toMutableList() }
        else -> null
      }
      else -> null
    }
  }

  private fun evalIndex(container: Any?, key: Any?): Any? {
    if (container is PyObject && container.typeName == "KeyState") {
      return isKeyDown(toInt(key))
    }
    return when (container) {
      is List<*> -> {
        val i = toInt(key).let { if (it < 0) container.size + it else it }
        container.getOrNull(i)
      }
      is Map<*, *> -> container[key]
      is String -> {
        val i = toInt(key).let { if (it < 0) container.length + it else it }
        container.getOrNull(i)?.toString()
      }
      else -> null
    }
  }

  private fun evalBinOp(l: Any?, op: String, r: Any?): Any? {
    return when (op) {
      "+" -> when {
        l is String || r is String -> pyStr(l) + pyStr(r)
        l is List<*> && r is List<*> -> (l + r).toMutableList()
        l is Int && r is Int -> l + r
        else -> toDouble(l) + toDouble(r)
      }
      "-" -> if (l is Int && r is Int) l - r else toDouble(l) - toDouble(r)
      "*" -> when {
        l is String && r is Int -> l.repeat(r.coerceAtLeast(0))
        l is Int && r is Int -> l * r
        else -> toDouble(l) * toDouble(r)
      }
      "/" -> { val d = toDouble(r); if (d == 0.0) 0.0 else toDouble(l) / d }
      "//" -> { val d = toInt(r); if (d == 0) 0 else toInt(l) / d }
      "%" -> { val d = toInt(r); if (d == 0) 0 else toInt(l) % d }
      "**" -> toDouble(l).pow(toDouble(r))
      "==" -> pyEquals(l, r)
      "!=" -> !pyEquals(l, r)
      "<" -> toDouble(l) < toDouble(r)
      "<=" -> toDouble(l) <= toDouble(r)
      ">" -> toDouble(l) > toDouble(r)
      ">=" -> toDouble(l) >= toDouble(r)
      "in" -> when (r) {
        is List<*> -> r.any { pyEquals(it, l) }
        is Map<*, *> -> r.containsKey(l)
        is String -> r.contains(pyStr(l))
        else -> false
      }
      "not in" -> !isTruthy(evalBinOp(l, "in", r))
      "is" -> l === r
      "is not" -> l !== r
      else -> null
    }
  }

  private fun pyEquals(a: Any?, b: Any?): Boolean =
    if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

  private fun isTruthy(v: Any?): Boolean =
    when (v) {
      null -> false
      is Boolean -> v
      is Number -> v.toDouble() != 0.0
      is String -> v.isNotEmpty()
      is Collection<*> -> v.isNotEmpty()
      is Map<*, *> -> v.isNotEmpty()
      else -> true
    }

  private fun toInt(v: Any?): Int =
    when (v) {
      is Int -> v
      is Number -> v.toInt()
      is Boolean -> if (v) 1 else 0
      is String -> v.toIntOrNull() ?: 0
      else -> 0
    }

  private fun toDouble(v: Any?): Double =
    when (v) {
      is Number -> v.toDouble()
      is Boolean -> if (v) 1.0 else 0.0
      is String -> v.toDoubleOrNull() ?: 0.0
      else -> 0.0
    }

  private fun pyStr(v: Any?): String =
    when (v) {
      null -> "None"
      true -> "True"
      false -> "False"
      is List<*> -> v.joinToString(", ", "[", "]") { pyStr(it) }
      else -> v.toString()
    }
}
