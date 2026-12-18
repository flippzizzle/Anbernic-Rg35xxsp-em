package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin Python 3 + Pygame 640x480 Runtime.
 * Executes real Python / Pygame Anbernic scripts without native .so binaries.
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
    private const val PY_JOYAXISMOTION = 1536
    private const val PY_JOYHATMOTION = 1538
    private const val PY_JOYBUTTONDOWN = 1539
    private const val PY_JOYBUTTONUP = 1540
  }

  private val frontBitmap = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
  private var displaySurface: PySurface = PySurface(SCREEN_W, SCREEN_H)
  private val terminalLines = mutableListOf<String>()
  private var hasDisplayInit = false
  private var joystickActive = false
  private var currentLine = 0

  @Volatile var isRunning: Boolean = false
    private set

  @Volatile var errorMessage: String? = null
    private set

  private val startMs = System.currentTimeMillis()
  private val eventQueue = ConcurrentLinkedQueue<PyObject>()
  private val pressedKeyCodes = mutableSetOf<Int>()
  private val pressedButtons = mutableSetOf<SpButton>()
  private val activeCallEnvs = ArrayDeque<PyEnv>()

  fun getDisplayBitmap(): Bitmap = frontBitmap

  fun stop() {
    isRunning = false
  }

  fun onButtonEvent(button: SpButton, isDown: Boolean) {
    val code = spButtonToPyKeyCode(button)
    synchronized(pressedKeyCodes) {
      if (isDown) {
        pressedKeyCodes.add(code)
        pressedButtons.add(button)
      } else {
        pressedKeyCodes.remove(code)
        pressedButtons.remove(button)
      }
    }

    val isDpad =
      button == SpButton.UP ||
        button == SpButton.DOWN ||
        button == SpButton.LEFT ||
        button == SpButton.RIGHT

    if (joystickActive) {
      if (isDpad) {
        val (hx, hy) = computeHatVector()
        eventQueue.add(
          PyObject(
            "Event",
            mutableMapOf(
              "type" to PY_JOYHATMOTION,
              "joy" to 0,
              "hat" to 0,
              "value" to mutableListOf<Any?>(hx, hy),
              "key" to code,
              "name" to button.label,
            ),
          )
        )
      } else {
        eventQueue.add(
          PyObject(
            "Event",
            mutableMapOf(
              "type" to (if (isDown) PY_JOYBUTTONDOWN else PY_JOYBUTTONUP),
              "joy" to 0,
              "button" to button.gamepadIndex,
              "key" to code,
              "name" to button.label,
            ),
          )
        )
      }
    } else {
      eventQueue.add(
        PyObject(
          "Event",
          mutableMapOf(
            "type" to (if (isDown) PY_KEYDOWN else PY_KEYUP),
            "key" to code,
            "mod" to 0,
            "unicode" to "",
            "button" to button.gamepadIndex,
            "name" to button.label,
          ),
        )
      )
    }
  }

  private fun computeHatVector(): Pair<Int, Int> {
    return synchronized(pressedKeyCodes) {
      val hx =
        (if (SpButton.RIGHT in pressedButtons) 1 else 0) -
          (if (SpButton.LEFT in pressedButtons) 1 else 0)
      val hy =
        (if (SpButton.UP in pressedButtons) 1 else 0) -
          (if (SpButton.DOWN in pressedButtons) 1 else 0)
      hx to hy
    }
  }

  /** Runs blocking in a background coroutine/thread until stopped or script exits. */
  fun runBlocking() {
    isRunning = true
    errorMessage = null
    terminalLines.clear()
    hasDisplayInit = false
    joystickActive = false
    currentLine = 0
    activeCallEnvs.clear()

    try {
      val file = resolveSafeFile(entryFile, appDir) ?: error("Python file not found: $entryFile")
      if (!file.exists()) error("Python file not found: $entryFile")
      val source = file.readText()
      val stmts = PySyntax.Parser(PySyntax.Lexer(source).tokenize()).parseModule()
      val scriptDir = file.parentFile ?: appDir
      val env = PyEnv(parent = null)
      installBuiltins(env, scriptDir, file)
      try {
        execBlock(stmts, env)
      } catch (_: ReturnSignal) {
        // Safely ignore any top-level return
      }
      if (!hasDisplayInit) {
        renderTerminalBitmap()
      }
    } catch (_: StopSignal) {
      // Normal exit via sys.exit() or pygame.quit()
    } catch (r: PyRaiseException) {
      val msg = "Line $currentLine: ${pyStr(r.pyError)}"
      errorMessage = msg
      onLog(LogLevel.ERROR, "Python error: $msg")
      renderErrorBitmap(msg)
    } catch (t: Throwable) {
      val raw = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "Runtime error"
      val msg = if (currentLine > 0) "Line $currentLine: $raw" else raw
      errorMessage = msg
      onLog(LogLevel.ERROR, "Python error: $msg")
      renderErrorBitmap(msg)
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
    val wrapped =
      msg.split('\n').flatMap { line -> if (line.length <= 64) listOf(line) else line.chunked(64) }
    wrapped.take(20).forEachIndexed { idx, chunk ->
      c.drawText(chunk, 20f, 74f + idx * 19f, p)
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
  private class PyRaiseException(val excName: String, val pyError: Any?) :
    RuntimeException("$excName: $pyError")

  internal class PyEnv(val parent: PyEnv?) {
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

  internal fun interface PyCallable {
    fun call(args: List<Any?>, kwargs: Map<String, Any?>): Any?
  }

  internal class PyClass(
    val name: String,
    val bases: List<PyClass>,
    val env: PyEnv,
  ) : PyCallable {
    fun findMethod(attr: String): Any? {
      if (env.vars.containsKey(attr)) return env.vars[attr]
      for (b in bases) {
        val found = b.findMethod(attr)
        if (found != null) return found
      }
      return null
    }

    override fun call(args: List<Any?>, kwargs: Map<String, Any?>): Any? {
      val inst = PyObject(name, mutableMapOf(), pyClass = this)
      if (PyCtypesSdl2.isCtypesStructClass(this)) {
        PyCtypesSdl2.initCtypesStructFields(this, inst, args, kwargs)
      }
      val initFn = inst.lookupAttr("__init__") as? PyCallable
      initFn?.call(args, kwargs)
      return inst
    }
  }

  internal class PyObject(
    val typeName: String,
    val fields: MutableMap<String, Any?> = mutableMapOf(),
    val pyClass: PyClass? = null,
  ) {
    fun lookupAttr(attr: String): Any? {
      if (fields.containsKey(attr)) return fields[attr]
      val clsAttr = pyClass?.findMethod(attr) ?: return null
      return when (clsAttr) {
        is PyStaticMethod -> clsAttr.fn
        is PyClassMethod -> PyCallable { a, kw -> clsAttr.fn.call(listOf(pyClass) + a, kw) }
        is PyProperty -> clsAttr.fn.call(listOf(this), emptyMap())
        is PyCallable -> PyCallable { a, kw -> clsAttr.call(listOf(this) + a, kw) }
        else -> clsAttr
      }
    }
  }

  private data class PyStaticMethod(val fn: PyCallable)
  private data class PyClassMethod(val fn: PyCallable)
  private data class PyProperty(val fn: PyCallable)

  internal class PySurface(val width: Int, val height: Int) {
    val bitmap: Bitmap =
      Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas: Canvas = Canvas(bitmap)
    var alpha: Int = 255
    var colorKey: Int? = null
  }

  internal class PyRect(var x: Float, var y: Float, var w: Float, var h: Float)

  private class PyFileHandle(
    private val file: File?,
    private val mode: String,
  ) {
    var closed = false
    private val isBinary = "b" in mode

    fun read(limit: Int? = null): Any {
      if (closed || file == null || !file.exists()) return if (isBinary) ByteArray(0) else ""
      return if (isBinary) {
        val bytes = file.readBytes()
        if (limit != null && limit >= 0 && limit < bytes.size) bytes.copyOf(limit) else bytes
      } else {
        val txt = file.readText()
        if (limit != null && limit >= 0 && limit < txt.length) txt.substring(0, limit) else txt
      }
    }

    fun readlines(): MutableList<Any?> {
      if (closed || file == null || !file.exists()) return mutableListOf()
      return file.readLines().map { "$it\n" as Any? }.toMutableList()
    }

    fun write(data: Any?): Int {
      if (closed || file == null) return 0
      file.parentFile?.mkdirs()
      return if (isBinary && data is ByteArray) {
        if ("a" in mode) file.appendBytes(data) else file.writeBytes(data)
        data.size
      } else {
        val text = data?.toString() ?: ""
        if ("a" in mode) file.appendText(text) else file.writeText(text)
        text.length
      }
    }

    fun close() {
      closed = true
    }
  }

  private fun installBuiltins(env: PyEnv, dirRoot: File, scriptFile: File? = null) {
    env.setLocal("True", true)
    env.setLocal("False", false)
    env.setLocal("None", null)
    env.setLocal("__name__", "__main__")
    env.setLocal("__file__", (scriptFile ?: File(dirRoot, entryFile)).absolutePath)

    env.setLocal("print", PyCallable { args, kwargs ->
      val sep = kwargs["sep"]?.let { pyStr(it) } ?: " "
      val line = args.joinToString(sep) { pyStr(it) }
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
        is Collection<*> -> v.size
        is Map<*, *> -> v.size
        is String -> v.length
        is PyRect -> 4
        is PyObject -> (v.lookupAttr("__len__") as? PyCallable)?.call(emptyList(), emptyMap()) ?: 0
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
        else -> {
          start = toInt(args[0]); stop = toInt(args[1])
          step = toInt(args[2]).takeIf { it != 0 } ?: 1
        }
      }
      val list = mutableListOf<Any?>()
      var i = start
      if (step > 0) while (i < stop) { list.add(i); i += step }
      else while (i > stop) { list.add(i); i += step }
      list
    })

    env.setLocal("int", PyCallable { args, _ ->
      val v = args.firstOrNull()
      val base = args.getOrNull(1)?.let { toInt(it) } ?: 10
      when (v) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is String -> {
          val trimmed = v.trim()
          if (base != 10) trimmed.removePrefix("0x").removePrefix("0b").toIntOrNull(base) ?: 0
          else trimmed.toDoubleOrNull()?.toInt() ?: 0
        }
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
    env.setLocal("min", PyCallable { args, kwargs ->
      val items = if (args.size == 1) toIterableList(args[0]) else args
      val keyFn = kwargs["key"] as? PyCallable
      if (keyFn != null) items.minByOrNull { toDouble(keyFn.call(listOf(it), emptyMap())) }
      else items.minByOrNull { toDouble(it) }
    })
    env.setLocal("max", PyCallable { args, kwargs ->
      val items = if (args.size == 1) toIterableList(args[0]) else args
      val keyFn = kwargs["key"] as? PyCallable
      if (keyFn != null) items.maxByOrNull { toDouble(keyFn.call(listOf(it), emptyMap())) }
      else items.maxByOrNull { toDouble(it) }
    })
    env.setLocal("sum", PyCallable { args, _ ->
      val items = toIterableList(args.firstOrNull())
      val startVal = args.getOrNull(1) ?: 0
      if (items.all { it is Int } && startVal is Int) {
        items.sumOf { toInt(it) } + startVal
      } else {
        items.sumOf { toDouble(it) } + toDouble(startVal)
      }
    })
    env.setLocal("round", PyCallable { args, _ ->
      val num = toDouble(args.firstOrNull())
      val ndigits = args.getOrNull(1)?.let { toInt(it) }
      if (ndigits == null || ndigits <= 0) num.roundToInt()
      else {
        val factor = 10.0.pow(ndigits)
        kotlin.math.round(num * factor) / factor
      }
    })
    env.setLocal("pow", PyCallable { args, _ -> toDouble(args.getOrNull(0)).pow(toDouble(args.getOrNull(1))) })
    env.setLocal("enumerate", PyCallable { args, _ ->
      val list = toIterableList(args.firstOrNull())
      val start = toInt(args.getOrNull(1) ?: 0)
      list.mapIndexed { idx, v -> mutableListOf<Any?>(start + idx, v) }.toMutableList()
    })
    env.setLocal("zip", PyCallable { args, _ ->
      if (args.isEmpty()) mutableListOf<Any?>()
      else {
        val lists = args.map { toIterableList(it) }
        val minLen = lists.minOfOrNull { it.size } ?: 0
        (0 until minLen).map { i -> lists.map { it[i] }.toMutableList() as Any? }.toMutableList()
      }
    })
    env.setLocal("reversed", PyCallable { args, _ ->
      toIterableList(args.firstOrNull()).reversed().toMutableList()
    })
    env.setLocal("sorted", PyCallable { args, kwargs ->
      val list = toIterableList(args.firstOrNull())
      val keyFn = kwargs["key"] as? PyCallable
      val reverse = isTruthy(kwargs["reverse"])
      val sorted =
        if (keyFn != null) {
          list.sortedBy { pyCompareKey(keyFn.call(listOf(it), emptyMap())) }
        } else {
          list.sortedBy { pyCompareKey(it) }
        }
      (if (reverse) sorted.reversed() else sorted).toMutableList()
    })
    env.setLocal("any", PyCallable { args, _ -> toIterableList(args.firstOrNull()).any { isTruthy(it) } })
    env.setLocal("all", PyCallable { args, _ -> toIterableList(args.firstOrNull()).all { isTruthy(it) } })
    env.setLocal("map", PyCallable { args, _ ->
      val fn = args.getOrNull(0) as? PyCallable ?: return@PyCallable mutableListOf<Any?>()
      toIterableList(args.getOrNull(1)).map { fn.call(listOf(it), emptyMap()) }.toMutableList()
    })
    env.setLocal("filter", PyCallable { args, _ ->
      val fn = args.getOrNull(0) as? PyCallable
      val items = toIterableList(args.getOrNull(1))
      items.filter { item ->
        if (fn != null) isTruthy(fn.call(listOf(item), emptyMap())) else isTruthy(item)
      }.toMutableList()
    })
    env.setLocal("list", PyCallable { args, _ ->
      if (args.isEmpty()) mutableListOf<Any?>() else toIterableList(args[0]).toMutableList()
    })
    env.setLocal("tuple", PyCallable { args, _ ->
      if (args.isEmpty()) mutableListOf<Any?>() else toIterableList(args[0]).toMutableList()
    })
    env.setLocal("set", PyCallable { args, _ ->
      if (args.isEmpty()) LinkedHashSet<Any?>()
      else LinkedHashSet(toIterableList(args[0]))
    })
    env.setLocal("dict", PyCallable { args, kwargs ->
      val map = mutableMapOf<Any?, Any?>()
      val first = args.firstOrNull()
      when (first) {
        is Map<*, *> -> map.putAll(first)
        is List<*> -> first.forEach { item ->
          if (item is List<*> && item.size >= 2) map[item[0]] = item[1]
        }
      }
      map.putAll(kwargs)
      map
    })
    env.setLocal("chr", PyCallable { args, _ -> toInt(args.firstOrNull()).toChar().toString() })
    env.setLocal("ord", PyCallable { args, _ -> pyStr(args.firstOrNull()).firstOrNull()?.code ?: 0 })
    env.setLocal("hex", PyCallable { args, _ -> "0x" + toInt(args.firstOrNull()).toString(16) })
    env.setLocal("isinstance", PyCallable { args, _ -> checkIsInstance(args.getOrNull(0), args.getOrNull(1)) })
    env.setLocal("hasattr", PyCallable { args, _ ->
      val o = args.getOrNull(0)
      val attr = pyStr(args.getOrNull(1))
      if (o is PyObject) o.lookupAttr(attr) != null
      else evalAttr(o, attr) != null
    })
    env.setLocal("getattr", PyCallable { args, _ ->
      val o = args.getOrNull(0)
      val attr = pyStr(args.getOrNull(1))
      val def = args.getOrNull(2)
      val res = if (o is PyObject) o.lookupAttr(attr) else evalAttr(o, attr)
      res ?: def
    })
    env.setLocal("setattr", PyCallable { args, _ ->
      val o = args.getOrNull(0)
      val attr = pyStr(args.getOrNull(1))
      val v = args.getOrNull(2)
      if (o is PyObject) o.fields[attr] = v
      null
    })
    env.setLocal("type", PyCallable { args, _ ->
      when (val v = args.firstOrNull()) {
        null -> "NoneType"
        is Boolean -> "bool"
        is Int -> "int"
        is Number -> "float"
        is String -> "str"
        is List<*> -> "list"
        is Map<*, *> -> "dict"
        is Set<*> -> "set"
        is PyObject -> v.typeName
        else -> v::class.simpleName ?: "object"
      }
    })
    env.setLocal("callable", PyCallable { args, _ ->
      val v = args.firstOrNull()
      v is PyCallable || (v is PyObject && v.lookupAttr("__call__") != null)
    })
    env.setLocal("super", PyCallable { _, _ ->
      // Resolve super() from the active function call frame and its defining class
      val frame = activeCallEnvs.lastOrNull()
      val curSelf = frame?.get("self") as? PyObject
      val curCls = (frame?.get("__this_class__") as? PyClass) ?: curSelf?.pyClass
      PyObject("super", mutableMapOf("__super_self__" to curSelf, "__super_cls__" to curCls))
    })
    env.setLocal("open", PyCallable { args, kwargs ->
      val pathArg = args.firstOrNull() ?: kwargs["file"]
      val mode = args.getOrNull(1)?.let { pyStr(it) } ?: kwargs["mode"]?.let { pyStr(it) } ?: "r"
      val rawPath = if (pathArg == null) "" else pyStr(pathArg)
      if (rawPath == "/dev/null") {
        return@PyCallable buildPyFileObject(PyFileHandle(null, mode))
      }
      if (pathArg == null || rawPath.isBlank()) {
        throw PyRaiseException("FileNotFoundError", "No such file: ${pyStr(pathArg)}")
      }
      val resolved = resolveSafeFile(rawPath, dirRoot)
        ?: throw PyRaiseException("FileNotFoundError", "No such file: $rawPath")
      if ("w" !in mode && "a" !in mode && "+" !in mode && !resolved.exists()) {
        throw PyRaiseException("FileNotFoundError", "No such file: $rawPath")
      }
      val handle = PyFileHandle(resolved, mode)
      buildPyFileObject(handle)
    })

    // Additional essential Python builtins
    env.setLocal("next", PyCallable { args, _ ->
      val items = toIterableList(args.firstOrNull())
      if (items.isNotEmpty()) items.first() else args.getOrNull(1)
    })
    env.setLocal("iter", PyCallable { args, _ -> toIterableList(args.firstOrNull()).toMutableList() })
    env.setLocal("bytes", PyCallable { args, _ ->
      when (val v = args.firstOrNull()) {
        null -> ByteArray(0)
        is ByteArray -> v.copyOf()
        is Number -> ByteArray(v.toInt().coerceIn(0, 16_000_000))
        is String -> v.toByteArray(Charsets.UTF_8)
        is List<*> -> ByteArray(v.size) { toInt(v[it]).toByte() }
        else -> pyStr(v).toByteArray(Charsets.UTF_8)
      }
    })
    env.setLocal("bytearray", PyCallable { args, _ ->
      when (val v = args.firstOrNull()) {
        null -> ByteArray(0)
        is ByteArray -> v.copyOf()
        is Number -> ByteArray(v.toInt().coerceIn(0, 16_000_000))
        is String -> v.toByteArray(Charsets.UTF_8)
        is List<*> -> ByteArray(v.size) { toInt(v[it]).toByte() }
        else -> ByteArray(0)
      }
    })
    env.setLocal("memoryview", PyCallable { args, _ -> args.firstOrNull() })
    env.setLocal("id", PyCallable { args, _ -> System.identityHashCode(args.firstOrNull()) })
    env.setLocal("hash", PyCallable { args, _ -> args.firstOrNull()?.hashCode() ?: 0 })
    env.setLocal("repr", PyCallable { args, _ -> pyStr(args.firstOrNull()) })
    env.setLocal("divmod", PyCallable { args, _ ->
      val a = toInt(args.getOrNull(0)); val b = toInt(args.getOrNull(1)).takeIf { it != 0 } ?: 1
      mutableListOf<Any?>(Math.floorDiv(a, b), Math.floorMod(a, b))
    })
    env.setLocal("bin", PyCallable { args, _ -> "0b" + toInt(args.firstOrNull()).toString(2) })
    env.setLocal("oct", PyCallable { args, _ -> "0o" + toInt(args.firstOrNull()).toString(8) })
    env.setLocal("object", PyClass("object", emptyList(), PyEnv(null)))
    env.setLocal("issubclass", PyCallable { args, _ ->
      val sub = args.getOrNull(0) as? PyClass
      val sup = args.getOrNull(1) as? PyClass
      if (sub == null || sup == null) false
      else {
        var found = false
        val q = ArrayDeque<PyClass>().apply { addLast(sub) }
        while (q.isNotEmpty()) {
          val cur = q.removeFirst()
          if (cur === sup) { found = true; break }
          q.addAll(cur.bases)
        }
        found
      }
    })
    env.setLocal("vars", PyCallable { args, _ -> (args.firstOrNull() as? PyObject)?.fields ?: env.vars })
    env.setLocal("dir", PyCallable { args, _ -> (args.firstOrNull() as? PyObject)?.fields?.keys?.toMutableList() ?: env.vars.keys.toMutableList() })
    env.setLocal("globals", PyCallable { _, _ -> env.vars })
    env.setLocal("locals", PyCallable { _, _ -> activeCallEnvs.lastOrNull()?.vars ?: env.vars })
    env.setLocal("input", PyCallable { _, _ -> "" })

    // Built-in Exception & Decorator helpers
    for (excName in listOf("Exception", "BaseException", "ValueError", "TypeError", "KeyError", "IndexError", "AttributeError", "ImportError", "ModuleNotFoundError", "FileNotFoundError", "RuntimeError", "OSError", "ZeroDivisionError", "StopIteration", "NameError")) {
      env.setLocal(excName, PyCallable { args, _ -> pyStr(args.firstOrNull() ?: excName) })
    }
    env.setLocal("staticmethod", PyCallable { args, _ ->
      (args.firstOrNull() as? PyCallable)?.let { PyStaticMethod(it) }
    })
    env.setLocal("classmethod", PyCallable { args, _ ->
      (args.firstOrNull() as? PyCallable)?.let { PyClassMethod(it) }
    })
    env.setLocal("property", PyCallable { args, _ ->
      (args.firstOrNull() as? PyCallable)?.let { PyProperty(it) }
    })
    env.setLocal("dataclass", PyCallable { args, _ -> args.firstOrNull() })

    // Modules cache
    val modules = mutableMapOf<String, PyObject>()
    modules["math"] = buildMathModule()
    modules["random"] = buildRandomModule()
    modules["time"] = buildTimeModule()
    modules["datetime"] = buildDatetimeModule()
    modules["sys"] = buildSysModule()
    modules["os"] = buildOsModule(dirRoot)
    modules["os.path"] = modules["os"]!!.fields["path"] as PyObject
    modules["json"] = buildJsonModule()
    modules["pathlib"] = buildPathlibModule(dirRoot)
    modules["copy"] = buildCopyModule()
    modules["re"] = buildReModule()
    modules["collections"] = buildCollectionsModule()
    modules["dataclasses"] = PyObject("module", mutableMapOf("dataclass" to env.get("dataclass"), "field" to PyCallable { _, kw -> kw["default"] }))
    modules["typing"] = buildTypingModule()
    modules.putAll(buildExtraStdlibModules(dirRoot))

    // Native Anbernic ctypes + SDL2 / TTF / IMG / Mix bridge
    val sdlModules = PyCtypesSdl2.buildModules(
      runtime = this,
      dirRoot = dirRoot,
      resolveFile = { p, b -> resolveSafeFile(p, b) },
      toInt = { toInt(it) },
      toDouble = { toDouble(it) },
      pyStr = { pyStr(it) },
      isTruthy = { isTruthy(it) },
      toIterableList = { toIterableList(it) },
      onPresent = { surf ->
        hasDisplayInit = true
        if (surf.width == displaySurface.width && surf.height == displaySurface.height) {
          copySurfaceToFront(surf)
        } else {
          synchronized(frontBitmap) {
            val c = Canvas(frontBitmap)
            c.drawColor(Color.BLACK)
            val dst = RectF(0f, 0f, frontBitmap.width.toFloat(), frontBitmap.height.toFloat())
            c.drawBitmap(surf.bitmap, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
          }
        }
      },
      isRunning = { isRunning },
      stopSignal = { throw StopSignal() },
      pollHardwareEvent = { eventQueue.poll() },
      getTicksMs = { System.currentTimeMillis() - startMs },
      getHatVector = { computeHatVector() },
      isButtonDown = { btn -> isKeyDown(spButtonToPyKeyCode(btn)) },
      onLog = onLog,
    )
    modules.putAll(sdlModules)

    val pygameMod = buildPygameModule(dirRoot)
    modules["pygame"] = pygameMod
    modules["pygame.locals"] = pygameMod
    for (subName in listOf("display", "time", "event", "key", "mouse", "draw", "font", "image", "transform", "mixer", "joystick", "sprite")) {
      (pygameMod.fields[subName] as? PyObject)?.let { modules["pygame.$subName"] = it }
    }
    env.setLocal("__modules__", modules)
    env.setLocal("__dirRoot__", dirRoot)
  }

  private fun buildPyFileObject(handle: PyFileHandle): PyObject {
    lateinit var fileObj: PyObject
    fileObj = PyObject("TextIOWrapper", mutableMapOf(
      "read" to PyCallable { a, _ -> handle.read(a.firstOrNull()?.let { toInt(it) }) },
      "readline" to PyCallable { _, _ -> handle.readlines().firstOrNull() ?: "" },
      "readlines" to PyCallable { _, _ -> handle.readlines() },
      "write" to PyCallable { a, _ -> handle.write(a.firstOrNull()) },
      "writelines" to PyCallable { a, _ ->
        toIterableList(a.firstOrNull()).forEach { handle.write(it) }
        null
      },
      "flush" to PyCallable { _, _ -> null },
      "seek" to PyCallable { _, _ -> 0 },
      "tell" to PyCallable { _, _ -> 0 },
      "close" to PyCallable { _, _ -> handle.close(); null },
      "__enter__" to PyCallable { _, _ -> fileObj },
      "__exit__" to PyCallable { _, _ -> handle.close(); false },
      "__raw__" to handle,
    ))
    return fileObj
  }

  private fun buildMathModule() = PyObject("module", mutableMapOf(
    "pi" to PI,
    "e" to Math.E,
    "tau" to 2.0 * PI,
    "inf" to Double.POSITIVE_INFINITY,
    "sin" to PyCallable { a, _ -> sin(toDouble(a[0])) },
    "cos" to PyCallable { a, _ -> cos(toDouble(a[0])) },
    "tan" to PyCallable { a, _ -> kotlin.math.tan(toDouble(a[0])) },
    "atan2" to PyCallable { a, _ -> atan2(toDouble(a[0]), toDouble(a[1])) },
    "sqrt" to PyCallable { a, _ -> sqrt(toDouble(a[0])) },
    "hypot" to PyCallable { a, _ -> hypot(toDouble(a[0]), toDouble(a[1])) },
    "floor" to PyCallable { a, _ -> floor(toDouble(a[0])).toInt() },
    "ceil" to PyCallable { a, _ -> ceil(toDouble(a[0])).toInt() },
    "fabs" to PyCallable { a, _ -> abs(toDouble(a[0])) },
    "pow" to PyCallable { a, _ -> toDouble(a[0]).pow(toDouble(a[1])) },
    "log" to PyCallable { a, _ -> ln(toDouble(a[0])) },
    "log10" to PyCallable { a, _ -> log10(toDouble(a[0])) },
    "degrees" to PyCallable { a, _ -> Math.toDegrees(toDouble(a[0])) },
    "radians" to PyCallable { a, _ -> Math.toRadians(toDouble(a[0])) },
    "clamp" to PyCallable { a, _ -> toDouble(a[0]).coerceIn(toDouble(a[1]), toDouble(a[2])) },
  ))

  private fun buildRandomModule(): PyObject {
    var rng: Random = Random.Default
    return PyObject("module", mutableMapOf(
      "seed" to PyCallable { a, _ ->
        val s = a.firstOrNull()
        rng = if (s == null) Random.Default else Random(toInt(s))
        null
      },
      "randint" to PyCallable { a, _ ->
        val lo = toInt(a[0]); val hi = toInt(a[1]).coerceAtLeast(lo)
        rng.nextInt(lo, hi + 1)
      },
      "randrange" to PyCallable { a, _ ->
        val start: Int; val stop: Int
        if (a.size == 1) { start = 0; stop = toInt(a[0]).coerceAtLeast(1) }
        else { start = toInt(a[0]); stop = toInt(a[1]).coerceAtLeast(start + 1) }
        rng.nextInt(start, stop)
      },
      "random" to PyCallable { _, _ -> rng.nextDouble() },
      "uniform" to PyCallable { a, _ ->
        val lo = toDouble(a[0]); val hi = toDouble(a[1])
        lo + rng.nextDouble() * (hi - lo)
      },
      "choice" to PyCallable { a, _ ->
        val list = toIterableList(a.firstOrNull())
        if (list.isEmpty()) null else list[rng.nextInt(list.size)]
      },
      "choices" to PyCallable { a, kw ->
        val list = toIterableList(a.firstOrNull())
        val k = toInt(kw["k"] ?: a.getOrNull(1) ?: 1)
        if (list.isEmpty()) mutableListOf<Any?>()
        else (0 until k).map { list[rng.nextInt(list.size)] }.toMutableList()
      },
      "sample" to PyCallable { a, _ ->
        val list = toIterableList(a.firstOrNull()).shuffled(rng)
        val k = toInt(a.getOrNull(1) ?: 1).coerceIn(0, list.size)
        list.take(k).toMutableList()
      },
      "shuffle" to PyCallable { a, _ ->
        @Suppress("UNCHECKED_CAST")
        val list = a.firstOrNull() as? MutableList<Any?>
        list?.shuffle(rng)
        null
      },
    ))
  }

  private fun buildTimeModule() = PyObject("module", mutableMapOf(
    "time" to PyCallable { _, _ -> System.currentTimeMillis() / 1000.0 },
    "monotonic" to PyCallable { _, _ -> System.nanoTime() / 1_000_000_000.0 },
    "perf_counter" to PyCallable { _, _ -> System.nanoTime() / 1_000_000_000.0 },
    "sleep" to PyCallable { a, _ ->
      val ms = (toDouble(a.firstOrNull()) * 1000.0).toLong().coerceIn(0L, 5000L)
      if (ms > 0 && isRunning) Thread.sleep(ms)
      null
    },
  ))

  private fun buildDatetimeModule(): PyObject {
    val datetimeCls = PyObject("class", mutableMapOf(
      "now" to PyCallable { _, _ ->
        val cal = java.util.Calendar.getInstance()
        PyObject("datetime", mutableMapOf(
          "year" to cal.get(java.util.Calendar.YEAR),
          "month" to cal.get(java.util.Calendar.MONTH) + 1,
          "day" to cal.get(java.util.Calendar.DAY_OF_MONTH),
          "hour" to cal.get(java.util.Calendar.HOUR_OF_DAY),
          "minute" to cal.get(java.util.Calendar.MINUTE),
          "second" to cal.get(java.util.Calendar.SECOND),
          "strftime" to PyCallable { a, _ ->
            val fmt = pyStr(a.firstOrNull())
              .replace("%Y", "%04d".format(cal.get(java.util.Calendar.YEAR)))
              .replace("%m", "%02d".format(cal.get(java.util.Calendar.MONTH) + 1))
              .replace("%d", "%02d".format(cal.get(java.util.Calendar.DAY_OF_MONTH)))
              .replace("%H", "%02d".format(cal.get(java.util.Calendar.HOUR_OF_DAY)))
              .replace("%M", "%02d".format(cal.get(java.util.Calendar.MINUTE)))
              .replace("%S", "%02d".format(cal.get(java.util.Calendar.SECOND)))
            fmt
          }
        ))
      }
    ))
    return PyObject("module", mutableMapOf("datetime" to datetimeCls))
  }

  private fun buildSysModule() = PyObject("module", mutableMapOf(
    "exit" to PyCallable { _, _ -> throw StopSignal() },
    "argv" to mutableListOf<Any?>(entryFile),
    "platform" to "linux",
    "version" to "3.11.0",
    "path" to mutableListOf<Any?>(appDir.absolutePath),
  ))

  private fun buildOsModule(dirRoot: File): PyObject {
    val pathObj = PyObject("module", mutableMapOf(
      "join" to PyCallable { a, _ ->
        var acc = ""
        for (raw in a) {
          val part = pyStr(raw)
          if (part.isEmpty()) continue
          acc =
            when {
              part.startsWith("/") -> part
              acc.isEmpty() -> part
              acc.endsWith("/") -> acc + part
              else -> "$acc/$part"
            }
        }
        acc
      },
      "exists" to PyCallable { a, _ -> resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.exists() == true },
      "isfile" to PyCallable { a, _ -> resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.isFile == true },
      "isdir" to PyCallable { a, _ -> resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.isDirectory == true },
      "isabs" to PyCallable { a, _ -> pyStr(a.firstOrNull()).startsWith("/") },
      "dirname" to PyCallable { a, _ -> File(pyStr(a.firstOrNull())).parent ?: "" },
      "basename" to PyCallable { a, _ -> File(pyStr(a.firstOrNull())).name },
      "abspath" to PyCallable { a, _ -> (resolveSafeFile(pyStr(a.firstOrNull()), dirRoot) ?: dirRoot).absolutePath },
      "realpath" to PyCallable { a, _ -> (resolveSafeFile(pyStr(a.firstOrNull()), dirRoot) ?: dirRoot).canonicalPath },
      "normpath" to PyCallable { a, _ -> File(pyStr(a.firstOrNull())).normalize().path },
      "expanduser" to PyCallable { a, _ ->
        val p = pyStr(a.firstOrNull())
        if (p == "~") dirRoot.absolutePath else if (p.startsWith("~/")) "${dirRoot.absolutePath}/${p.drop(2)}" else p
      },
      "getsize" to PyCallable { a, _ -> resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.length()?.toInt() ?: 0 },
      "getmtime" to PyCallable { a, _ -> (resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.lastModified() ?: 0L) / 1000.0 },
      "split" to PyCallable { a, _ ->
        val f = File(pyStr(a.firstOrNull()))
        mutableListOf<Any?>(f.parent ?: "", f.name)
      },
      "splitext" to PyCallable { a, _ ->
        val p = pyStr(a.firstOrNull())
        val dot = p.lastIndexOf('.')
        val slash = p.lastIndexOf('/')
        if (dot > slash) mutableListOf<Any?>(p.substring(0, dot), p.substring(dot))
        else mutableListOf<Any?>(p, "")
      },
      "relpath" to PyCallable { a, _ ->
        val target = resolveSafeFile(pyStr(a.getOrNull(0)), dirRoot) ?: dirRoot
        val start = a.getOrNull(1)?.let { resolveSafeFile(pyStr(it), dirRoot) } ?: dirRoot
        runCatching { target.relativeTo(start).path }.getOrDefault(target.name)
      },
    ))
    return PyObject("module", mutableMapOf(
      "path" to pathObj,
      "getcwd" to PyCallable { _, _ -> dirRoot.absolutePath },
      "chdir" to PyCallable { _, _ -> null },
      "listdir" to PyCallable { a, _ ->
        val target = a.firstOrNull()?.let { resolveSafeFile(pyStr(it), dirRoot) } ?: dirRoot
        (target.list()?.toList() ?: emptyList()).map { it as Any? }.toMutableList()
      },
      "makedirs" to PyCallable { a, _ ->
        resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.mkdirs()
        null
      },
      "mkdir" to PyCallable { a, _ ->
        resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.mkdirs()
        null
      },
      "remove" to PyCallable { a, _ ->
        resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.delete()
        null
      },
      "unlink" to PyCallable { a, _ ->
        resolveSafeFile(pyStr(a.firstOrNull()), dirRoot)?.delete()
        null
      },
      "replace" to PyCallable { a, _ ->
        val src = resolveSafeFile(pyStr(a.getOrNull(0)), dirRoot)
        val dst = resolveSafeFile(pyStr(a.getOrNull(1)), dirRoot)
        if (src != null && dst != null && src.exists()) src.renameTo(dst)
        null
      },
      "rename" to PyCallable { a, _ ->
        val src = resolveSafeFile(pyStr(a.getOrNull(0)), dirRoot)
        val dst = resolveSafeFile(pyStr(a.getOrNull(1)), dirRoot)
        if (src != null && dst != null && src.exists()) src.renameTo(dst)
        null
      },
      "getenv" to PyCallable { a, _ ->
        val key = pyStr(a.firstOrNull())
        when (key) {
          "HOME" -> dirRoot.absolutePath
          "SDL_VIDEODRIVER" -> "android"
          else -> a.getOrNull(1)
        }
      },
      "environ" to mutableMapOf<Any?, Any?>("SDL_VIDEODRIVER" to "android", "HOME" to dirRoot.absolutePath),
      "sep" to "/",
      "linesep" to "\n",
      "devnull" to "/dev/null",
      "name" to "posix",
    ))
  }

  private fun buildExtraStdlibModules(dirRoot: File): Map<String, PyObject> {
    val structMod = PyObject("module", mutableMapOf(
      "pack" to PyCallable { a, _ ->
        val fmt = pyStr(a.firstOrNull()).trimStart('<', '>', '=', '!', '@')
        val vals = a.drop(1)
        val out = java.io.ByteArrayOutputStream()
        val bo = if (pyStr(a.firstOrNull()).startsWith(">")) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN
        var idx = 0
        for (c in fmt) {
          when (c) {
            'i', 'I', 'l', 'L' -> out.write(java.nio.ByteBuffer.allocate(4).order(bo).putInt(toInt(vals.getOrNull(idx++))).array())
            'h', 'H' -> out.write(java.nio.ByteBuffer.allocate(2).order(bo).putShort(toInt(vals.getOrNull(idx++)).toShort()).array())
            'b', 'B', '?' -> out.write(byteArrayOf(toInt(vals.getOrNull(idx++)).toByte()))
            'f' -> out.write(java.nio.ByteBuffer.allocate(4).order(bo).putFloat(toDouble(vals.getOrNull(idx++)).toFloat()).array())
            'd' -> out.write(java.nio.ByteBuffer.allocate(8).order(bo).putDouble(toDouble(vals.getOrNull(idx++))).array())
          }
        }
        out.toByteArray()
      },
      "unpack" to PyCallable { a, _ ->
        val rawFmt = pyStr(a.getOrNull(0))
        val bo = if (rawFmt.startsWith(">")) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN
        val fmt = rawFmt.trimStart('<', '>', '=', '!', '@')
        val bytes = when (val b = a.getOrNull(1)) {
          is ByteArray -> b
          is String -> b.toByteArray(Charsets.ISO_8859_1)
          else -> ByteArray(0)
        }
        val bb = java.nio.ByteBuffer.wrap(bytes).order(bo)
        val res = mutableListOf<Any?>()
        for (c in fmt) {
          when (c) {
            'i', 'l' -> if (bb.remaining() >= 4) res.add(bb.int)
            'I', 'L' -> if (bb.remaining() >= 4) res.add(bb.int)
            'h', 'H' -> if (bb.remaining() >= 2) res.add(bb.short.toInt())
            'b', 'B' -> if (bb.remaining() >= 1) res.add(bb.get().toInt() and 0xFF)
            'f' -> if (bb.remaining() >= 4) res.add(bb.float.toDouble())
            'd' -> if (bb.remaining() >= 8) res.add(bb.double)
          }
        }
        res
      },
      "unpack_from" to PyCallable { a, _ ->
        val rawFmt = pyStr(a.getOrNull(0))
        val bo = if (rawFmt.startsWith(">")) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN
        val fmt = rawFmt.trimStart('<', '>', '=', '!', '@')
        val bytes = when (val b = a.getOrNull(1)) {
          is ByteArray -> b
          is String -> b.toByteArray(Charsets.ISO_8859_1)
          else -> ByteArray(0)
        }
        val off = toInt(a.getOrNull(2)).coerceIn(0, bytes.size)
        val bb = java.nio.ByteBuffer.wrap(bytes, off, bytes.size - off).order(bo)
        val res = mutableListOf<Any?>()
        for (c in fmt) {
          when (c) {
            'i', 'I', 'l', 'L' -> if (bb.remaining() >= 4) res.add(bb.int)
            'h', 'H' -> if (bb.remaining() >= 2) res.add(bb.short.toInt())
            'b', 'B' -> if (bb.remaining() >= 1) res.add(bb.get().toInt() and 0xFF)
            'f' -> if (bb.remaining() >= 4) res.add(bb.float.toDouble())
            'd' -> if (bb.remaining() >= 8) res.add(bb.double)
          }
        }
        res
      },
      "calcsize" to PyCallable { a, _ ->
        val fmt = pyStr(a.firstOrNull()).trimStart('<', '>', '=', '!', '@')
        fmt.sumOf {
          when (it) {
            'i', 'I', 'l', 'L', 'f' -> 4
            'h', 'H' -> 2
            'd', 'q', 'Q' -> 8
            'b', 'B', 'c', 's', '?' -> 1
            else -> 0
          }
        }
      },
    ))
    val noopObj = PyObject("stub")
    val noopFn = PyCallable { _, _ -> null }
    val arrayMod = PyObject("module", mutableMapOf(
      "array" to PyCallable { a, _ ->
        val init = a.getOrNull(1)
        if (init is List<*>) init.toMutableList() else mutableListOf<Any?>()
      },
    ))
    val globMod = PyObject("module", mutableMapOf(
      "glob" to PyCallable { a, _ ->
        val pat = pyStr(a.firstOrNull()).replace("*", ".*").replace("?", ".")
        val regex = Regex(pat.substringAfterLast('/'))
        val base = File(pat.substringBeforeLast('/', "").ifBlank { dirRoot.absolutePath })
        val resolved = resolveSafeFile(base.path, dirRoot) ?: dirRoot
        resolved.listFiles()?.filter { regex.matches(it.name) }?.map { it.absolutePath as Any? }?.toMutableList()
          ?: mutableListOf<Any?>()
      },
    ))
    val functoolsMod = PyObject("module", mutableMapOf(
      "lru_cache" to PyCallable { _, _ -> PyCallable { a, _ -> a.firstOrNull() } },
      "wraps" to PyCallable { _, _ -> PyCallable { a, _ -> a.firstOrNull() } },
      "partial" to PyCallable { a, kw ->
        val fn = a.firstOrNull() as? PyCallable
        val bound = a.drop(1)
        PyCallable { rest, rkw -> fn?.call(bound + rest, kw + rkw) }
      },
      "reduce" to PyCallable { a, _ ->
        val fn = a.getOrNull(0) as? PyCallable
        val items = toIterableList(a.getOrNull(1))
        if (items.isEmpty() || fn == null) a.getOrNull(2)
        else {
          var acc = a.getOrNull(2) ?: items.first()
          val startIdx = if (a.size >= 3) 0 else 1
          for (i in startIdx until items.size) acc = fn.call(listOf(acc, items[i]), emptyMap())
          acc
        }
      },
    ))
    val enumClass = PyClass("Enum", emptyList(), PyEnv(null))
    val platformMod = PyObject("module", mutableMapOf(
      "system" to PyCallable { _, _ -> "Linux" },
      "machine" to PyCallable { _, _ -> "aarch64" },
      "release" to PyCallable { _, _ -> "4.9.170" },
      "python_version" to PyCallable { _, _ -> "3.11.0" },
    ))
    val base64Mod = PyObject("module", mutableMapOf(
      "b64encode" to PyCallable { a, _ ->
        val bytes = (a.firstOrNull() as? ByteArray) ?: pyStr(a.firstOrNull()).toByteArray()
        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP).toByteArray()
      },
      "b64decode" to PyCallable { a, _ ->
        val s = (a.firstOrNull() as? ByteArray)?.let { String(it) } ?: pyStr(a.firstOrNull())
        android.util.Base64.decode(s, android.util.Base64.DEFAULT)
      },
    ))
    val textwrapMod = PyObject("module", mutableMapOf(
      "wrap" to PyCallable { a, _ ->
        val text = pyStr(a.getOrNull(0))
        val width = toInt(a.getOrNull(1) ?: 70).coerceAtLeast(1)
        val out = mutableListOf<Any?>()
        var cur = ""
        for (word in text.split(Regex("\\s+"))) {
          if (cur.isEmpty()) cur = word
          else if (cur.length + 1 + word.length <= width) cur += " $word"
          else { out.add(cur); cur = word }
        }
        if (cur.isNotEmpty()) out.add(cur)
        out
      },
    ))
    val contextlibMod = PyObject("module", mutableMapOf(
      "contextmanager" to PyCallable { a, _ -> a.firstOrNull() },
      "suppress" to PyCallable { _, _ ->
        PyObject("suppress", mutableMapOf("__enter__" to noopFn, "__exit__" to PyCallable { _, _ -> true }))
      },
    ))
    val loggingMod = PyObject("module", mutableMapOf(
      "basicConfig" to noopFn,
      "getLogger" to PyCallable { _, _ ->
        PyObject("Logger", mutableMapOf("info" to noopFn, "warning" to noopFn, "error" to noopFn, "debug" to noopFn))
      },
      "info" to noopFn, "warning" to noopFn, "error" to noopFn, "debug" to noopFn,
      "INFO" to 20, "DEBUG" to 10, "WARNING" to 30, "ERROR" to 40,
    ))
    val ioMod = PyObject("module", mutableMapOf(
      "StringIO" to PyCallable { a, _ ->
        val sb = StringBuilder(pyStr(a.firstOrNull() ?: ""))
        PyObject("StringIO", mutableMapOf(
          "write" to PyCallable { w, _ -> val s = pyStr(w.firstOrNull()); sb.append(s); s.length },
          "getvalue" to PyCallable { _, _ -> sb.toString() },
          "read" to PyCallable { _, _ -> sb.toString() },
          "close" to noopFn,
        ))
      },
      "BytesIO" to PyCallable { a, _ ->
        val baos = java.io.ByteArrayOutputStream()
        (a.firstOrNull() as? ByteArray)?.let { baos.write(it) }
        PyObject("BytesIO", mutableMapOf(
          "write" to PyCallable { w, _ ->
            val bytes = (w.firstOrNull() as? ByteArray) ?: pyStr(w.firstOrNull()).toByteArray()
            baos.write(bytes); bytes.size
          },
          "getvalue" to PyCallable { _, _ -> baos.toByteArray() },
          "read" to PyCallable { _, _ -> baos.toByteArray() },
          "close" to noopFn,
        ))
      },
    ))
    val itertoolsMod = PyObject("module", mutableMapOf(
      "chain" to PyCallable { a, _ -> a.flatMap { toIterableList(it) }.toMutableList() },
      "product" to PyCallable { a, _ ->
        var acc = mutableListOf<MutableList<Any?>>(mutableListOf())
        for (seq in a) {
          val next = mutableListOf<MutableList<Any?>>()
          for (prefix in acc) for (item in toIterableList(seq)) next.add((prefix + item).toMutableList())
          acc = next
        }
        acc.map { it as Any? }.toMutableList()
      },
      "islice" to PyCallable { a, _ ->
        val items = toIterableList(a.getOrNull(0))
        val stop = toInt(a.getOrNull(1) ?: items.size).coerceIn(0, items.size)
        items.take(stop).toMutableList()
      },
    ))
    val stringMod = PyObject("module", mutableMapOf(
      "ascii_lowercase" to "abcdefghijklmnopqrstuvwxyz",
      "ascii_uppercase" to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
      "ascii_letters" to "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ",
      "digits" to "0123456789",
      "whitespace" to " \t\n\r",
    ))
    val tracebackMod = PyObject("module", mutableMapOf("format_exc" to PyCallable { _, _ -> "" }, "print_exc" to noopFn))
    val atexitMod = PyObject("module", mutableMapOf("register" to noopFn))
    val gcMod = PyObject("module", mutableMapOf("collect" to noopFn))
    val signalMod = PyObject("module", mutableMapOf("signal" to noopFn, "SIGINT" to 2, "SIGTERM" to 15, "SIG_IGN" to 1, "SIG_DFL" to 0))
    val warningsMod = PyObject("module", mutableMapOf("filterwarnings" to noopFn, "warn" to noopFn))
    val shutilMod = PyObject("module", mutableMapOf(
      "copy" to noopFn, "copy2" to noopFn, "rmtree" to noopFn,
      "which" to PyCallable { _, _ -> null },
    ))
    val codecsMod = PyObject("module", mutableMapOf("open" to noopFn))
    val abcMod = PyObject("module", mutableMapOf("ABC" to PyClass("ABC", emptyList(), PyEnv(null)), "abstractmethod" to PyCallable { a, _ -> a.firstOrNull() }))
    val threadingMod = PyObject("module", mutableMapOf(
      "Lock" to PyCallable { _, _ -> PyObject("Lock", mutableMapOf("acquire" to noopFn, "release" to noopFn, "__enter__" to noopFn, "__exit__" to noopFn)) },
      "Event" to PyCallable { _, _ -> PyObject("Event", mutableMapOf("set" to noopFn, "clear" to noopFn, "is_set" to PyCallable { _, _ -> false }, "wait" to PyCallable { _, _ -> false })) },
    ))
    val subprocessMod = PyObject("module", mutableMapOf(
      "run" to PyCallable { _, _ -> PyObject("CompletedProcess", mutableMapOf("returncode" to 0, "stdout" to "", "stderr" to "")) },
      "check_output" to PyCallable { _, _ -> ByteArray(0) },
      "Popen" to PyCallable { _, _ -> noopObj },
      "PIPE" to -1, "DEVNULL" to -3,
    ))
    val bisectMod = PyObject("module", mutableMapOf(
      "bisect_left" to PyCallable { a, _ ->
        val list = toIterableList(a.getOrNull(0)); val x = toDouble(a.getOrNull(1))
        list.indexOfFirst { toDouble(it) >= x }.let { if (it < 0) list.size else it }
      },
      "bisect_right" to PyCallable { a, _ ->
        val list = toIterableList(a.getOrNull(0)); val x = toDouble(a.getOrNull(1))
        list.indexOfFirst { toDouble(it) > x }.let { if (it < 0) list.size else it }
      },
    ))
    val operatorMod = PyObject("module", mutableMapOf(
      "itemgetter" to PyCallable { a, _ ->
        val idx = a.firstOrNull()
        PyCallable { objArgs, _ -> evalIndex(objArgs.firstOrNull(), idx) }
      },
      "attrgetter" to PyCallable { a, _ ->
        val attr = pyStr(a.firstOrNull())
        PyCallable { objArgs, _ -> evalAttr(objArgs.firstOrNull(), attr) }
      },
    ))

    return mapOf(
      "struct" to structMod,
      "array" to arrayMod,
      "glob" to globMod,
      "functools" to functoolsMod,
      "itertools" to itertoolsMod,
      "enum" to PyObject("module", mutableMapOf("Enum" to enumClass, "IntEnum" to enumClass, "auto" to PyCallable { _, _ -> 0 })),
      "platform" to platformMod,
      "base64" to base64Mod,
      "textwrap" to textwrapMod,
      "contextlib" to contextlibMod,
      "logging" to loggingMod,
      "io" to ioMod,
      "string" to stringMod,
      "traceback" to tracebackMod,
      "atexit" to atexitMod,
      "gc" to gcMod,
      "signal" to signalMod,
      "warnings" to warningsMod,
      "shutil" to shutilMod,
      "codecs" to codecsMod,
      "abc" to abcMod,
      "threading" to threadingMod,
      "subprocess" to subprocessMod,
      "bisect" to bisectMod,
      "operator" to operatorMod,
    )
  }

  private fun buildJsonModule() = PyObject("module", mutableMapOf(
    "loads" to PyCallable { a, _ -> jsonStringToPy(pyStr(a.firstOrNull())) },
    "dumps" to PyCallable { a, _ -> pyToJsonString(a.firstOrNull()) },
    "load" to PyCallable { a, _ ->
      val fObj = a.firstOrNull() as? PyObject
      val handle = fObj?.fields?.get("__raw__") as? PyFileHandle
      val raw = handle?.read()
      jsonStringToPy(if (raw is ByteArray) String(raw, Charsets.UTF_8) else raw?.toString() ?: "{}")
    },
    "dump" to PyCallable { a, _ ->
      val data = a.getOrNull(0)
      val fObj = a.getOrNull(1) as? PyObject
      val handle = fObj?.fields?.get("__raw__") as? PyFileHandle
      handle?.write(pyToJsonString(data))
      null
    },
  ))

  private fun buildPathlibModule(dirRoot: File): PyObject {
    fun makePath(raw: String): PyObject {
      val resolved = resolveSafeFile(raw, dirRoot) ?: File(dirRoot, raw)
      return lazyPath(resolved.absolutePath, dirRoot)
    }
    return PyObject("module", mutableMapOf(
      "Path" to PyCallable { a, _ -> makePath(pyStr(a.firstOrNull() ?: ".")) }
    ))
  }

  private fun lazyPath(path: String, dirRoot: File): PyObject {
    val f = resolveSafeFile(path, dirRoot) ?: File(path)
    return PyObject("Path", mutableMapOf(
      "_path" to f.absolutePath,
      "_dir_root" to dirRoot,
      "exists" to PyCallable { _, _ -> f.exists() },
      "is_file" to PyCallable { _, _ -> f.isFile },
      "is_dir" to PyCallable { _, _ -> f.isDirectory },
      "mkdir" to PyCallable { _, _ -> f.mkdirs(); null },
      "read_text" to PyCallable { _, _ -> if (f.exists()) f.readText() else "" },
      "read_bytes" to PyCallable { _, _ -> if (f.exists()) f.readBytes() else ByteArray(0) },
      "write_text" to PyCallable { w, _ -> f.parentFile?.mkdirs(); f.writeText(pyStr(w.firstOrNull())); null },
      "write_bytes" to PyCallable { w, _ ->
        f.parentFile?.mkdirs()
        val b = (w.firstOrNull() as? ByteArray) ?: pyStr(w.firstOrNull()).toByteArray()
        f.writeBytes(b); null
      },
      "name" to f.name,
      "stem" to f.nameWithoutExtension,
      "suffix" to if (f.extension.isEmpty()) "" else ".${f.extension}",
      "with_suffix" to PyCallable { a, _ ->
        val s = pyStr(a.firstOrNull())
        val base = f.parent?.let { File(it, f.nameWithoutExtension + s) } ?: File(f.nameWithoutExtension + s)
        lazyPath(base.path, dirRoot)
      },
      "with_name" to PyCallable { a, _ ->
        val n = pyStr(a.firstOrNull())
        val base = f.parent?.let { File(it, n) } ?: File(n)
        lazyPath(base.path, dirRoot)
      },
      "resolve" to PyCallable { _, _ -> lazyPath(f.canonicalPath, dirRoot) },
      "absolute" to PyCallable { _, _ -> lazyPath(f.absolutePath, dirRoot) },
      "__div__" to PyCallable { a, _ -> lazyPath(File(f, pyStr(a.firstOrNull())).path, dirRoot) },
      "__str__" to PyCallable { _, _ -> f.absolutePath },
    ))
  }

  private fun buildCopyModule(): PyObject {
    fun deepCopy(v: Any?): Any? =
      when (v) {
        is List<*> -> v.map { deepCopy(it) }.toMutableList()
        is Map<*, *> -> v.entries.associate { (k, vl) -> deepCopy(k) to deepCopy(vl) }.toMutableMap()
        is Set<*> -> LinkedHashSet(v.map { deepCopy(it) })
        is PyRect -> PyRect(v.x, v.y, v.w, v.h)
        is PyObject -> PyObject(v.typeName, v.fields.mapValues { (_, vl) -> deepCopy(vl) }.toMutableMap(), v.pyClass)
        else -> v
      }
    return PyObject("module", mutableMapOf(
      "copy" to PyCallable { a, _ ->
        when (val v = a.firstOrNull()) {
          is List<*> -> v.toMutableList()
          is Map<*, *> -> v.toMutableMap()
          is PyRect -> PyRect(v.x, v.y, v.w, v.h)
          else -> v
        }
      },
      "deepcopy" to PyCallable { a, _ -> deepCopy(a.firstOrNull()) },
    ))
  }

  private fun buildReModule() = PyObject("module", mutableMapOf(
    "search" to PyCallable { a, _ ->
      val m = Regex(pyStr(a[0])).find(pyStr(a[1]))
      if (m == null) null else PyObject("Match", mutableMapOf("group" to PyCallable { g, _ -> m.groupValues.getOrNull(toInt(g.firstOrNull())) }))
    },
    "match" to PyCallable { a, _ ->
      val m = Regex("^" + pyStr(a[0])).find(pyStr(a[1]))
      if (m == null) null else PyObject("Match", mutableMapOf("group" to PyCallable { g, _ -> m.groupValues.getOrNull(toInt(g.firstOrNull())) }))
    },
    "findall" to PyCallable { a, _ ->
      Regex(pyStr(a[0])).findAll(pyStr(a[1])).map { it.value as Any? }.toMutableList()
    },
    "sub" to PyCallable { a, _ ->
      Regex(pyStr(a[0])).replace(pyStr(a[2]), pyStr(a[1]))
    },
  ))

  private fun buildCollectionsModule() = PyObject("module", mutableMapOf(
    "deque" to PyCallable { a, _ ->
      val list = a.firstOrNull()?.let { toIterableList(it).toMutableList() } ?: mutableListOf()
      list
    },
    "defaultdict" to PyCallable { _, _ -> mutableMapOf<Any?, Any?>() },
    "Counter" to PyCallable { a, _ ->
      val map = mutableMapOf<Any?, Any?>()
      toIterableList(a.firstOrNull()).forEach { item -> map[item] = toInt(map[item]) + 1 }
      map
    },
  ))

  private fun buildTypingModule(): PyObject {
    val noopType = PyObject("typing", mutableMapOf())
    return PyObject("module", mutableMapOf(
      "Any" to noopType, "List" to noopType, "Dict" to noopType, "Tuple" to noopType,
      "Set" to noopType, "Optional" to noopType, "Union" to noopType, "Callable" to noopType,
    ))
  }

  private fun buildPygameModule(dirRoot: File): PyObject {
    val displayMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "set_mode" to PyCallable { args, _ ->
        val sz = args.firstOrNull() as? List<*>
        val w = if (sz != null && sz.size >= 2) toInt(sz[0]).coerceIn(64, 1280) else SCREEN_W
        val h = if (sz != null && sz.size >= 2) toInt(sz[1]).coerceIn(64, 960) else SCREEN_H
        displaySurface = PySurface(w, h)
        hasDisplayInit = true
        copySurfaceToFront(displaySurface)
        displaySurface
      },
      "get_surface" to PyCallable { _, _ -> displaySurface },
      "Info" to PyCallable { _, _ ->
        PyObject("VidInfo", mutableMapOf("current_w" to displaySurface.width, "current_h" to displaySurface.height))
      },
      "set_caption" to PyCallable { _, _ -> null },
      "set_icon" to PyCallable { _, _ -> null },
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
      "delay" to PyCallable { a, _ ->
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
          },
          "get_fps" to PyCallable { _, _ -> 60.0 },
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
      },
      "clear" to PyCallable { _, _ -> eventQueue.clear(); null },
      "pump" to PyCallable { _, _ -> if (!isRunning) throw StopSignal(); null },
    ))

    val keyMod = PyObject("module", mutableMapOf(
      "get_pressed" to PyCallable { _, _ ->
        PyObject("KeyState", mutableMapOf("__pressed__" to true))
      },
      "name" to PyCallable { a, _ -> "key_${toInt(a.firstOrNull())}" },
    ))

    val mouseMod = PyObject("module", mutableMapOf(
      "set_visible" to PyCallable { _, _ -> false },
      "get_pos" to PyCallable { _, _ -> mutableListOf<Any?>(0, 0) },
      "get_pressed" to PyCallable { _, _ -> mutableListOf<Any?>(false, false, false) },
    ))

    val drawMod = PyObject("module", mutableMapOf(
      "rect" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val rect = toPyRect(args.getOrNull(2))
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
      "circle" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val center = args.getOrNull(2) as? List<*> ?: listOf(0, 0)
        val radius = toDouble(args.getOrNull(3)).toFloat()
        val width = if (args.size >= 5) toInt(args[4]) else toInt(kwargs["width"] ?: 0)
        val cx = toDouble(center.getOrNull(0)).toFloat()
        val cy = toDouble(center.getOrNull(1)).toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          style = if (width > 0) Paint.Style.STROKE else Paint.Style.FILL
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        surf.canvas.drawCircle(cx, cy, radius, p)
        PyRect(cx - radius, cy - radius, radius * 2f, radius * 2f)
      },
      "ellipse" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val rect = toPyRect(args.getOrNull(2))
        val width = if (args.size >= 4) toInt(args[3]) else toInt(kwargs["width"] ?: 0)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          style = if (width > 0) Paint.Style.STROKE else Paint.Style.FILL
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        surf.canvas.drawOval(RectF(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h), p)
        rect
      },
      "arc" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val rect = toPyRect(args.getOrNull(2))
        val startRad = toDouble(args.getOrNull(3))
        val stopRad = toDouble(args.getOrNull(4))
        val width = if (args.size >= 6) toInt(args[5]) else toInt(kwargs["width"] ?: 1)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          style = Paint.Style.STROKE
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        val startDeg = -Math.toDegrees(stopRad).toFloat()
        val sweepDeg = Math.toDegrees(stopRad - startRad).toFloat()
        surf.canvas.drawArc(RectF(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h), startDeg, sweepDeg, false, p)
        rect
      },
      "line" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val p1 = args.getOrNull(2) as? List<*> ?: listOf(0, 0)
        val p2 = args.getOrNull(3) as? List<*> ?: listOf(0, 0)
        val width = if (args.size >= 5) toInt(args[4]) else toInt(kwargs["width"] ?: 1)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = col
          strokeWidth = width.toFloat().coerceAtLeast(1f)
        }
        val x1 = toDouble(p1.getOrNull(0)).toFloat(); val y1 = toDouble(p1.getOrNull(1)).toFloat()
        val x2 = toDouble(p2.getOrNull(0)).toFloat(); val y2 = toDouble(p2.getOrNull(1)).toFloat()
        surf.canvas.drawLine(x1, y1, x2, y2, p)
        PyRect(minOf(x1, x2), minOf(y1, y2), abs(x2 - x1), abs(y2 - y1))
      },
      "aaline" to PyCallable { args, _ ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val p1 = args.getOrNull(2) as? List<*> ?: listOf(0, 0)
        val p2 = args.getOrNull(3) as? List<*> ?: listOf(0, 0)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; strokeWidth = 1.5f }
        surf.canvas.drawLine(
          toDouble(p1.getOrNull(0)).toFloat(), toDouble(p1.getOrNull(1)).toFloat(),
          toDouble(p2.getOrNull(0)).toFloat(), toDouble(p2.getOrNull(1)).toFloat(), p
        )
        null
      },
      "lines" to PyCallable { args, _ ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val closed = isTruthy(args.getOrNull(2))
        val pts = args.getOrNull(3) as? List<*> ?: return@PyCallable null
        val width = if (args.size >= 5) toInt(args[4]) else 1
        if (pts.size >= 2) {
          val path = Path()
          pts.forEachIndexed { idx, pt ->
            val xy = pt as? List<*> ?: return@forEachIndexed
            val px = toDouble(xy.getOrNull(0)).toFloat(); val py = toDouble(xy.getOrNull(1)).toFloat()
            if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
          }
          if (closed) path.close()
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = col
            style = Paint.Style.STROKE
            strokeWidth = width.toFloat().coerceAtLeast(1f)
          }
          surf.canvas.drawPath(path, p)
        }
        null
      },
      "polygon" to PyCallable { args, kwargs ->
        val surf = args.getOrNull(0) as? PySurface ?: return@PyCallable null
        val col = parsePyColor(args.getOrNull(1))
        val pts = args.getOrNull(2) as? List<*> ?: return@PyCallable null
        val width = if (args.size >= 4) toInt(args[3]) else toInt(kwargs["width"] ?: 0)
        if (pts.size >= 3) {
          val path = Path()
          pts.forEachIndexed { idx, pt ->
            val xy = pt as? List<*> ?: return@forEachIndexed
            val px = toDouble(xy.getOrNull(0)).toFloat(); val py = toDouble(xy.getOrNull(1)).toFloat()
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

    val makeFont = { pathOrNull: String?, sizePx: Float, bold: Boolean, italic: Boolean ->
      val tf =
        pathOrNull
          ?.let { resolveSafeFile(it, dirRoot) }
          ?.takeIf { it.exists() && it.isFile }
          ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
          ?: Typeface.create(
            Typeface.SANS_SERIF,
            when {
              bold && italic -> Typeface.BOLD_ITALIC
              bold -> Typeface.BOLD
              italic -> Typeface.ITALIC
              else -> Typeface.NORMAL
            },
          )
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        textSize = sizePx.coerceIn(6f, 128f)
      }
      PyObject("Font", mutableMapOf(
        "render" to PyCallable { args, _ ->
          val text = pyStr(args.getOrNull(0))
          val col = parsePyColor(args.getOrNull(2))
          val bg = args.getOrNull(3)?.let { parsePyColor(it) }
          paint.color = col
          val w = ceil(paint.measureText(text)).toInt().coerceAtLeast(1)
          val fm = paint.fontMetrics
          val h = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(1)
          val s = PySurface(w, h)
          if (bg != null) s.canvas.drawColor(bg)
          s.canvas.drawText(text, 0f, -fm.ascent, paint)
          s
        },
        "size" to PyCallable { args, _ ->
          val text = pyStr(args.getOrNull(0))
          val fm = paint.fontMetrics
          mutableListOf<Any?>(
            ceil(paint.measureText(text)).toInt(),
            ceil(fm.descent - fm.ascent).toInt(),
          )
        },
        "get_height" to PyCallable { _, _ ->
          val fm = paint.fontMetrics
          ceil(fm.descent - fm.ascent).toInt()
        },
        "get_linesize" to PyCallable { _, _ ->
          val fm = paint.fontMetrics
          ceil(fm.descent - fm.ascent + 2f).toInt()
        },
        "set_bold" to PyCallable { a, _ ->
          paint.isFakeBoldText = isTruthy(a.firstOrNull())
          null
        },
        "set_italic" to PyCallable { a, _ ->
          paint.textSkewX = if (isTruthy(a.firstOrNull())) -0.25f else 0f
          null
        },
      ))
    }

    val fontMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "get_init" to PyCallable { _, _ -> true },
      "get_fonts" to PyCallable { _, _ -> mutableListOf<Any?>("sans-serif", "monospace") },
      "Font" to PyCallable { args, _ ->
        val path = args.getOrNull(0)?.let { pyStr(it) }
        val sz = toDouble(args.getOrNull(1) ?: 20).toFloat()
        makeFont(path, sz, false, false)
      },
      "SysFont" to PyCallable { args, kwargs ->
        val sz = toDouble(args.getOrNull(1) ?: 20).toFloat()
        val bold = isTruthy(args.getOrNull(2) ?: kwargs["bold"])
        val italic = isTruthy(args.getOrNull(3) ?: kwargs["italic"])
        makeFont(null, sz, bold, italic)
      },
    ))

    val imageMod = PyObject("module", mutableMapOf(
      "load" to PyCallable { args, _ ->
        val raw = pyStr(args.firstOrNull())
        val f = resolveSafeFile(raw, dirRoot)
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

    val transformMod = PyObject("module", mutableMapOf(
      "scale" to PyCallable { args, _ ->
        val src = args.getOrNull(0) as? PySurface ?: return@PyCallable PySurface(1, 1)
        val sz = args.getOrNull(1) as? List<*>
        val w = toInt(sz?.getOrNull(0) ?: src.width).coerceIn(1, 2048)
        val h = toInt(sz?.getOrNull(1) ?: src.height).coerceIn(1, 2048)
        val dst = PySurface(w, h)
        val scaled = Bitmap.createScaledBitmap(src.bitmap, w, h, false)
        dst.canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== src.bitmap) scaled.recycle()
        dst
      },
      "smoothscale" to PyCallable { args, _ ->
        val src = args.getOrNull(0) as? PySurface ?: return@PyCallable PySurface(1, 1)
        val sz = args.getOrNull(1) as? List<*>
        val w = toInt(sz?.getOrNull(0) ?: src.width).coerceIn(1, 2048)
        val h = toInt(sz?.getOrNull(1) ?: src.height).coerceIn(1, 2048)
        val dst = PySurface(w, h)
        val scaled = Bitmap.createScaledBitmap(src.bitmap, w, h, true)
        dst.canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== src.bitmap) scaled.recycle()
        dst
      },
      "rotate" to PyCallable { args, _ ->
        val src = args.getOrNull(0) as? PySurface ?: return@PyCallable PySurface(1, 1)
        val deg = toDouble(args.getOrNull(1)).toFloat()
        val m = Matrix().apply { postRotate(-deg) }
        val rot = Bitmap.createBitmap(src.bitmap, 0, 0, src.width, src.height, m, true)
        val dst = PySurface(rot.width, rot.height)
        dst.canvas.drawBitmap(rot, 0f, 0f, null)
        if (rot !== src.bitmap) rot.recycle()
        dst
      },
      "rotozoom" to PyCallable { args, _ ->
        val src = args.getOrNull(0) as? PySurface ?: return@PyCallable PySurface(1, 1)
        val deg = toDouble(args.getOrNull(1)).toFloat()
        val scale = toDouble(args.getOrNull(2) ?: 1.0).toFloat().coerceIn(0.05f, 8f)
        val m = Matrix().apply {
          postScale(scale, scale)
          postRotate(-deg)
        }
        val rot = Bitmap.createBitmap(src.bitmap, 0, 0, src.width, src.height, m, true)
        val dst = PySurface(rot.width, rot.height)
        dst.canvas.drawBitmap(rot, 0f, 0f, null)
        if (rot !== src.bitmap) rot.recycle()
        dst
      },
      "flip" to PyCallable { args, _ ->
        val src = args.getOrNull(0) as? PySurface ?: return@PyCallable PySurface(1, 1)
        val fx = if (isTruthy(args.getOrNull(1))) -1f else 1f
        val fy = if (isTruthy(args.getOrNull(2))) -1f else 1f
        val m = Matrix().apply { postScale(fx, fy, src.width / 2f, src.height / 2f) }
        val flipped = Bitmap.createBitmap(src.bitmap, 0, 0, src.width, src.height, m, false)
        val dst = PySurface(flipped.width, flipped.height)
        dst.canvas.drawBitmap(flipped, 0f, 0f, null)
        if (flipped !== src.bitmap) flipped.recycle()
        dst
      },
    ))

    val soundStub = PyObject("Sound", mutableMapOf(
      "play" to PyCallable { _, _ -> null },
      "stop" to PyCallable { _, _ -> null },
      "set_volume" to PyCallable { _, _ -> null },
    ))
    val mixerMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "pre_init" to PyCallable { _, _ -> null },
      "quit" to PyCallable { _, _ -> null },
      "get_init" to PyCallable { _, _ -> true },
      "set_num_channels" to PyCallable { _, _ -> null },
      "Sound" to PyCallable { _, _ -> soundStub },
      "Channel" to PyCallable { _, _ -> soundStub },
      "music" to PyObject("module", mutableMapOf(
        "load" to PyCallable { _, _ -> null },
        "play" to PyCallable { _, _ -> null },
        "stop" to PyCallable { _, _ -> null },
        "pause" to PyCallable { _, _ -> null },
        "unpause" to PyCallable { _, _ -> null },
        "set_volume" to PyCallable { _, _ -> null },
        "get_busy" to PyCallable { _, _ -> false },
      )),
    ))

    val joystickMod = PyObject("module", mutableMapOf(
      "init" to PyCallable { _, _ -> null },
      "get_count" to PyCallable { _, _ -> 1 },
      "Joystick" to PyCallable { _, _ ->
        joystickActive = true
        PyObject("Joystick", mutableMapOf(
          "init" to PyCallable { _, _ -> null },
          "get_init" to PyCallable { _, _ -> true },
          "get_name" to PyCallable { _, _ -> "Anbernic RG35XXSP" },
          "get_id" to PyCallable { _, _ -> 0 },
          "get_numbuttons" to PyCallable { _, _ -> 12 },
          "get_numaxes" to PyCallable { _, _ -> 2 },
          "get_numhats" to PyCallable { _, _ -> 1 },
          "get_button" to PyCallable { a, _ ->
            val idx = toInt(a.firstOrNull())
            val btn = SpButton.entries.firstOrNull { it.gamepadIndex == idx }
            if (btn != null) isKeyDown(spButtonToPyKeyCode(btn)) else false
          },
          "get_hat" to PyCallable { _, _ ->
            val (hx, hy) = computeHatVector()
            mutableListOf<Any?>(hx, hy)
          },
          "get_axis" to PyCallable { a, _ ->
            val axis = toInt(a.firstOrNull())
            val (hx, hy) = computeHatVector()
            when (axis) {
              0 -> hx.toDouble()
              1 -> (-hy).toDouble()
              else -> 0.0
            }
          },
        ))
      },
    ))

    val spriteClassEnv = PyEnv(null)
    spriteClassEnv.setLocal("__init__", PyCallable { a, _ ->
      val self = a.firstOrNull() as? PyObject ?: return@PyCallable null
      val groups = a.drop(1)
      self.fields["__groups__"] = mutableListOf<PyObject>()
      groups.forEach { g ->
        val gObj = g as? PyObject
        val addFn = gObj?.lookupAttr("add") as? PyCallable
        addFn?.call(listOf(self), emptyMap())
      }
      null
    })
    spriteClassEnv.setLocal("kill", PyCallable { a, _ ->
      val self = a.firstOrNull() as? PyObject ?: return@PyCallable null
      @Suppress("UNCHECKED_CAST")
      val groups = (self.fields["__groups__"] as? MutableList<PyObject>)?.toList().orEmpty()
      groups.forEach { g ->
        (g.lookupAttr("remove") as? PyCallable)?.call(listOf(self), emptyMap())
      }
      null
    })
    spriteClassEnv.setLocal("update", PyCallable { _, _ -> null })
    val spriteBaseClass = PyClass("Sprite", emptyList(), spriteClassEnv)

    val spriteGroupCallable = PyCallable { a, _ ->
      val items = mutableListOf<PyObject>()
      lateinit var groupObj: PyObject
      fun addSprite(s: Any?) {
        if (s is PyObject && s !in items) {
          items.add(s)
          @Suppress("UNCHECKED_CAST")
          val gList = (s.fields.getOrPut("__groups__") { mutableListOf<PyObject>() } as? MutableList<PyObject>)
          if (gList != null && groupObj !in gList) gList.add(groupObj)
        } else if (s is List<*>) {
          s.forEach { addSprite(it) }
        }
      }
      groupObj = PyObject("Group", mutableMapOf(
        "add" to PyCallable { args, _ -> args.forEach { addSprite(it) }; null },
        "remove" to PyCallable { args, _ ->
          args.forEach { arg ->
            if (arg is PyObject) {
              items.remove(arg)
              @Suppress("UNCHECKED_CAST")
              (arg.fields["__groups__"] as? MutableList<PyObject>)?.remove(groupObj)
            }
          }
          null
        },
        "empty" to PyCallable { _, _ -> items.clear(); null },
        "sprites" to PyCallable { _, _ -> items.toMutableList<Any?>() },
        "has" to PyCallable { args, _ -> args.all { it in items } },
        "update" to PyCallable { args, kw ->
          items.toList().forEach { sp ->
            (sp.lookupAttr("update") as? PyCallable)?.call(args, kw)
          }
          null
        },
        "draw" to PyCallable { args, _ ->
          val dst = args.firstOrNull() as? PySurface ?: return@PyCallable null
          items.forEach { sp ->
            val img = sp.lookupAttr("image") as? PySurface
            val rect = sp.lookupAttr("rect") as? PyRect
            if (img != null && rect != null) {
              dst.canvas.drawBitmap(img.bitmap, rect.x, rect.y, Paint().apply { alpha = img.alpha })
            }
          }
          items.mapNotNull { it.lookupAttr("rect") as? PyRect }.toMutableList<Any?>()
        },
        "__len__" to PyCallable { _, _ -> items.size },
      ))
      a.forEach { addSprite(it) }
      groupObj
    }
    val spriteMod = PyObject("module", mutableMapOf(
      "Sprite" to spriteBaseClass,
      "Group" to spriteGroupCallable,
      "GroupSingle" to spriteGroupCallable,
      "RenderPlain" to spriteGroupCallable,
    ))

    val fields = mutableMapOf<String, Any?>(
      "init" to PyCallable { _, _ -> mutableListOf<Any?>(6, 0) },
      "quit" to PyCallable { _, _ -> throw StopSignal() },
      "display" to displayMod,
      "time" to timeMod,
      "event" to eventMod,
      "key" to keyMod,
      "mouse" to mouseMod,
      "draw" to drawMod,
      "font" to fontMod,
      "image" to imageMod,
      "transform" to transformMod,
      "mixer" to mixerMod,
      "joystick" to joystickMod,
      "sprite" to spriteMod,
      "Surface" to PyCallable { args, _ ->
        val sz = args.firstOrNull() as? List<*>
        PySurface(toInt(sz?.getOrNull(0) ?: 64), toInt(sz?.getOrNull(1) ?: 64))
      },
      "Rect" to PyCallable { args, _ ->
        if (args.size == 1) toPyRect(args[0]) else toPyRect(args)
      },
      "Color" to PyCallable { args, _ ->
        if (args.size == 1) parsePyColor(args[0]) else parsePyColor(args)
      },
      "QUIT" to PY_QUIT,
      "KEYDOWN" to PY_KEYDOWN,
      "KEYUP" to PY_KEYUP,
      "JOYAXISMOTION" to PY_JOYAXISMOTION,
      "JOYHATMOTION" to PY_JOYHATMOTION,
      "JOYBUTTONDOWN" to PY_JOYBUTTONDOWN,
      "JOYBUTTONUP" to PY_JOYBUTTONUP,
      "SRCALPHA" to 65536,
      "HWSURFACE" to 1,
      "DOUBLEBUF" to 1073741824,
      "FULLSCREEN" to -2147483648,
      // Standard Pygame key constants
      "K_UP" to 273, "K_DOWN" to 274, "K_RIGHT" to 275, "K_LEFT" to 276,
      "K_w" to 119, "K_a" to 97, "K_s" to 115, "K_d" to 100,
      "K_z" to 122, "K_x" to 120, "K_c" to 99,
      "K_q" to 113, "K_e" to 101,
      "K_0" to 48, "K_1" to 49, "K_2" to 50, "K_3" to 51, "K_4" to 52,
      "K_5" to 53, "K_6" to 54, "K_7" to 55, "K_8" to 56, "K_9" to 57,
      "K_RETURN" to 13, "K_KP_ENTER" to 271,
      "K_RSHIFT" to 303, "K_LSHIFT" to 304,
      "K_LCTRL" to 306, "K_RCTRL" to 305,
      "K_LALT" to 308, "K_RALT" to 307,
      "K_ESCAPE" to 27, "K_SPACE" to 32, "K_TAB" to 9, "K_BACKSPACE" to 8,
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
      return when (v.lowercase()) {
        "black" -> Color.BLACK
        "white" -> Color.WHITE
        "red" -> Color.RED
        "green" -> Color.GREEN
        "blue" -> Color.BLUE
        "yellow" -> Color.YELLOW
        "cyan" -> Color.CYAN
        "magenta" -> Color.MAGENTA
        "gray", "grey" -> Color.GRAY
        else -> runCatching { Color.parseColor(v) }.getOrDefault(Color.WHITE)
      }
    }
    return Color.WHITE
  }

  private fun toPyRect(v: Any?): PyRect {
    if (v is PyRect) return v
    if (v is List<*>) {
      if (v.size >= 4) {
        return PyRect(
          toDouble(v[0]).toFloat(),
          toDouble(v[1]).toFloat(),
          toDouble(v[2]).toFloat(),
          toDouble(v[3]).toFloat(),
        )
      }
      if (v.size == 2 && v[0] is List<*> && v[1] is List<*>) {
        val p = v[0] as List<*>; val s = v[1] as List<*>
        return PyRect(
          toDouble(p.getOrNull(0)).toFloat(),
          toDouble(p.getOrNull(1)).toFloat(),
          toDouble(s.getOrNull(0)).toFloat(),
          toDouble(s.getOrNull(1)).toFloat(),
        )
      }
    }
    return PyRect(0f, 0f, 0f, 0f)
  }

  private fun resolveSafeFile(relPath: String, base: File = appDir): File? {
    val cleanInput = relPath.replace('\\', '/')
    if (cleanInput.isBlank() || cleanInput == ".") return base
    val appCanon = appDir.canonicalPath
    // Handle absolute paths that are already inside appDir (e.g., __file__, Path.resolve(), os.path.abspath())
    if (cleanInput.startsWith("/")) {
      val absFile = File(cleanInput)
      val absCanon = runCatching { absFile.canonicalPath }.getOrNull()
      if (absCanon != null && (absCanon == appCanon || absCanon.startsWith("$appCanon/"))) {
        return absFile
      }
      if (cleanInput.startsWith("/tmp/")) {
        val tmpFile = File(appDir, ".tmp/${cleanInput.removePrefix("/tmp/")}")
        val tmpCanon = runCatching { tmpFile.canonicalPath }.getOrNull()
        return if (tmpCanon != null && (tmpCanon == appCanon || tmpCanon.startsWith("$appCanon/"))) tmpFile else null
      }
      // Also check virtual relative fallback (stripping leading '/')
      val relFallback = File(base, cleanInput.trimStart('/'))
      val relCanon = runCatching { relFallback.canonicalPath }.getOrNull()
      if (relCanon != null && (relCanon == appCanon || relCanon.startsWith("$appCanon/")) && relFallback.exists()) {
        return relFallback
      }
    }
    val clean = cleanInput.trimStart('/')
    val candidate = if (clean.isEmpty()) base else File(base, clean)
    if (runCatching { candidate.canonicalPath.startsWith(appCanon) }.getOrDefault(false) && candidate.exists()) {
      return candidate
    }
    val appFallback = if (clean.isEmpty()) appDir else File(appDir, clean)
    if (runCatching { appFallback.canonicalPath.startsWith(appCanon) }.getOrDefault(false) && appFallback.exists()) {
      return appFallback
    }
    // For write / new-file paths, prefer base (scriptDir) if safely inside appDir
    return if (runCatching { candidate.canonicalPath.startsWith(appCanon) }.getOrDefault(false)) candidate else null
  }

  // ==================== EVALUATOR (PySyntax AST) ====================

  private fun execBlock(stmts: List<PySyntax.Stmt>, env: PyEnv) {
    for (s in stmts) {
      if (!isRunning) throw StopSignal()
      currentLine = s.line
      execStmt(s, env)
    }
  }

  private fun execStmt(s: PySyntax.Stmt, env: PyEnv) {
    when (s) {
      is PySyntax.ExprStmt -> evalExpr(s.expr, env)
      is PySyntax.AssignStmt -> execAssign(s.target, s.op, s.value, env)
      is PySyntax.IfStmt -> {
        for ((cond, body) in s.branches) {
          if (isTruthy(evalExpr(cond, env))) {
            execBlock(body, env)
            return
          }
        }
        execBlock(s.elseBody, env)
      }
      is PySyntax.WhileStmt -> {
        var broke = false
        while (isRunning && isTruthy(evalExpr(s.cond, env))) {
          try {
            execBlock(s.body, env)
          } catch (_: BreakSignal) {
            broke = true
            break
          } catch (_: ContinueSignal) {
            continue
          }
        }
        if (!broke && isRunning) execBlock(s.elseBody, env)
      }
      is PySyntax.ForStmt -> {
        val items = toIterableList(evalExpr(s.iter, env))
        var broke = false
        for (item in items) {
          if (!isRunning) throw StopSignal()
          bindTargetNames(s.targets, item, env)
          try {
            execBlock(s.body, env)
          } catch (_: BreakSignal) {
            broke = true
            break
          } catch (_: ContinueSignal) {
            continue
          }
        }
        if (!broke && isRunning) execBlock(s.elseBody, env)
      }
      is PySyntax.DefStmt -> {
        val fn = PyCallable { args, kwargs ->
          val local = PyEnv(env)
          bindFunctionParams(s.params, args, kwargs, env, local)
          activeCallEnvs.addLast(local)
          try {
            execBlock(s.body, local)
            null
          } catch (r: ReturnSignal) {
            r.value
          } finally {
            activeCallEnvs.removeLastOrNull()
          }
        }
        var decorated: Any? = fn
        for (dec in s.decorators.reversed()) {
          val decFn = env.get(dec) as? PyCallable
          if (decFn != null) decorated = decFn.call(listOf(decorated), emptyMap())
        }
        env.setLocal(s.name, decorated)
      }
      is PySyntax.ClassStmt -> {
        val baseClasses = s.bases.mapNotNull { evalExpr(it, env) as? PyClass }
        val classEnv = PyEnv(env)
        val cls = PyClass(s.name, baseClasses, classEnv)
        classEnv.setLocal("__this_class__", cls)
        execBlock(s.body, classEnv)
        if ("dataclass" in s.decorators && !classEnv.vars.containsKey("__init__")) {
          val fieldDefaults =
            s.body.mapNotNull { st ->
              when (st) {
                is PySyntax.AssignStmt -> (st.target as? PySyntax.VarExpr)?.name?.let { it to evalExpr(st.value, classEnv) }
                is PySyntax.ExprStmt -> (st.expr as? PySyntax.VarExpr)?.name?.let { it to null }
                else -> null
              }
            }
          classEnv.setLocal("__init__", PyCallable { a, kw ->
            val self = a.firstOrNull() as? PyObject ?: return@PyCallable null
            val rest = if (a.size > 1) a.drop(1) else emptyList()
            fieldDefaults.forEachIndexed { idx, (fName, defVal) ->
              self.fields[fName] =
                when {
                  idx < rest.size -> rest[idx]
                  kw.containsKey(fName) -> kw[fName]
                  else -> defVal
                }
            }
            null
          })
        }
        env.setLocal(s.name, cls)
      }
      is PySyntax.WithStmt -> {
        val entered = mutableListOf<Any?>()
        for ((ctxExpr, alias) in s.items) {
          val ctx = evalExpr(ctxExpr, env)
          val enterFn = (ctx as? PyObject)?.lookupAttr("__enter__") as? PyCallable
          val bound = enterFn?.call(emptyList(), emptyMap()) ?: ctx
          if (alias != null) env.assign(alias, bound)
          entered.add(ctx)
        }
        try {
          execBlock(s.body, env)
        } finally {
          entered.reversed().forEach { ctx ->
            val exitFn = (ctx as? PyObject)?.lookupAttr("__exit__") as? PyCallable
            exitFn?.call(listOf(null, null, null), emptyMap())
          }
        }
      }
      is PySyntax.TryStmt -> {
        var raised = false
        try {
          execBlock(s.tryBody, env)
        } catch (sig: StopSignal) {
          throw sig
        } catch (sig: ReturnSignal) {
          throw sig
        } catch (sig: BreakSignal) {
          throw sig
        } catch (sig: ContinueSignal) {
          throw sig
        } catch (t: Throwable) {
          raised = true
          if (s.exceptClauses.isNotEmpty()) {
            val (alias, body) = s.exceptClauses.first()
            if (alias != null) {
              val msg = if (t is PyRaiseException) t.pyError else (t.message ?: "error")
              env.assign(alias, msg)
            }
            execBlock(body, env)
          } else {
            throw t
          }
        } finally {
          execBlock(s.finallyBody, env)
        }
        if (!raised) execBlock(s.elseBody, env)
      }
      is PySyntax.ReturnStmt -> throw ReturnSignal(s.value?.let { evalExpr(it, env) })
      is PySyntax.RaiseStmt -> {
        val err = s.expr?.let { evalExpr(it, env) } ?: "RuntimeError"
        throw PyRaiseException("Exception", err)
      }
      is PySyntax.AssertStmt -> {
        if (!isTruthy(evalExpr(s.cond, env))) {
          val msg = s.msg?.let { pyStr(evalExpr(it, env)) } ?: "AssertionError"
          throw PyRaiseException("AssertionError", msg)
        }
      }
      is PySyntax.DelStmt -> {
        when (val t = s.target) {
          is PySyntax.VarExpr -> env.vars.remove(t.name)
          is PySyntax.IndexExpr -> {
            val cont = evalExpr(t.obj, env)
            val key = evalExpr(t.index, env)
            @Suppress("UNCHECKED_CAST")
            when (cont) {
              is MutableList<*> -> {
                val i = toInt(key).let { if (it < 0) cont.size + it else it }
                if (i in cont.indices) (cont as MutableList<Any?>).removeAt(i)
              }
              is MutableMap<*, *> -> (cont as MutableMap<Any?, Any?>).remove(key)
            }
          }
          else -> Unit
        }
      }
      is PySyntax.BreakStmt -> throw BreakSignal()
      is PySyntax.ContinueStmt -> throw ContinueSignal()
      is PySyntax.PassStmt -> Unit
      is PySyntax.ImportStmt -> execImport(s, env)
    }
  }

  private fun bindFunctionParams(
    params: List<PySyntax.ParamSpec>,
    args: List<Any?>,
    kwargs: Map<String, Any?>,
    defEnv: PyEnv,
    callEnv: PyEnv,
  ) {
    var posIdx = 0
    val usedKwKeys = mutableSetOf<String>()
    for (p in params) {
      when {
        p.isVarArg -> {
          val rest = if (posIdx < args.size) args.subList(posIdx, args.size).toMutableList() else mutableListOf<Any?>()
          posIdx = args.size
          callEnv.setLocal(p.name, rest)
        }
        p.isKwArg -> {
          val extra = kwargs.filterKeys { it !in usedKwKeys }.toMutableMap()
          callEnv.setLocal(p.name, extra)
        }
        else -> {
          val v =
            when {
              posIdx < args.size -> args[posIdx++]
              kwargs.containsKey(p.name) -> {
                usedKwKeys.add(p.name)
                kwargs[p.name]
              }
              p.defaultExpr != null -> evalExpr(p.defaultExpr, defEnv)
              else -> null
            }
          callEnv.setLocal(p.name, v)
        }
      }
    }
  }

  private fun bindTargetNames(targets: List<String>, item: Any?, env: PyEnv) {
    if (targets.size == 1) {
      env.assign(targets[0], item)
    } else {
      val list = toIterableList(item)
      targets.forEachIndexed { idx, name -> env.assign(name, list.getOrNull(idx)) }
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun execImport(s: PySyntax.ImportStmt, env: PyEnv) {
    val modules = env.get("__modules__") as? MutableMap<String, PyObject> ?: return
    val dirRoot = env.get("__dirRoot__") as? File

    fun loadPyModule(modName: String): PyObject {
      modules[modName]?.let { return it }
      val pyFile =
        dirRoot?.let {
          resolveSafeFile("${modName.replace('.', '/')}.py", it)
            ?: resolveSafeFile("${modName.replace('.', '/')}/__init__.py", it)
        }
      return if (pyFile != null && pyFile.exists() && pyFile.isFile) {
        val modEnv = PyEnv(null)
        installBuiltins(modEnv, pyFile.parentFile ?: dirRoot, pyFile)
        val parsed = PySyntax.Parser(PySyntax.Lexer(pyFile.readText()).tokenize()).parseModule()
        try {
          execBlock(parsed, modEnv)
        } catch (_: ReturnSignal) {
        }
        PyObject(modName, modEnv.vars).also { modules[modName] = it }
      } else {
        PyObject(modName)
      }
    }

    // Handle `from . import foo`
    if (s.module.isEmpty() && s.names.isNotEmpty()) {
      for ((orig, alias) in s.names) {
        if (orig != "*") env.setLocal(alias, loadPyModule(orig))
      }
      return
    }

    val rootModName = s.module.substringBefore('.')
    val modObj = modules[s.module] ?: modules[rootModName] ?: loadPyModule(s.module)

    if (s.names.isEmpty()) {
      env.setLocal(s.alias ?: rootModName, modules[rootModName] ?: modObj)
    } else {
      for ((orig, alias) in s.names) {
        if (orig == "*") {
          modObj.fields.forEach { (k, v) -> env.setLocal(k, v) }
        } else {
          val field = modObj.fields[orig]
          if (field != null) env.setLocal(alias, field)
          else env.setLocal(alias, modules["${s.module}.$orig"] ?: loadPyModule("${s.module}.$orig"))
        }
      }
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun execAssign(target: PySyntax.Expr, op: String, valueExpr: PySyntax.Expr, env: PyEnv) {
    val rhs = evalExpr(valueExpr, env)
    if (target is PySyntax.ListExpr && op == "=") {
      val items = toIterableList(rhs)
      target.items.forEachIndexed { idx, tExpr ->
        val elemVal = items.getOrNull(idx)
        when (tExpr) {
          is PySyntax.VarExpr -> env.assign(tExpr.name, elemVal)
          is PySyntax.AttrExpr -> assignAttr(evalExpr(tExpr.obj, env), tExpr.attr, elemVal)
          else -> Unit
        }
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
      is PySyntax.VarExpr -> env.assign(target.name, finalVal)
      is PySyntax.AttrExpr -> assignAttr(evalExpr(target.obj, env), target.attr, finalVal)
      is PySyntax.IndexExpr -> {
        val container = evalExpr(target.obj, env)
        val idxVal = evalExpr(target.index, env)
        if (container is MutableList<*>) {
          val list = container as MutableList<Any?>
          val i = toInt(idxVal).let { if (it < 0) list.size + it else it }
          if (i in list.indices) list[i] = finalVal
        } else if (container is MutableMap<*, *>) {
          (container as MutableMap<Any?, Any?>)[idxVal] = finalVal
        } else if (container is ByteArray) {
          val i = toInt(idxVal).let { if (it < 0) container.size + it else it }
          if (i in container.indices) container[i] = toInt(finalVal).toByte()
        } else if (container is PyObject && container.fields.containsKey("_is_ctypes_array")) {
          val items = container.fields["_items"] as? MutableList<Any?>
          if (items != null) {
            val i = toInt(idxVal).let { if (it < 0) items.size + it else it }
            if (i in items.indices) items[i] = finalVal
          }
        }
      }
      else -> Unit
    }
  }

  private fun assignAttr(o: Any?, attr: String, value: Any?) {
    when (o) {
      is PyObject -> o.fields[attr] = value
      is PyRect -> {
        when (attr) {
          "x", "left" -> o.x = toDouble(value).toFloat()
          "y", "top" -> o.y = toDouble(value).toFloat()
          "w", "width" -> o.w = toDouble(value).toFloat()
          "h", "height" -> o.h = toDouble(value).toFloat()
          "right" -> o.x = toDouble(value).toFloat() - o.w
          "bottom" -> o.y = toDouble(value).toFloat() - o.h
          "centerx" -> o.x = toDouble(value).toFloat() - o.w / 2f
          "centery" -> o.y = toDouble(value).toFloat() - o.h / 2f
          "center" -> (value as? List<*>)?.let {
            o.x = toDouble(it.getOrNull(0)).toFloat() - o.w / 2f
            o.y = toDouble(it.getOrNull(1)).toFloat() - o.h / 2f
          }
          "topleft" -> (value as? List<*>)?.let {
            o.x = toDouble(it.getOrNull(0)).toFloat()
            o.y = toDouble(it.getOrNull(1)).toFloat()
          }
          "midtop" -> (value as? List<*>)?.let {
            o.x = toDouble(it.getOrNull(0)).toFloat() - o.w / 2f
            o.y = toDouble(it.getOrNull(1)).toFloat()
          }
          "midbottom" -> (value as? List<*>)?.let {
            o.x = toDouble(it.getOrNull(0)).toFloat() - o.w / 2f
            o.y = toDouble(it.getOrNull(1)).toFloat() - o.h
          }
          "size" -> (value as? List<*>)?.let {
            o.w = toDouble(it.getOrNull(0)).toFloat()
            o.h = toDouble(it.getOrNull(1)).toFloat()
          }
        }
      }
    }
  }

  private fun evalExpr(e: PySyntax.Expr, env: PyEnv): Any? {
    return when (e) {
      is PySyntax.LitExpr -> e.value
      is PySyntax.FStringExpr -> evalFString(e.template, env)
      is PySyntax.VarExpr -> env.get(e.name)
      is PySyntax.ListExpr -> e.items.map { evalExpr(it, env) }.toMutableList()
      is PySyntax.SetExpr -> LinkedHashSet(e.items.map { evalExpr(it, env) })
      is PySyntax.DictExpr -> e.entries.associate { (k, v) -> evalExpr(k, env) to evalExpr(v, env) }.toMutableMap()
      is PySyntax.ListCompExpr -> {
        val out = mutableListOf<Any?>()
        val items = toIterableList(evalExpr(e.iter, env))
        for (item in items) {
          val local = PyEnv(env)
          if (e.targets.size == 1) local.setLocal(e.targets[0], item)
          else {
            val sub = toIterableList(item)
            e.targets.forEachIndexed { idx, name -> local.setLocal(name, sub.getOrNull(idx)) }
          }
          if (e.cond == null || isTruthy(evalExpr(e.cond, local))) {
            out.add(evalExpr(e.elem, local))
          }
        }
        out
      }
      is PySyntax.DictCompExpr -> {
        val out = mutableMapOf<Any?, Any?>()
        val items = toIterableList(evalExpr(e.iter, env))
        for (item in items) {
          val local = PyEnv(env)
          if (e.targets.size == 1) local.setLocal(e.targets[0], item)
          else {
            val sub = toIterableList(item)
            e.targets.forEachIndexed { idx, name -> local.setLocal(name, sub.getOrNull(idx)) }
          }
          if (e.cond == null || isTruthy(evalExpr(e.cond, local))) {
            out[evalExpr(e.key, local)] = evalExpr(e.value, local)
          }
        }
        out
      }
      is PySyntax.TernaryExpr -> {
        if (isTruthy(evalExpr(e.cond, env))) evalExpr(e.trueExpr, env) else evalExpr(e.falseExpr, env)
      }
      is PySyntax.LambdaExpr -> PyCallable { args, kwargs ->
        val local = PyEnv(env)
        bindFunctionParams(e.params, args, kwargs, env, local)
        evalExpr(e.body, local)
      }
      is PySyntax.AttrExpr -> evalAttr(evalExpr(e.obj, env), e.attr)
      is PySyntax.IndexExpr -> evalIndex(evalExpr(e.obj, env), evalExpr(e.index, env))
      is PySyntax.SliceExpr -> evalSlice(
        evalExpr(e.obj, env),
        e.start?.let { toInt(evalExpr(it, env)) },
        e.stop?.let { toInt(evalExpr(it, env)) },
        e.step?.let { toInt(evalExpr(it, env)) } ?: 1,
      )
      is PySyntax.CallExpr -> {
        val target = evalExpr(e.fn, env)
        val fn: PyCallable? =
          when {
            target is PyCallable -> target
            target is PyObject -> target.lookupAttr("__call__") as? PyCallable
            else -> null
          }
        val posArgs = mutableListOf<Any?>()
        val kwArgs = mutableMapOf<String, Any?>()
        for (arg in e.args) {
          when {
            arg.isStar -> posArgs.addAll(toIterableList(evalExpr(arg.expr, env)))
            arg.isDoubleStar -> {
              val m = evalExpr(arg.expr, env) as? Map<*, *>
              m?.forEach { (k, v) -> kwArgs[pyStr(k)] = v }
            }
            arg.name != null -> kwArgs[arg.name] = evalExpr(arg.expr, env)
            else -> posArgs.add(evalExpr(arg.expr, env))
          }
        }
        fn?.call(posArgs, kwArgs)
      }
      is PySyntax.UnaryExpr -> {
        val v = evalExpr(e.expr, env)
        when (e.op) {
          "not" -> !isTruthy(v)
          "-" -> if (v is Int) -v else -toDouble(v)
          "+" -> v
          "~" -> toInt(v).inv()
          else -> v
        }
      }
      is PySyntax.BinExpr -> {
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

  private fun evalFString(rawTemplate: String, env: PyEnv): String {
    val openSentinel = "\u0001"
    val closeSentinel = "\u0002"
    val safe = rawTemplate.replace("{{", openSentinel).replace("}}", closeSentinel)
    val sb = StringBuilder()
    var i = 0
    while (i < safe.length) {
      val ch = safe[i]
      if (ch == '{') {
        var depth = 1
        var j = i + 1
        while (j < safe.length && depth > 0) {
          if (safe[j] == '{') depth++
          else if (safe[j] == '}') depth--
          j++
        }
        val inside = safe.substring(i + 1, j - 1)
        sb.append(evalFStringPlaceholder(inside, env))
        i = j
      } else {
        sb.append(ch)
        i++
      }
    }
    return sb.toString().replace(openSentinel, "{").replace(closeSentinel, "}")
  }

  private fun evalFStringPlaceholder(rawInside: String, env: PyEnv): String {
    // Split format spec cleanly outside brackets/quotes
    var colonIdx = -1
    var depth = 0
    var inQuote: Char? = null
    for (idx in rawInside.indices) {
      val c = rawInside[idx]
      if (inQuote != null) {
        if (c == inQuote) inQuote = null
        continue
      }
      when (c) {
        '\'', '"' -> inQuote = c
        '(', '[', '{' -> depth++
        ')', ']', '}' -> depth = (depth - 1).coerceAtLeast(0)
        ':' -> if (depth == 0) { colonIdx = idx; break }
      }
    }
    val exprPart = (if (colonIdx >= 0) rawInside.substring(0, colonIdx) else rawInside).trim()
    val specPart = if (colonIdx >= 0) rawInside.substring(colonIdx + 1).trim() else ""
    val parsed = PySyntax.Parser(PySyntax.Lexer(exprPart).tokenize()).parseModule().firstOrNull()
    val valResult = if (parsed is PySyntax.ExprStmt) evalExpr(parsed.expr, env) else env.get(exprPart)
    return formatPythonValue(valResult, specPart)
  }

  private fun formatPythonValue(v: Any?, spec: String): String {
    if (spec.isEmpty()) return pyStr(v)
    return runCatching {
      val clean = spec.removePrefix(">").removePrefix("<").removePrefix("^")
      when {
        clean.endsWith("f") -> {
          val decimals = clean.substringAfter('.', "6").removeSuffix("f").toIntOrNull() ?: 6
          String.format(Locale.US, "%.${decimals}f", toDouble(v))
        }
        clean.endsWith("d") -> {
          val widthSpec = clean.removeSuffix("d")
          if (widthSpec.startsWith("0") && widthSpec.length > 1) {
            val w = widthSpec.drop(1).toIntOrNull() ?: 0
            String.format(Locale.US, "%0${w}d", toInt(v))
          } else {
            val w = widthSpec.toIntOrNull() ?: 0
            if (w > 0) String.format(Locale.US, "%${w}d", toInt(v)) else toInt(v).toString()
          }
        }
        clean.endsWith("x") || clean.endsWith("X") -> {
          val upper = clean.endsWith("X")
          val hex = toInt(v).toString(16)
          if (upper) hex.uppercase() else hex
        }
        clean.endsWith("%") -> {
          val decimals = clean.substringAfter('.', "0").removeSuffix("%").toIntOrNull() ?: 0
          String.format(Locale.US, "%.${decimals}f%%", toDouble(v) * 100.0)
        }
        clean == "," -> String.format(Locale.US, "%,d", toInt(v))
        else -> pyStr(v)
      }
    }.getOrElse { pyStr(v) }
  }

  @Suppress("UNCHECKED_CAST")
  private fun evalAttr(obj: Any?, attr: String): Any? {
    return when (obj) {
      is PyObject -> {
        if (obj.typeName == "super") {
          val self = obj.fields["__super_self__"] as? PyObject
          val cls = obj.fields["__super_cls__"] as? PyClass
          val baseMethod = cls?.bases?.firstNotNullOfOrNull { it.findMethod(attr) } as? PyCallable
          if (baseMethod != null && self != null) {
            PyCallable { a, kw -> baseMethod.call(listOf(self) + a, kw) }
          } else {
            null
          }
        } else if (obj.typeName == "Path" && attr == "parent") {
          val p = obj.fields["_path"] as? String ?: ""
          val root = obj.fields["_dir_root"] as? File ?: appDir
          lazyPath(File(p).parent ?: root.absolutePath, root)
        } else {
          obj.lookupAttr(attr)
        }
      }
      is PyClass -> obj.findMethod(attr)
      is PySurface -> when (attr) {
        "fill" -> PyCallable { args, _ ->
          val col = parsePyColor(args.firstOrNull())
          val rect = args.getOrNull(1)?.let { toPyRect(it) }
          if (rect == null) {
            obj.canvas.drawColor(col)
          } else {
            val p = Paint().apply { color = col; style = Paint.Style.FILL }
            obj.canvas.drawRect(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h, p)
          }
          null
        }
        "blit" -> PyCallable { args, _ ->
          val src = args.getOrNull(0) as? PySurface ?: return@PyCallable null
          val pos = args.getOrNull(1)
          var dx = 0f; var dy = 0f
          if (pos is PyRect) { dx = pos.x; dy = pos.y }
          else if (pos is List<*> && pos.size >= 2) { dx = toDouble(pos[0]).toFloat(); dy = toDouble(pos[1]).toFloat() }
          val p = Paint().apply { alpha = src.alpha }
          val area = args.getOrNull(2)?.let { toPyRect(it) }
          if (area != null) {
            val srcRect = Rect(area.x.toInt(), area.y.toInt(), (area.x + area.w).toInt(), (area.y + area.h).toInt())
            val dstRect = RectF(dx, dy, dx + area.w, dy + area.h)
            obj.canvas.drawBitmap(src.bitmap, srcRect, dstRect, p)
          } else {
            obj.canvas.drawBitmap(src.bitmap, dx, dy, p)
          }
          PyRect(dx, dy, src.width.toFloat(), src.height.toFloat())
        }
        "convert", "convert_alpha" -> PyCallable { _, _ -> obj }
        "copy" -> PyCallable { _, _ ->
          val cp = PySurface(obj.width, obj.height)
          cp.canvas.drawBitmap(obj.bitmap, 0f, 0f, null)
          cp.alpha = obj.alpha
          cp
        }
        "subsurface" -> PyCallable { args, _ ->
          val r = if (args.size == 1) toPyRect(args[0]) else toPyRect(args)
          val sx = r.x.toInt().coerceIn(0, obj.width - 1)
          val sy = r.y.toInt().coerceIn(0, obj.height - 1)
          val sw = r.w.toInt().coerceIn(1, obj.width - sx)
          val sh = r.h.toInt().coerceIn(1, obj.height - sy)
          val sub = PySurface(sw, sh)
          val subBmp = Bitmap.createBitmap(obj.bitmap, sx, sy, sw, sh)
          sub.canvas.drawBitmap(subBmp, 0f, 0f, null)
          subBmp.recycle()
          sub
        }
        "get_width" -> PyCallable { _, _ -> obj.width }
        "get_height" -> PyCallable { _, _ -> obj.height }
        "get_size" -> PyCallable { _, _ -> mutableListOf<Any?>(obj.width, obj.height) }
        "get_rect" -> PyCallable { _, kw ->
          val r = PyRect(0f, 0f, obj.width.toFloat(), obj.height.toFloat())
          kw["topleft"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat(); r.y = toDouble(l[1]).toFloat() } }
          kw["center"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat() - r.w / 2f; r.y = toDouble(l[1]).toFloat() - r.h / 2f } }
          kw["midtop"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat() - r.w / 2f; r.y = toDouble(l[1]).toFloat() } }
          kw["midbottom"]?.let { val l = it as? List<*>; if (l != null) { r.x = toDouble(l[0]).toFloat() - r.w / 2f; r.y = toDouble(l[1]).toFloat() - r.h } }
          kw["x"]?.let { r.x = toDouble(it).toFloat() }
          kw["y"]?.let { r.y = toDouble(it).toFloat() }
          r
        }
        "set_alpha" -> PyCallable { a, _ -> obj.alpha = toInt(a.firstOrNull() ?: 255).coerceIn(0, 255); null }
        "get_alpha" -> PyCallable { _, _ -> obj.alpha }
        "set_colorkey" -> PyCallable { a, _ ->
          val keyCol = a.firstOrNull()?.let { parsePyColor(it) }
          obj.colorKey = keyCol
          if (keyCol != null) {
            val rgbKey = keyCol and 0x00FFFFFF
            val px = IntArray(obj.width * obj.height)
            obj.bitmap.getPixels(px, 0, obj.width, 0, 0, obj.width, obj.height)
            for (i in px.indices) {
              if ((px[i] and 0x00FFFFFF) == rgbKey) px[i] = Color.TRANSPARENT
            }
            obj.bitmap.setPixels(px, 0, obj.width, 0, 0, obj.width, obj.height)
          }
          null
        }
        "get_at" -> PyCallable { a, _ ->
          val pt = a.firstOrNull() as? List<*> ?: listOf(0, 0)
          val px = toInt(pt.getOrNull(0)).coerceIn(0, obj.width - 1)
          val py = toInt(pt.getOrNull(1)).coerceIn(0, obj.height - 1)
          val c = obj.bitmap.getPixel(px, py)
          mutableListOf<Any?>(Color.red(c), Color.green(c), Color.blue(c), Color.alpha(c))
        }
        "set_at" -> PyCallable { a, _ ->
          val pt = a.getOrNull(0) as? List<*> ?: listOf(0, 0)
          val px = toInt(pt.getOrNull(0))
          val py = toInt(pt.getOrNull(1))
          if (px in 0 until obj.width && py in 0 until obj.height) {
            obj.bitmap.setPixel(px, py, parsePyColor(a.getOrNull(1)))
          }
          null
        }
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
        "center" -> mutableListOf<Any?>((obj.x + obj.w / 2f).toInt(), (obj.y + obj.h / 2f).toInt())
        "topleft" -> mutableListOf<Any?>(obj.x.toInt(), obj.y.toInt())
        "topright" -> mutableListOf<Any?>((obj.x + obj.w).toInt(), obj.y.toInt())
        "bottomleft" -> mutableListOf<Any?>(obj.x.toInt(), (obj.y + obj.h).toInt())
        "bottomright" -> mutableListOf<Any?>((obj.x + obj.w).toInt(), (obj.y + obj.h).toInt())
        "midtop" -> mutableListOf<Any?>((obj.x + obj.w / 2f).toInt(), obj.y.toInt())
        "midbottom" -> mutableListOf<Any?>((obj.x + obj.w / 2f).toInt(), (obj.y + obj.h).toInt())
        "midleft" -> mutableListOf<Any?>(obj.x.toInt(), (obj.y + obj.h / 2f).toInt())
        "midright" -> mutableListOf<Any?>((obj.x + obj.w).toInt(), (obj.y + obj.h / 2f).toInt())
        "size" -> mutableListOf<Any?>(obj.w.toInt(), obj.h.toInt())
        "colliderect" -> PyCallable { args, _ ->
          val o = toPyRect(args.firstOrNull())
          obj.x < o.x + o.w && obj.x + obj.w > o.x && obj.y < o.y + o.h && obj.y + obj.h > o.y
        }
        "collidepoint" -> PyCallable { args, _ ->
          val px: Float; val py: Float
          if (args.size >= 2) { px = toDouble(args[0]).toFloat(); py = toDouble(args[1]).toFloat() }
          else {
            val pt = args.firstOrNull() as? List<*> ?: return@PyCallable false
            px = toDouble(pt.getOrNull(0)).toFloat(); py = toDouble(pt.getOrNull(1)).toFloat()
          }
          px >= obj.x && px < obj.x + obj.w && py >= obj.y && py < obj.y + obj.h
        }
        "move" -> PyCallable { args, _ ->
          PyRect(obj.x + toDouble(args.getOrNull(0)).toFloat(), obj.y + toDouble(args.getOrNull(1)).toFloat(), obj.w, obj.h)
        }
        "move_ip" -> PyCallable { args, _ ->
          obj.x += toDouble(args.getOrNull(0)).toFloat()
          obj.y += toDouble(args.getOrNull(1)).toFloat()
          null
        }
        "inflate" -> PyCallable { args, _ ->
          val dw = toDouble(args.getOrNull(0)).toFloat()
          val dh = toDouble(args.getOrNull(1)).toFloat()
          PyRect(obj.x - dw / 2f, obj.y - dh / 2f, obj.w + dw, obj.h + dh)
        }
        "inflate_ip" -> PyCallable { args, _ ->
          val dw = toDouble(args.getOrNull(0)).toFloat()
          val dh = toDouble(args.getOrNull(1)).toFloat()
          obj.x -= dw / 2f; obj.y -= dh / 2f; obj.w += dw; obj.h += dh
          null
        }
        "clamp_ip" -> PyCallable { args, _ ->
          val bounds = toPyRect(args.firstOrNull())
          obj.x = obj.x.coerceIn(bounds.x, (bounds.x + bounds.w - obj.w).coerceAtLeast(bounds.x))
          obj.y = obj.y.coerceIn(bounds.y, (bounds.y + bounds.h - obj.h).coerceAtLeast(bounds.y))
          null
        }
        "copy" -> PyCallable { _, _ -> PyRect(obj.x, obj.y, obj.w, obj.h) }
        else -> null
      }
      is MutableList<*> -> when (attr) {
        "append" -> PyCallable { a, _ -> (obj as MutableList<Any?>).add(a.firstOrNull()); null }
        "extend" -> PyCallable { a, _ -> (obj as MutableList<Any?>).addAll(toIterableList(a.firstOrNull())); null }
        "insert" -> PyCallable { a, _ ->
          val l = obj as MutableList<Any?>
          val idx = toInt(a.getOrNull(0)).coerceIn(0, l.size)
          l.add(idx, a.getOrNull(1)); null
        }
        "remove" -> PyCallable { a, _ ->
          val target = a.firstOrNull()
          val l = obj as MutableList<Any?>
          val idx = l.indexOfFirst { pyEquals(it, target) }
          if (idx >= 0) l.removeAt(idx)
          null
        }
        "pop" -> PyCallable { a, _ ->
          val l = obj as MutableList<Any?>
          if (l.isEmpty()) null else l.removeAt(if (a.isEmpty()) l.lastIndex else toInt(a[0]).let { if (it < 0) l.size + it else it }.coerceIn(0, l.lastIndex))
        }
        "clear" -> PyCallable { _, _ -> (obj as MutableList<Any?>).clear(); null }
        "copy" -> PyCallable { _, _ -> (obj as List<Any?>).toMutableList() }
        "index" -> PyCallable { a, _ ->
          val t = a.firstOrNull()
          (obj as List<Any?>).indexOfFirst { pyEquals(it, t) }
        }
        "count" -> PyCallable { a, _ ->
          val t = a.firstOrNull()
          (obj as List<Any?>).count { pyEquals(it, t) }
        }
        "sort" -> PyCallable { _, kw ->
          val l = obj as MutableList<Any?>
          val keyFn = kw["key"] as? PyCallable
          val rev = isTruthy(kw["reverse"])
          val sorted = if (keyFn != null) l.sortedBy { pyCompareKey(keyFn.call(listOf(it), emptyMap())) }
          else l.sortedBy { pyCompareKey(it) }
          l.clear(); l.addAll(if (rev) sorted.reversed() else sorted); null
        }
        "reverse" -> PyCallable { _, _ -> (obj as MutableList<Any?>).reverse(); null }
        else -> null
      }
      is MutableMap<*, *> -> when (attr) {
        "get" -> PyCallable { a, _ ->
          val k = a.getOrNull(0); val def = a.getOrNull(1)
          if ((obj as Map<*, *>).containsKey(k)) obj[k] else def
        }
        "keys" -> PyCallable { _, _ -> (obj as Map<Any?, Any?>).keys.toMutableList() }
        "values" -> PyCallable { _, _ -> (obj as Map<Any?, Any?>).values.toMutableList() }
        "items" -> PyCallable { _, _ ->
          (obj as Map<Any?, Any?>).entries.map { (k, v) -> mutableListOf(k, v) as Any? }.toMutableList()
        }
        "update" -> PyCallable { a, _ ->
          val other = a.firstOrNull() as? Map<*, *>
          if (other != null) (obj as MutableMap<Any?, Any?>).putAll(other)
          null
        }
        "setdefault" -> PyCallable { a, _ ->
          val m = obj as MutableMap<Any?, Any?>
          val k = a.getOrNull(0)
          if (!m.containsKey(k)) m[k] = a.getOrNull(1)
          m[k]
        }
        "pop" -> PyCallable { a, _ ->
          val m = obj as MutableMap<Any?, Any?>
          val k = a.getOrNull(0)
          if (m.containsKey(k)) m.remove(k) else a.getOrNull(1)
        }
        "clear" -> PyCallable { _, _ -> (obj as MutableMap<Any?, Any?>).clear(); null }
        "copy" -> PyCallable { _, _ -> (obj as Map<Any?, Any?>).toMutableMap() }
        else -> null
      }
      is MutableSet<*> -> when (attr) {
        "add" -> PyCallable { a, _ -> (obj as MutableSet<Any?>).add(a.firstOrNull()); null }
        "remove", "discard" -> PyCallable { a, _ -> (obj as MutableSet<Any?>).remove(a.firstOrNull()); null }
        "clear" -> PyCallable { _, _ -> (obj as MutableSet<Any?>).clear(); null }
        else -> null
      }
      is String -> when (attr) {
        "upper" -> PyCallable { _, _ -> obj.uppercase() }
        "lower" -> PyCallable { _, _ -> obj.lowercase() }
        "title" -> PyCallable { _, _ -> obj.split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } } }
        "capitalize" -> PyCallable { _, _ -> obj.replaceFirstChar { it.uppercase() } }
        "strip" -> PyCallable { a, _ -> if (a.isEmpty()) obj.trim() else obj.trim(*pyStr(a[0]).toCharArray()) }
        "lstrip" -> PyCallable { _, _ -> obj.trimStart() }
        "rstrip" -> PyCallable { _, _ -> obj.trimEnd() }
        "startswith" -> PyCallable { a, _ -> obj.startsWith(pyStr(a.firstOrNull())) }
        "endswith" -> PyCallable { a, _ -> obj.endsWith(pyStr(a.firstOrNull())) }
        "replace" -> PyCallable { a, _ -> obj.replace(pyStr(a.getOrNull(0)), pyStr(a.getOrNull(1))) }
        "find" -> PyCallable { a, _ -> obj.indexOf(pyStr(a.firstOrNull())) }
        "isdigit" -> PyCallable { _, _ -> obj.isNotEmpty() && obj.all { it.isDigit() } }
        "isalpha" -> PyCallable { _, _ -> obj.isNotEmpty() && obj.all { it.isLetter() } }
        "split" -> PyCallable { a, _ ->
          if (a.isEmpty() || a[0] == null) obj.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
          else obj.split(pyStr(a[0])).toMutableList()
        }
        "splitlines" -> PyCallable { _, _ -> obj.split("\n").toMutableList() }
        "join" -> PyCallable { a, _ -> toIterableList(a.firstOrNull()).joinToString(obj) { pyStr(it) } }
        "encode" -> PyCallable { _, _ -> obj.toByteArray(Charsets.UTF_8) }
        "format" -> PyCallable { a, _ ->
          var res = obj
          var idx = 0
          res = Regex("\\{([^}]*)\\}").replace(res) {
            val replacement = a.getOrNull(idx++)
            pyStr(replacement)
          }
          res
        }
        else -> null
      }
      is ByteArray -> when (attr) {
        "decode" -> PyCallable { _, _ -> String(obj, Charsets.UTF_8) }
        "hex" -> PyCallable { _, _ -> obj.joinToString("") { "%02x".format(it) } }
        "startswith" -> PyCallable { a, _ ->
          val pref = (a.firstOrNull() as? ByteArray) ?: pyStr(a.firstOrNull()).toByteArray()
          obj.size >= pref.size && pref.indices.all { obj[it] == pref[it] }
        }
        "endswith" -> PyCallable { a, _ ->
          val suf = (a.firstOrNull() as? ByteArray) ?: pyStr(a.firstOrNull()).toByteArray()
          obj.size >= suf.size && suf.indices.all { obj[obj.size - suf.size + it] == suf[it] }
        }
        "strip" -> PyCallable { _, _ -> String(obj, Charsets.UTF_8).trim().toByteArray(Charsets.UTF_8) }
        else -> null
      }
      else -> null
    }
  }

  private fun evalIndex(container: Any?, key: Any?): Any? {
    if (container is PyObject && container.typeName == "KeyState") {
      return isKeyDown(toInt(key))
    }
    if (container is PyObject && container.fields.containsKey("_is_ctypes_array")) {
      val items = container.fields["_items"] as? List<*>
      if (items != null) {
        val i = toInt(key).let { if (it < 0) items.size + it else it }
        return items.getOrNull(i)
      }
    }
    if (container is PyObject) {
      val getItem = container.lookupAttr("__getitem__") as? PyCallable
      if (getItem != null) return getItem.call(listOf(key), emptyMap())
    }
    return when (container) {
      is PyRect -> when (toInt(key)) {
        0 -> container.x.toInt(); 1 -> container.y.toInt(); 2 -> container.w.toInt(); 3 -> container.h.toInt()
        else -> null
      }
      is List<*> -> {
        val i = toInt(key).let { if (it < 0) container.size + it else it }
        container.getOrNull(i)
      }
      is ByteArray -> {
        val i = toInt(key).let { if (it < 0) container.size + it else it }
        if (i in container.indices) container[i].toInt() and 0xFF else null
      }
      is Map<*, *> -> container[key]
      is String -> {
        val i = toInt(key).let { if (it < 0) container.length + it else it }
        container.getOrNull(i)?.toString()
      }
      else -> null
    }
  }

  private fun evalSlice(container: Any?, startArg: Int?, stopArg: Int?, stepArg: Int): Any? {
    val step = if (stepArg == 0) 1 else stepArg
    val size =
      when (container) {
        is List<*> -> container.size
        is String -> container.length
        is ByteArray -> container.size
        else -> return null
      }
    val defStart = if (step > 0) 0 else size - 1
    val defStop = if (step > 0) size else -1
    var start = startArg?.let { if (it < 0) size + it else it } ?: defStart
    var stop = stopArg?.let { if (it < 0) size + it else it } ?: defStop
    if (step > 0) {
      start = start.coerceIn(0, size)
      stop = stop.coerceIn(0, size)
    } else {
      start = start.coerceIn(-1, size - 1)
      stop = stop.coerceIn(-1, size - 1)
    }

    val indices = mutableListOf<Int>()
    var i = start
    if (step > 0) {
      while (i < stop) { indices.add(i); i += step }
    } else {
      while (i > stop) { indices.add(i); i += step }
    }
    return when (container) {
      is List<*> -> indices.map { container[it] }.toMutableList()
      is String -> buildString { indices.forEach { append(container[it]) } }
      is ByteArray -> ByteArray(indices.size) { idx -> container[indices[idx]] }
      else -> null
    }
  }

  private fun evalBinOp(l: Any?, op: String, r: Any?): Any? {
    return when (op) {
      "+" -> when {
        l is String || r is String -> pyStr(l) + pyStr(r)
        l is List<*> && r is List<*> -> (l + r).toMutableList()
        l is ByteArray && r is ByteArray -> l + r
        l is Int && r is Int -> l + r
        else -> toDouble(l) + toDouble(r)
      }
      "-" -> if (l is Int && r is Int) l - r else toDouble(l) - toDouble(r)
      "*" -> when {
        PyCtypesSdl2.isCtypesType(l) && r is Number -> PyCtypesSdl2.makeCtypesArrayType(l, r.toInt())
        PyCtypesSdl2.isCtypesType(r) && l is Number -> PyCtypesSdl2.makeCtypesArrayType(r, l.toInt())
        l is String && r is Int -> l.repeat(r.coerceAtLeast(0))
        l is Int && r is String -> r.repeat(l.coerceAtLeast(0))
        l is ByteArray && r is Int -> ByteArray(l.size * r.coerceAtLeast(0)) { i -> l[i % l.size] }
        l is List<*> && r is Int -> {
          val out = mutableListOf<Any?>()
          repeat(r.coerceAtLeast(0)) { out.addAll(l) }
          out
        }
        l is Int && r is Int -> l * r
        else -> toDouble(l) * toDouble(r)
      }
      "/" -> {
        if (l is PyObject && l.typeName == "Path") {
          val fn = l.lookupAttr("__div__") as? PyCallable
          return fn?.call(listOf(r), emptyMap())
        }
        val d = toDouble(r); if (d == 0.0) 0.0 else toDouble(l) / d
      }
      "//" -> { val d = toInt(r); if (d == 0) 0 else Math.floorDiv(toInt(l), d) }
      "%" -> {
        if (l is String) {
          val args = if (r is List<*>) r else listOf(r)
          var idx = 0
          return Regex("%([0-9.]*[dfsxX%])").replace(l) { m ->
            val token = m.groupValues[1]
            if (token == "%") "%" else formatPythonValue(args.getOrNull(idx++), token)
          }
        }
        val d = toInt(r); if (d == 0) 0 else Math.floorMod(toInt(l), d)
      }
      "**" -> toDouble(l).pow(toDouble(r))
      "&" -> toInt(l) and toInt(r)
      "|" -> toInt(l) or toInt(r)
      "^" -> toInt(l) xor toInt(r)
      "<<" -> toInt(l) shl toInt(r)
      ">>" -> toInt(l) shr toInt(r)
      "==" -> pyEquals(l, r)
      "!=" -> !pyEquals(l, r)
      "<" -> toDouble(l) < toDouble(r)
      "<=" -> toDouble(l) <= toDouble(r)
      ">" -> toDouble(l) > toDouble(r)
      ">=" -> toDouble(l) >= toDouble(r)
      "in" -> when (r) {
        is Collection<*> -> r.any { pyEquals(it, l) }
        is Map<*, *> -> r.containsKey(l)
        is String -> r.contains(pyStr(l))
        else -> false
      }
      "not in" -> !isTruthy(evalBinOp(l, "in", r))
      "is" -> l === r || (l == null && r == null) || (l is Boolean && r is Boolean && l == r)
      "is not" -> !isTruthy(evalBinOp(l, "is", r))
      else -> null
    }
  }

  private fun checkIsInstance(v: Any?, cls: Any?): Boolean {
    if (cls is List<*>) return cls.any { checkIsInstance(v, it) }
    if (v is PyObject && cls is PyClass) {
      var c: PyClass? = v.pyClass
      val stack = ArrayDeque<PyClass>()
      if (c != null) stack.addLast(c)
      while (stack.isNotEmpty()) {
        val cur = stack.removeFirst()
        if (cur === cls) return true
        stack.addAll(cur.bases)
      }
    }
    return false
  }

  private fun toIterableList(v: Any?): List<Any?> =
    when (v) {
      is List<*> -> v.toList()
      is Set<*> -> v.toList()
      is Map<*, *> -> v.keys.toList()
      is String -> v.map { it.toString() }
      is ByteArray -> v.map { it.toInt() and 0xFF }
      is PyRect -> listOf(v.x.toInt(), v.y.toInt(), v.w.toInt(), v.h.toInt())
      is PyObject -> {
        when {
          v.typeName == "Group" -> {
            @Suppress("UNCHECKED_CAST")
            (v.lookupAttr("sprites") as? PyCallable)?.call(emptyList(), emptyMap()) as? List<Any?> ?: emptyList()
          }
          v.typeName == "TextIOWrapper" -> {
            (v.fields["__raw__"] as? PyFileHandle)?.readlines() ?: emptyList()
          }
          v.fields.containsKey("_is_ctypes_array") -> {
            (v.fields["_items"] as? List<*>) ?: emptyList()
          }
          else -> emptyList()
        }
      }
      else -> emptyList()
    }

  private data class PySortKey(val kind: Int, val num: Double, val str: String) : Comparable<PySortKey> {
    override fun compareTo(other: PySortKey): Int {
      val kCmp = kind.compareTo(other.kind)
      if (kCmp != 0) return kCmp
      return if (kind == 0) num.compareTo(other.num) else str.compareTo(other.str)
    }
  }

  private fun pyCompareKey(v: Any?): PySortKey =
    when (v) {
      is Number -> PySortKey(0, v.toDouble(), "")
      is Boolean -> PySortKey(0, if (v) 1.0 else 0.0, "")
      else -> PySortKey(1, 0.0, pyStr(v))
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
      is String -> v.toIntOrNull() ?: v.toDoubleOrNull()?.toInt() ?: 0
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
      is ByteArray -> String(v, Charsets.UTF_8)
      is List<*> -> v.joinToString(", ", "[", "]") { pyStr(it) }
      is PyRect -> "Rect(${v.x.toInt()}, ${v.y.toInt()}, ${v.w.toInt()}, ${v.h.toInt()})"
      is PyObject -> (v.lookupAttr("__str__") as? PyCallable)?.call(emptyList(), emptyMap())?.toString()
        ?: "<${v.typeName}>"
      else -> v.toString()
    }

  private fun jsonStringToPy(jsonStr: String): Any? {
    val trimmed = jsonStr.trim()
    return when {
      trimmed.startsWith("{") -> jsonObjToMap(JSONObject(trimmed))
      trimmed.startsWith("[") -> jsonArrToList(JSONArray(trimmed))
      trimmed == "true" -> true
      trimmed == "false" -> false
      trimmed == "null" -> null
      else -> trimmed.removeSurrounding("\"")
    }
  }

  private fun jsonObjToMap(obj: JSONObject): MutableMap<Any?, Any?> {
    val map = mutableMapOf<Any?, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      map[k] = fromJsonValue(obj.get(k))
    }
    return map
  }

  private fun jsonArrToList(arr: JSONArray): MutableList<Any?> =
    (0 until arr.length()).map { fromJsonValue(arr.get(it)) }.toMutableList()

  private fun fromJsonValue(v: Any?): Any? =
    when (v) {
      null, JSONObject.NULL -> null
      is JSONObject -> jsonObjToMap(v)
      is JSONArray -> jsonArrToList(v)
      else -> v
    }

  private fun pyToJsonString(v: Any?): String =
    when (v) {
      null -> "null"
      is Boolean, is Number -> v.toString()
      is String -> JSONObject.quote(v)
      is List<*> -> JSONArray(v.map { pyToJsonRaw(it) }).toString(2)
      is Map<*, *> -> {
        val obj = JSONObject()
        v.forEach { (k, vl) -> obj.put(pyStr(k), pyToJsonRaw(vl)) }
        obj.toString(2)
      }
      else -> JSONObject.quote(pyStr(v))
    }

  private fun pyToJsonRaw(v: Any?): Any? =
    when (v) {
      null -> JSONObject.NULL
      is Boolean, is Number, is String -> v
      is List<*> -> JSONArray(v.map { pyToJsonRaw(it) })
      is Map<*, *> -> JSONObject().apply { v.forEach { (k, vl) -> put(pyStr(k), pyToJsonRaw(vl)) } }
      else -> pyStr(v)
    }
}
