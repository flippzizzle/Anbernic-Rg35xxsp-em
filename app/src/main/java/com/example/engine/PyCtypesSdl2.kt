package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/**
 * Pure-Kotlin ctypes + SDL2 / SDL2_ttf / SDL2_image / SDL2_mixer / libc bridge.
 * Lets Anbernic RG35XXSP native Python+ctypes+SDL2 games execute directly on Android's
 * 640x480 virtual display without native Linux .so binaries.
 */
internal object PyCtypesSdl2 {

  // Standard SDL2 pixel format constants
  private const val SDL_PIXELFORMAT_RGB565 = 0x15151002
  private const val SDL_PIXELFORMAT_RGB24 = 0x17101803
  private const val SDL_PIXELFORMAT_RGB888 = 0x16161804
  private const val SDL_PIXELFORMAT_ARGB8888 = 0x16362004
  private const val SDL_PIXELFORMAT_RGBA8888 = 0x16462004
  private const val SDL_PIXELFORMAT_ABGR8888 = 0x16762004
  private const val SDL_PIXELFORMAT_BGRA8888 = 0x16862004

  // Standard SDL2 event constants
  const val SDL_QUIT = 0x100
  const val SDL_KEYDOWN = 0x300
  const val SDL_KEYUP = 0x301
  const val SDL_TEXTINPUT = 0x303
  const val SDL_JOYAXISMOTION = 0x600
  const val SDL_JOYHATMOTION = 0x602
  const val SDL_JOYBUTTONDOWN = 0x603
  const val SDL_JOYBUTTONUP = 0x604
  const val SDL_CONTROLLERAXISMOTION = 0x650
  const val SDL_CONTROLLERBUTTONDOWN = 0x651
  const val SDL_CONTROLLERBUTTONUP = 0x652

  // SDL_Hat bitmask constants
  private const val SDL_HAT_UP = 1
  private const val SDL_HAT_RIGHT = 2
  private const val SDL_HAT_DOWN = 4
  private const val SDL_HAT_LEFT = 8

  private class SdlTexture(
    val width: Int,
    val height: Int,
    val format: Int,
    val surface: PygameMiniRuntime.PySurface = PygameMiniRuntime.PySurface(width, height),
  ) {
    var alphaMod: Int = 255
    var colorModR: Int = 255
    var colorModG: Int = 255
    var colorModB: Int = 255
    var blendMode: Int = 0
  }

  private class SdlRenderer(
    var logicalW: Int,
    var logicalH: Int,
    var displaySurface: PygameMiniRuntime.PySurface,
  ) {
    var drawR: Int = 0
    var drawG: Int = 0
    var drawB: Int = 0
    var drawA: Int = 255
    var blendMode: Int = 0
    var target: SdlTexture? = null
    var clipRect: RectF? = null
    var scaleX: Float = 1f
    var scaleY: Float = 1f

    fun activeSurface(): PygameMiniRuntime.PySurface = target?.surface ?: displaySurface

    fun drawColorInt(): Int = Color.argb(drawA.coerceIn(0, 255), drawR.coerceIn(0, 255), drawG.coerceIn(0, 255), drawB.coerceIn(0, 255))
  }

  private class SdlFont(val paint: Paint)

  private class CtypesBuffer(val bytes: ByteArray) {
    fun getIntLE(offset: Int): Int {
      if (offset < 0 || offset + 4 > bytes.size) return 0
      return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    fun setIntLE(offset: Int, value: Int) {
      if (offset < 0 || offset + 4 > bytes.size) return
      ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
    }

    fun setShortLE(offset: Int, value: Short) {
      if (offset < 0 || offset + 2 > bytes.size) return
      ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(value)
    }

    fun setByte(offset: Int, value: Int) {
      if (offset in bytes.indices) bytes[offset] = value.toByte()
    }
  }

  private class CtypesArrayType(val elemTypeName: String, val elemSize: Int, val length: Int) :
    PygameMiniRuntime.PyCallable {
    override fun call(args: List<Any?>, kwargs: Map<String, Any?>): Any {
      val list = MutableList<Any?>(length) { idx ->
        val initVal = args.getOrNull(idx)
        when {
          initVal != null -> initVal
          elemTypeName.contains("float") || elemTypeName.contains("double") -> 0.0
          elemTypeName == "c_bool" -> false
          else -> 0
        }
      }
      val fields = mutableMapOf<String, Any?>(
        "_items" to list,
        "_elemSize" to elemSize,
        "_length" to length,
        "_elemType" to elemTypeName,
        "_is_ctypes_array" to true,
        "raw" to ByteArray(length * elemSize),
      )
      return PygameMiniRuntime.PyObject("CtypesArray", fields)
    }
  }

  internal fun makeCtypesArrayType(typeObj: Any?, count: Int): Any? {
    if (count < 0) return null
    val typeName =
      when (typeObj) {
        is PygameMiniRuntime.PyObject -> typeObj.fields["_ctype_name"]?.toString() ?: typeObj.typeName
        is PygameMiniRuntime.PyClass -> typeObj.name
        else -> return null
      }
    val size = ctypesTypeSize(typeName)
    return CtypesArrayType(typeName, size, count)
  }

  internal fun isCtypesType(obj: Any?): Boolean =
    obj is PygameMiniRuntime.PyObject && obj.fields.containsKey("_ctype_name")

  internal fun ctypesTypeSize(name: String): Int =
    when (name) {
      "c_bool", "c_char", "c_byte", "c_ubyte", "c_int8", "c_uint8" -> 1
      "c_short", "c_ushort", "c_int16", "c_uint16", "c_wchar" -> 2
      "c_int", "c_uint", "c_int32", "c_uint32", "c_float" -> 4
      "c_long", "c_ulong", "c_longlong", "c_ulonglong", "c_int64", "c_uint64", "c_double",
      "c_size_t", "c_ssize_t", "c_void_p", "c_char_p", "c_wchar_p" -> 8
      else -> 4
    }

  internal fun defaultValueForCtype(typeSpec: Any?): Any? {
    if (typeSpec is CtypesArrayType) return typeSpec.call(emptyList(), emptyMap())
    if (typeSpec is PygameMiniRuntime.PyClass) return typeSpec.call(emptyList(), emptyMap())
    val name = (typeSpec as? PygameMiniRuntime.PyObject)?.fields?.get("_ctype_name")?.toString() ?: return 0
    return when (name) {
      "c_float", "c_double" -> 0.0
      "c_bool" -> false
      "c_char", "c_char_p", "c_wchar_p" -> ""
      "c_void_p" -> null
      else -> 0
    }
  }

  internal fun initCtypesStructFields(cls: PygameMiniRuntime.PyClass, inst: PygameMiniRuntime.PyObject, args: List<Any?>, kwargs: Map<String, Any?>) {
    val fieldsDef = cls.findMethod("_fields_") as? List<*> ?: return
    fieldsDef.forEachIndexed { idx, entry ->
      val pair = entry as? List<*> ?: return@forEachIndexed
      val fName = pair.getOrNull(0)?.toString() ?: return@forEachIndexed
      val fType = pair.getOrNull(1)
      val supplied =
        when {
          idx < args.size -> args[idx]
          kwargs.containsKey(fName) -> kwargs[fName]
          else -> defaultValueForCtype(fType)
        }
      inst.fields[fName] = supplied
    }
    inst.fields["_is_ctypes_struct"] = true
  }

  internal fun isCtypesStructClass(cls: PygameMiniRuntime.PyClass): Boolean {
    if (cls.findMethod("_fields_") is List<*>) return true
    var q = ArrayDeque<PygameMiniRuntime.PyClass>().apply { addAll(cls.bases) }
    while (q.isNotEmpty()) {
      val cur = q.removeFirst()
      if (cur.name == "Structure" || cur.name == "Union") return true
      q.addAll(cur.bases)
    }
    return false
  }

  /**
   * Builds and returns (`ctypes`, `ctypes.util`, `sdl2`) modules bound to the given runtime.
   */
  internal fun buildModules(
    runtime: PygameMiniRuntime,
    dirRoot: File,
    resolveFile: (String, File) -> File?,
    toInt: (Any?) -> Int,
    toDouble: (Any?) -> Double,
    pyStr: (Any?) -> String,
    isTruthy: (Any?) -> Boolean,
    toIterableList: (Any?) -> List<Any?>,
    onPresent: (PygameMiniRuntime.PySurface) -> Unit,
    isRunning: () -> Boolean,
    stopSignal: () -> Nothing,
    pollHardwareEvent: () -> PygameMiniRuntime.PyObject?,
    getTicksMs: () -> Long,
    getHatVector: () -> Pair<Int, Int>,
    isButtonDown: (SpButton) -> Boolean,
    onLog: (LogLevel, String) -> Unit,
  ): Map<String, PygameMiniRuntime.PyObject> {

    fun makeCType(name: String): PygameMiniRuntime.PyObject {
      lateinit var ctypeObj: PygameMiniRuntime.PyObject
      ctypeObj = PygameMiniRuntime.PyObject(
        "ctype",
        mutableMapOf(
          "_ctype_name" to name,
          "_ctype_size" to ctypesTypeSize(name),
          "__call__" to PygameMiniRuntime.PyCallable { args, _ ->
            val raw = args.firstOrNull()
            val v =
              when (name) {
                "c_float", "c_double" -> toDouble(raw)
                "c_bool" -> isTruthy(raw)
                "c_char", "c_char_p", "c_wchar_p" -> when (raw) {
                  is ByteArray -> raw
                  null -> null
                  else -> pyStr(raw)
                }
                "c_void_p" -> raw
                else -> if (raw == null) 0 else toInt(raw)
              }
            PygameMiniRuntime.PyObject(
              name,
              mutableMapOf(
                "value" to v,
                "_ctype_name" to name,
                "_ctype_size" to ctypesTypeSize(name),
              ),
            )
          },
          "in_dll" to PygameMiniRuntime.PyCallable { _, _ ->
            PygameMiniRuntime.PyObject(name, mutableMapOf("value" to 0, "_ctype_name" to name))
          },
          "from_address" to PygameMiniRuntime.PyCallable { _, _ ->
            PygameMiniRuntime.PyObject(name, mutableMapOf("value" to 0, "_ctype_name" to name))
          },
        ),
      )
      return ctypeObj
    }

    fun unwrapPointer(arg: Any?): Any? {
      if (arg is PygameMiniRuntime.PyObject) {
        if (arg.fields.containsKey("_ref")) return arg.fields["_ref"]
        if (arg.fields.containsKey("contents") && arg.typeName == "pointer") return arg.fields["contents"]
      }
      return arg
    }

    fun writeOutScalar(ptr: Any?, newVal: Any?) {
      val target = unwrapPointer(ptr)
      if (target is PygameMiniRuntime.PyObject) {
        target.fields["value"] = newVal
      } else if (target is MutableList<*> && target.isNotEmpty()) {
        @Suppress("UNCHECKED_CAST")
        (target as MutableList<Any?>)[0] = newVal
      }
    }

    fun readBytesLike(raw: Any?): ByteArray? =
      when (raw) {
        is ByteArray -> raw
        is CtypesBuffer -> raw.bytes
        is PygameMiniRuntime.PyObject -> {
          val ref = unwrapPointer(raw)
          if (ref !== raw) readBytesLike(ref)
          else {
            val rawArr = raw.fields["_raw_buf"] as? ByteArray ?: raw.fields["raw"] as? ByteArray
            if (rawArr != null) rawArr
            else {
              val items = raw.fields["_items"] as? List<*>
              if (items != null) {
                val elemSize = toInt(raw.fields["_elemSize"] ?: 4).coerceIn(1, 8)
                val out = ByteArray(items.size * elemSize)
                val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                items.forEach { elem ->
                  val v = toInt(elem)
                  when (elemSize) {
                    1 -> bb.put(v.toByte())
                    2 -> bb.putShort(v.toShort())
                    else -> bb.putInt(v)
                  }
                }
                out
              } else {
                raw.fields["value"]?.let { readBytesLike(it) }
              }
            }
          }
        }
        is String -> raw.toByteArray(Charsets.ISO_8859_1)
        is List<*> -> ByteArray(raw.size) { toInt(raw[it]).toByte() }
        else -> null
      }

    fun readStringArg(raw: Any?): String {
      val obj = unwrapPointer(raw)
      return when (obj) {
        is ByteArray -> String(obj, Charsets.UTF_8).trimEnd('\u0000')
        is String -> obj.trimEnd('\u0000')
        is PygameMiniRuntime.PyObject -> {
          val rawBuf = obj.fields["_raw_buf"] as? ByteArray ?: obj.fields["raw"] as? ByteArray
          if (rawBuf != null) String(rawBuf, Charsets.UTF_8).trimEnd('\u0000')
          else obj.fields["value"]?.let { readStringArg(it) } ?: pyStr(obj)
        }
        null -> ""
        else -> pyStr(obj)
      }
    }

    fun readRectArg(raw: Any?): RectF? {
      val obj = unwrapPointer(raw) ?: return null
      return when (obj) {
        is PygameMiniRuntime.PyRect -> RectF(obj.x, obj.y, obj.x + obj.w, obj.y + obj.h)
        is PygameMiniRuntime.PyObject -> {
          if (obj.fields.containsKey("x") && obj.fields.containsKey("w")) {
            val x = toDouble(obj.fields["x"]).toFloat()
            val y = toDouble(obj.fields["y"]).toFloat()
            val w = toDouble(obj.fields["w"]).toFloat()
            val h = toDouble(obj.fields["h"]).toFloat()
            RectF(x, y, x + w, y + h)
          } else null
        }
        is List<*> -> if (obj.size >= 4) {
          val x = toDouble(obj[0]).toFloat()
          val y = toDouble(obj[1]).toFloat()
          val w = toDouble(obj[2]).toFloat()
          val h = toDouble(obj[3]).toFloat()
          RectF(x, y, x + w, y + h)
        } else null
        else -> null
      }
    }

    fun readColorArg(a: Any?, gOpt: Any? = null, bOpt: Any? = null, aOpt: Any? = null): Int {
      if (gOpt != null && bOpt != null) {
        val r = toInt(a).coerceIn(0, 255)
        val g = toInt(gOpt).coerceIn(0, 255)
        val b = toInt(bOpt).coerceIn(0, 255)
        val al = if (aOpt != null) toInt(aOpt).coerceIn(0, 255) else 255
        return Color.argb(al, r, g, b)
      }
      return when (a) {
        is PygameMiniRuntime.PyObject -> {
          val r = toInt(a.fields["r"]).coerceIn(0, 255)
          val g = toInt(a.fields["g"]).coerceIn(0, 255)
          val b = toInt(a.fields["b"]).coerceIn(0, 255)
          val al = if (a.fields.containsKey("a")) toInt(a.fields["a"]).coerceIn(0, 255) else 255
          Color.argb(al, r, g, b)
        }
        is List<*> -> {
          val r = toInt(a.getOrNull(0)).coerceIn(0, 255)
          val g = toInt(a.getOrNull(1)).coerceIn(0, 255)
          val b = toInt(a.getOrNull(2)).coerceIn(0, 255)
          val al = if (a.size >= 4) toInt(a[3]).coerceIn(0, 255) else 255
          Color.argb(al, r, g, b)
        }
        is Number -> {
          val v = a.toInt()
          // SDL_Color packed little-endian RGBA or RGB
          val r = v and 0xFF
          val g = (v shr 8) and 0xFF
          val b = (v shr 16) and 0xFF
          val al = if ((v ushr 24) == 0) 255 else (v ushr 24) and 0xFF
          Color.argb(al, r, g, b)
        }
        else -> Color.WHITE
      }
    }

    fun decodePixelsIntoBitmap(bitmap: Bitmap, w: Int, h: Int, data: ByteArray, pitch: Int, format: Int) {
      val pixels = IntArray(w * h)
      val rowStride = if (pitch > 0) pitch else w * when (format) {
        SDL_PIXELFORMAT_RGB24 -> 3
        SDL_PIXELFORMAT_RGB565 -> 2
        else -> 4
      }
      for (y in 0 until h) {
        val rowOff = y * rowStride
        for (x in 0 until w) {
          val argb =
            when (format) {
              SDL_PIXELFORMAT_RGB565 -> {
                val p = rowOff + x * 2
                if (p + 1 < data.size) {
                  val lo = data[p].toInt() and 0xFF
                  val hi = data[p + 1].toInt() and 0xFF
                  val v = (hi shl 8) or lo
                  val r = ((v shr 11) and 0x1F) * 255 / 31
                  val g = ((v shr 5) and 0x3F) * 255 / 63
                  val b = (v and 0x1F) * 255 / 31
                  Color.argb(255, r, g, b)
                } else Color.BLACK
              }
              SDL_PIXELFORMAT_RGB24 -> {
                val p = rowOff + x * 3
                if (p + 2 < data.size) {
                  Color.argb(255, data[p].toInt() and 0xFF, data[p + 1].toInt() and 0xFF, data[p + 2].toInt() and 0xFF)
                } else Color.BLACK
              }
              SDL_PIXELFORMAT_RGBA8888 -> {
                val p = rowOff + x * 4
                if (p + 3 < data.size) {
                  val b0 = data[p].toInt() and 0xFF
                  val b1 = data[p + 1].toInt() and 0xFF
                  val b2 = data[p + 2].toInt() and 0xFF
                  val b3 = data[p + 3].toInt() and 0xFF
                  Color.argb(b0, b3, b2, b1)
                } else Color.BLACK
              }
              SDL_PIXELFORMAT_ABGR8888 -> {
                val p = rowOff + x * 4
                if (p + 3 < data.size) {
                  val r = data[p].toInt() and 0xFF
                  val g = data[p + 1].toInt() and 0xFF
                  val b = data[p + 2].toInt() and 0xFF
                  val a = data[p + 3].toInt() and 0xFF
                  Color.argb(if (a == 0) 255 else a, r, g, b)
                } else Color.BLACK
              }
              SDL_PIXELFORMAT_BGRA8888 -> {
                val p = rowOff + x * 4
                if (p + 3 < data.size) {
                  val a = data[p].toInt() and 0xFF
                  val r = data[p + 1].toInt() and 0xFF
                  val g = data[p + 2].toInt() and 0xFF
                  val b = data[p + 3].toInt() and 0xFF
                  Color.argb(if (a == 0) 255 else a, r, g, b)
                } else Color.BLACK
              }
              SDL_PIXELFORMAT_RGB888 -> {
                val p = rowOff + x * 4
                if (p + 3 < data.size) {
                  val b = data[p].toInt() and 0xFF
                  val g = data[p + 1].toInt() and 0xFF
                  val r = data[p + 2].toInt() and 0xFF
                  Color.argb(255, r, g, b)
                } else Color.BLACK
              }
              else -> {
                // ARGB8888 (little-endian: B, G, R, A)
                val p = rowOff + x * 4
                if (p + 3 < data.size) {
                  val b = data[p].toInt() and 0xFF
                  val g = data[p + 1].toInt() and 0xFF
                  val r = data[p + 2].toInt() and 0xFF
                  val a = data[p + 3].toInt() and 0xFF
                  Color.argb(a, r, g, b)
                } else Color.BLACK
              }
            }
          pixels[y * w + x] = argb
        }
      }
      bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    var activeRenderer: SdlRenderer? = null
    var lastError = ""
    val sdlScreen = PygameMiniRuntime.PySurface(PygameMiniRuntime.SCREEN_W, PygameMiniRuntime.SCREEN_H)

    fun makeFont(pathOrNull: String?, sizePx: Float): SdlFont {
      val tf =
        pathOrNull
          ?.takeIf { it.isNotBlank() }
          ?.let { resolveFile(it, dirRoot) }
          ?.takeIf { it.exists() && it.isFile }
          ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
          ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        textSize = sizePx.coerceIn(6f, 128f)
      }
      return SdlFont(paint)
    }

    fun renderTextSurface(fontObj: Any?, textRaw: Any?, fgRaw: Any?, bgRaw: Any? = null): PygameMiniRuntime.PySurface {
      val font = (fontObj as? PygameMiniRuntime.PyObject)?.fields?.get("_font") as? SdlFont
        ?: makeFont(null, 18f)
      val text = readStringArg(textRaw)
      val fg = readColorArg(fgRaw)
      val bg = bgRaw?.let { readColorArg(it) }
      font.paint.color = fg
      val w = ceil(font.paint.measureText(text)).toInt().coerceAtLeast(1)
      val fm = font.paint.fontMetrics
      val metricsH = ceil(fm.descent - fm.ascent).toInt()
      val h = if (metricsH > 0) metricsH else ceil(font.paint.textSize * 1.2f).toInt().coerceAtLeast(1)
      val ascent = if (fm.ascent < 0f) -fm.ascent else font.paint.textSize
      val surf = PygameMiniRuntime.PySurface(w, h)
      if (bg != null) surf.canvas.drawColor(bg)
      surf.canvas.drawText(text, 0f, ascent, font.paint)
      return surf
    }

    fun wrapSurface(s: PygameMiniRuntime.PySurface): PygameMiniRuntime.PyObject =
      PygameMiniRuntime.PyObject(
        "SDL_Surface",
        mutableMapOf(
          "_surface" to s,
          "w" to s.width,
          "h" to s.height,
          "pitch" to s.width * 4,
          "contents" to null,
        ),
      ).also { it.fields["contents"] = it }

    fun unwrapSurface(raw: Any?): PygameMiniRuntime.PySurface? {
      val u = unwrapPointer(raw)
      return when (u) {
        is PygameMiniRuntime.PySurface -> u
        is PygameMiniRuntime.PyObject -> (u.fields["_surface"] as? PygameMiniRuntime.PySurface)
        else -> null
      }
    }

    fun wrapTexture(t: SdlTexture): PygameMiniRuntime.PyObject =
      PygameMiniRuntime.PyObject(
        "SDL_Texture",
        mutableMapOf("_texture" to t, "w" to t.width, "h" to t.height),
      )

    fun unwrapTexture(raw: Any?): SdlTexture? {
      val u = unwrapPointer(raw)
      return (u as? PygameMiniRuntime.PyObject)?.fields?.get("_texture") as? SdlTexture
    }

    fun fillEventObject(target: Any?, ev: PygameMiniRuntime.PyObject) {
      val rawType = toInt(ev.fields["type"])
      val sdlType =
        when (rawType) {
          256 -> SDL_QUIT
          768 -> SDL_KEYDOWN
          769 -> SDL_KEYUP
          1536 -> SDL_JOYAXISMOTION
          1538 -> SDL_JOYHATMOTION
          1539 -> SDL_JOYBUTTONDOWN
          1540 -> SDL_JOYBUTTONUP
          else -> rawType
        }
      val keyCode = toInt(ev.fields["key"])
      val sdlKey = pyKeyToSdlKey(keyCode)
      val btnIdx = toInt(ev.fields["button"])
      val hatVal = (ev.fields["value"] as? List<*>)?.let {
        val hx = toInt(it.getOrNull(0))
        val hy = toInt(it.getOrNull(1))
        (if (hy > 0) SDL_HAT_UP else 0) or
          (if (hy < 0) SDL_HAT_DOWN else 0) or
          (if (hx > 0) SDL_HAT_RIGHT else 0) or
          (if (hx < 0) SDL_HAT_LEFT else 0)
      } ?: 0

      val obj = unwrapPointer(target)
      if (obj is PygameMiniRuntime.PyObject) {
        obj.fields["type"] = sdlType
        obj.fields["timestamp"] = getTicksMs().toInt()
        obj.fields["key"] = PygameMiniRuntime.PyObject(
          "SDL_KeyboardEvent",
          mutableMapOf(
            "type" to sdlType,
            "state" to if (sdlType == SDL_KEYDOWN) 1 else 0,
            "repeat" to 0,
            "keysym" to PygameMiniRuntime.PyObject(
              "SDL_Keysym",
              mutableMapOf("sym" to sdlKey, "scancode" to sdlKey, "mod" to 0),
            ),
          ),
        )
        obj.fields["jhat"] = PygameMiniRuntime.PyObject(
          "SDL_JoyHatEvent",
          mutableMapOf("type" to sdlType, "which" to 0, "hat" to 0, "value" to hatVal),
        )
        obj.fields["jbutton"] = PygameMiniRuntime.PyObject(
          "SDL_JoyButtonEvent",
          mutableMapOf(
            "type" to sdlType,
            "which" to 0,
            "button" to btnIdx,
            "state" to if (sdlType == SDL_JOYBUTTONDOWN || sdlType == SDL_KEYDOWN) 1 else 0,
          ),
        )
        obj.fields["cbutton"] = obj.fields["jbutton"]
        // Also populate raw byte buffer if Structure uses a byte padding array
        val rawBuf = obj.fields["_raw_buf"] as? ByteArray
        if (rawBuf != null && rawBuf.size >= 24) {
          val cb = CtypesBuffer(rawBuf)
          cb.setIntLE(0, sdlType)
          cb.setIntLE(4, getTicksMs().toInt())
          if (sdlType == SDL_KEYDOWN || sdlType == SDL_KEYUP) {
            cb.setByte(12, if (sdlType == SDL_KEYDOWN) 1 else 0)
            cb.setIntLE(20, sdlKey)
          } else if (sdlType == SDL_JOYHATMOTION) {
            cb.setByte(12, 0)
            cb.setByte(13, hatVal)
          } else if (sdlType == SDL_JOYBUTTONDOWN || sdlType == SDL_JOYBUTTONUP) {
            cb.setByte(12, btnIdx)
            cb.setByte(13, if (sdlType == SDL_JOYBUTTONDOWN) 1 else 0)
          }
        }
        val pad = obj.fields["padding"] as? PygameMiniRuntime.PyObject
        val padItems = pad?.fields?.get("_items") as? MutableList<Any?>
        if (padItems != null && padItems.size >= 24) {
          fun writeU32(off: Int, v: Int) {
            for (i in 0..3) padItems[off + i] = (v ushr (i * 8)) and 0xFF
          }
          writeU32(0, sdlType)
          writeU32(4, getTicksMs().toInt())
          if (sdlType == SDL_KEYDOWN || sdlType == SDL_KEYUP) {
            padItems[12] = if (sdlType == SDL_KEYDOWN) 1 else 0
            writeU32(20, sdlKey)
          } else if (sdlType == SDL_JOYHATMOTION) {
            padItems[13] = hatVal
          } else if (sdlType == SDL_JOYBUTTONDOWN || sdlType == SDL_JOYBUTTONUP) {
            padItems[12] = btnIdx
            padItems[13] = if (sdlType == SDL_JOYBUTTONDOWN) 1 else 0
          }
        }
      }
    }

    fun buildSdlLibrary(): PygameMiniRuntime.PyObject {
      val sdlFields = mutableMapOf<String, Any?>(
        // Lifecycle & Hints
        "SDL_Init" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_InitSubSystem" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_QuitSubSystem" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_Quit" to PygameMiniRuntime.PyCallable { _, _ -> stopSignal() },
        "SDL_SetHint" to PygameMiniRuntime.PyCallable { _, _ -> 1 },
        "SDL_GetError" to PygameMiniRuntime.PyCallable { _, _ -> lastError.toByteArray(Charsets.UTF_8) },
        "SDL_ClearError" to PygameMiniRuntime.PyCallable { _, _ -> lastError = ""; null },
        "SDL_GetBasePath" to PygameMiniRuntime.PyCallable { _, _ -> (dirRoot.absolutePath + "/").toByteArray(Charsets.UTF_8) },
        "SDL_GetPrefPath" to PygameMiniRuntime.PyCallable { _, _ -> (dirRoot.absolutePath + "/").toByteArray(Charsets.UTF_8) },

        // Window & Renderer
        "SDL_CreateWindow" to PygameMiniRuntime.PyCallable { a, _ ->
          val w = toInt(a.getOrNull(3) ?: 640).coerceIn(64, 1280)
          val h = toInt(a.getOrNull(4) ?: 480).coerceIn(64, 960)
          PygameMiniRuntime.PyObject("SDL_Window", mutableMapOf("w" to w, "h" to h, "title" to readStringArg(a.getOrNull(0))))
        },
        "SDL_DestroyWindow" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_SetWindowTitle" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_SetWindowFullscreen" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_GetWindowSize" to PygameMiniRuntime.PyCallable { a, _ ->
          writeOutScalar(a.getOrNull(1), activeRenderer?.logicalW ?: 640)
          writeOutScalar(a.getOrNull(2), activeRenderer?.logicalH ?: 480)
          null
        },
        "SDL_CreateRenderer" to PygameMiniRuntime.PyCallable { a, _ ->
          val win = a.getOrNull(0) as? PygameMiniRuntime.PyObject
          val w = toInt(win?.fields?.get("w") ?: 640).coerceIn(64, 1280)
          val h = toInt(win?.fields?.get("h") ?: 480).coerceIn(64, 960)
          val ren = SdlRenderer(w, h, sdlScreen)
          activeRenderer = ren
          onPresent(sdlScreen)
          PygameMiniRuntime.PyObject("SDL_Renderer", mutableMapOf("_renderer" to ren))
        },
        "SDL_DestroyRenderer" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_RenderSetLogicalSize" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = ((a.getOrNull(0) as? PygameMiniRuntime.PyObject)?.fields?.get("_renderer") as? SdlRenderer) ?: activeRenderer
          if (ren != null) {
            ren.logicalW = toInt(a.getOrNull(1) ?: 640).coerceIn(64, 1280)
            ren.logicalH = toInt(a.getOrNull(2) ?: 480).coerceIn(64, 960)
            ren.displaySurface = PygameMiniRuntime.PySurface(ren.logicalW, ren.logicalH)
          }
          0
        },
        "SDL_GetRendererOutputSize" to PygameMiniRuntime.PyCallable { a, _ ->
          writeOutScalar(a.getOrNull(1), activeRenderer?.logicalW ?: 640)
          writeOutScalar(a.getOrNull(2), activeRenderer?.logicalH ?: 480)
          0
        },
        "SDL_RenderSetScale" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer
          if (ren != null) {
            ren.scaleX = toDouble(a.getOrNull(1) ?: 1.0).toFloat()
            ren.scaleY = toDouble(a.getOrNull(2) ?: 1.0).toFloat()
          }
          0
        },
        "SDL_RenderSetClipRect" to PygameMiniRuntime.PyCallable { a, _ ->
          activeRenderer?.clipRect = readRectArg(a.getOrNull(1))
          0
        },
        "SDL_SetRenderDrawColor" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer
          if (ren != null) {
            ren.drawR = toInt(a.getOrNull(1))
            ren.drawG = toInt(a.getOrNull(2))
            ren.drawB = toInt(a.getOrNull(3))
            ren.drawA = toInt(a.getOrNull(4) ?: 255)
          }
          0
        },
        "SDL_SetRenderDrawBlendMode" to PygameMiniRuntime.PyCallable { a, _ ->
          activeRenderer?.blendMode = toInt(a.getOrNull(1))
          0
        },
        "SDL_SetRenderTarget" to PygameMiniRuntime.PyCallable { a, _ ->
          activeRenderer?.target = a.getOrNull(1)?.let { unwrapTexture(it) }
          0
        },
        "SDL_RenderClear" to PygameMiniRuntime.PyCallable { _, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          ren.activeSurface().canvas.drawColor(ren.drawColorInt())
          0
        },
        "SDL_RenderFillRect" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val surf = ren.activeSurface()
          val r = readRectArg(a.getOrNull(1)) ?: RectF(0f, 0f, surf.width.toFloat(), surf.height.toFloat())
          val p = Paint().apply { color = ren.drawColorInt(); style = Paint.Style.FILL }
          surf.canvas.drawRect(r, p)
          0
        },
        "SDL_RenderFillRects" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val surf = ren.activeSurface()
          val p = Paint().apply { color = ren.drawColorInt(); style = Paint.Style.FILL }
          val arr = unwrapPointer(a.getOrNull(1))
          val list = (arr as? PygameMiniRuntime.PyObject)?.fields?.get("_items") as? List<*> ?: (arr as? List<*>) ?: emptyList<Any?>()
          val count = toInt(a.getOrNull(2) ?: list.size).coerceAtMost(list.size)
          for (i in 0 until count) {
            readRectArg(list[i])?.let { surf.canvas.drawRect(it, p) }
          }
          0
        },
        "SDL_RenderDrawRect" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val surf = ren.activeSurface()
          val r = readRectArg(a.getOrNull(1)) ?: RectF(0f, 0f, surf.width.toFloat(), surf.height.toFloat())
          val p = Paint().apply { color = ren.drawColorInt(); style = Paint.Style.STROKE; strokeWidth = 1f }
          surf.canvas.drawRect(r, p)
          0
        },
        "SDL_RenderDrawLine" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ren.drawColorInt(); strokeWidth = 1f }
          ren.activeSurface().canvas.drawLine(
            toDouble(a.getOrNull(1)).toFloat(),
            toDouble(a.getOrNull(2)).toFloat(),
            toDouble(a.getOrNull(3)).toFloat(),
            toDouble(a.getOrNull(4)).toFloat(),
            p,
          )
          0
        },
        "SDL_RenderDrawPoint" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val p = Paint().apply { color = ren.drawColorInt(); strokeWidth = 1f }
          ren.activeSurface().canvas.drawPoint(toDouble(a.getOrNull(1)).toFloat(), toDouble(a.getOrNull(2)).toFloat(), p)
          0
        },
        "SDL_RenderPresent" to PygameMiniRuntime.PyCallable { _, _ ->
          val ren = activeRenderer
          if (ren != null) onPresent(ren.displaySurface)
          if (!isRunning()) stopSignal()
          null
        },

        // Textures & Surfaces
        "SDL_CreateTexture" to PygameMiniRuntime.PyCallable { a, _ ->
          val fmt = toInt(a.getOrNull(1) ?: SDL_PIXELFORMAT_ARGB8888)
          val w = toInt(a.getOrNull(3) ?: 64).coerceIn(1, 2048)
          val h = toInt(a.getOrNull(4) ?: 64).coerceIn(1, 2048)
          wrapTexture(SdlTexture(w, h, fmt))
        },
        "SDL_CreateTextureFromSurface" to PygameMiniRuntime.PyCallable { a, _ ->
          val src = unwrapSurface(a.getOrNull(1)) ?: return@PyCallable null
          val copy = PygameMiniRuntime.PySurface(src.width, src.height)
          copy.canvas.drawBitmap(src.bitmap, 0f, 0f, null)
          wrapTexture(SdlTexture(src.width, src.height, SDL_PIXELFORMAT_ARGB8888, copy))
        },
        "SDL_DestroyTexture" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_QueryTexture" to PygameMiniRuntime.PyCallable { a, _ ->
          val tex = unwrapTexture(a.getOrNull(0)) ?: return@PyCallable -1
          writeOutScalar(a.getOrNull(1), tex.format)
          writeOutScalar(a.getOrNull(3), tex.width)
          writeOutScalar(a.getOrNull(4), tex.height)
          0
        },
        "SDL_UpdateTexture" to PygameMiniRuntime.PyCallable { a, _ ->
          val tex = unwrapTexture(a.getOrNull(0)) ?: return@PyCallable -1
          val bytes = readBytesLike(a.getOrNull(2)) ?: return@PyCallable 0
          val pitch = toInt(a.getOrNull(3) ?: (tex.width * 4))
          decodePixelsIntoBitmap(tex.surface.bitmap, tex.width, tex.height, bytes, pitch, tex.format)
          0
        },
        "SDL_SetTextureAlphaMod" to PygameMiniRuntime.PyCallable { a, _ ->
          unwrapTexture(a.getOrNull(0))?.alphaMod = toInt(a.getOrNull(1) ?: 255).coerceIn(0, 255)
          0
        },
        "SDL_SetTextureColorMod" to PygameMiniRuntime.PyCallable { a, _ ->
          unwrapTexture(a.getOrNull(0))?.apply {
            colorModR = toInt(a.getOrNull(1) ?: 255).coerceIn(0, 255)
            colorModG = toInt(a.getOrNull(2) ?: 255).coerceIn(0, 255)
            colorModB = toInt(a.getOrNull(3) ?: 255).coerceIn(0, 255)
          }
          0
        },
        "SDL_SetTextureBlendMode" to PygameMiniRuntime.PyCallable { a, _ ->
          unwrapTexture(a.getOrNull(0))?.blendMode = toInt(a.getOrNull(1))
          0
        },
        "SDL_RenderCopy" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val tex = unwrapTexture(a.getOrNull(1)) ?: return@PyCallable 0
          val srcRf = readRectArg(a.getOrNull(2))
          val dstSurf = ren.activeSurface()
          val dstRf = readRectArg(a.getOrNull(3)) ?: RectF(0f, 0f, dstSurf.width.toFloat(), dstSurf.height.toFloat())
          val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            alpha = tex.alphaMod
            if (tex.colorModR != 255 || tex.colorModG != 255 || tex.colorModB != 255) {
              colorFilter = PorterDuffColorFilter(Color.rgb(tex.colorModR, tex.colorModG, tex.colorModB), PorterDuff.Mode.MULTIPLY)
            }
          }
          val srcR = srcRf?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
          dstSurf.canvas.drawBitmap(tex.surface.bitmap, srcR, dstRf, p)
          0
        },
        "SDL_RenderCopyEx" to PygameMiniRuntime.PyCallable { a, _ ->
          val ren = activeRenderer ?: return@PyCallable 0
          val tex = unwrapTexture(a.getOrNull(1)) ?: return@PyCallable 0
          val dstSurf = ren.activeSurface()
          val dstRf = readRectArg(a.getOrNull(3)) ?: RectF(0f, 0f, dstSurf.width.toFloat(), dstSurf.height.toFloat())
          val angle = toDouble(a.getOrNull(4)).toFloat()
          val flip = toInt(a.getOrNull(6))
          val m = Matrix().apply {
            val sx = dstRf.width() / tex.width.coerceAtLeast(1)
            val sy = dstRf.height() / tex.height.coerceAtLeast(1)
            postScale(if ((flip and 1) != 0) -sx else sx, if ((flip and 2) != 0) -sy else sy)
            postTranslate(dstRf.left + if ((flip and 1) != 0) dstRf.width() else 0f, dstRf.top + if ((flip and 2) != 0) dstRf.height() else 0f)
            if (angle != 0f) postRotate(angle, dstRf.centerX(), dstRf.centerY())
          }
          dstSurf.canvas.drawBitmap(tex.surface.bitmap, m, Paint().apply { alpha = tex.alphaMod })
          0
        },
        "SDL_CreateRGBSurface" to PygameMiniRuntime.PyCallable { a, _ ->
          val w = toInt(a.getOrNull(1) ?: 64).coerceIn(1, 2048)
          val h = toInt(a.getOrNull(2) ?: 64).coerceIn(1, 2048)
          wrapSurface(PygameMiniRuntime.PySurface(w, h))
        },
        "SDL_CreateRGBSurfaceWithFormat" to PygameMiniRuntime.PyCallable { a, _ ->
          val w = toInt(a.getOrNull(1) ?: 64).coerceIn(1, 2048)
          val h = toInt(a.getOrNull(2) ?: 64).coerceIn(1, 2048)
          wrapSurface(PygameMiniRuntime.PySurface(w, h))
        },
        "SDL_CreateRGBSurfaceFrom" to PygameMiniRuntime.PyCallable { a, _ ->
          val w = toInt(a.getOrNull(1) ?: 64).coerceIn(1, 2048)
          val h = toInt(a.getOrNull(2) ?: 64).coerceIn(1, 2048)
          val pitch = toInt(a.getOrNull(4) ?: (w * 4))
          val surf = PygameMiniRuntime.PySurface(w, h)
          readBytesLike(a.getOrNull(0))?.let {
            decodePixelsIntoBitmap(surf.bitmap, w, h, it, pitch, SDL_PIXELFORMAT_ABGR8888)
          }
          wrapSurface(surf)
        },
        "SDL_FreeSurface" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_FillRect" to PygameMiniRuntime.PyCallable { a, _ ->
          val s = unwrapSurface(a.getOrNull(0)) ?: return@PyCallable 0
          val col = readColorArg(a.getOrNull(2))
          val r = readRectArg(a.getOrNull(1))
          if (r == null) s.canvas.drawColor(col)
          else s.canvas.drawRect(r, Paint().apply { color = col })
          0
        },
        "SDL_BlitSurface" to PygameMiniRuntime.PyCallable { a, _ ->
          val src = unwrapSurface(a.getOrNull(0)) ?: return@PyCallable 0
          val dst = unwrapSurface(a.getOrNull(2)) ?: return@PyCallable 0
          val srcR = readRectArg(a.getOrNull(1))?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
          val dstRf = readRectArg(a.getOrNull(3)) ?: RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
          dst.canvas.drawBitmap(src.bitmap, srcR, dstRf, null)
          0
        },
        "SDL_BlitScaled" to PygameMiniRuntime.PyCallable { a, _ ->
          val src = unwrapSurface(a.getOrNull(0)) ?: return@PyCallable 0
          val dst = unwrapSurface(a.getOrNull(2)) ?: return@PyCallable 0
          val srcR = readRectArg(a.getOrNull(1))?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
          val dstRf = readRectArg(a.getOrNull(3)) ?: RectF(0f, 0f, dst.width.toFloat(), dst.height.toFloat())
          dst.canvas.drawBitmap(src.bitmap, srcR, dstRf, Paint(Paint.FILTER_BITMAP_FLAG))
          0
        },
        "SDL_MapRGB" to PygameMiniRuntime.PyCallable { a, _ ->
          Color.rgb(toInt(a.getOrNull(1)), toInt(a.getOrNull(2)), toInt(a.getOrNull(3)))
        },
        "SDL_MapRGBA" to PygameMiniRuntime.PyCallable { a, _ ->
          Color.argb(toInt(a.getOrNull(4) ?: 255), toInt(a.getOrNull(1)), toInt(a.getOrNull(2)), toInt(a.getOrNull(3)))
        },
        "SDL_SetSurfaceBlendMode" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_SetSurfaceAlphaMod" to PygameMiniRuntime.PyCallable { a, _ ->
          unwrapSurface(a.getOrNull(0))?.alpha = toInt(a.getOrNull(1) ?: 255).coerceIn(0, 255)
          0
        },
        "SDL_SetColorKey" to PygameMiniRuntime.PyCallable { _, _ -> 0 },

        // Events & Input
        "SDL_PollEvent" to PygameMiniRuntime.PyCallable { a, _ ->
          if (!isRunning()) stopSignal()
          val ev = pollHardwareEvent() ?: return@PyCallable 0
          fillEventObject(a.firstOrNull(), ev)
          1
        },
        "SDL_WaitEvent" to PygameMiniRuntime.PyCallable { a, _ ->
          if (!isRunning()) stopSignal()
          val ev = pollHardwareEvent() ?: run { Thread.sleep(16L); pollHardwareEvent() } ?: return@PyCallable 0
          fillEventObject(a.firstOrNull(), ev)
          1
        },
        "SDL_WaitEventTimeout" to PygameMiniRuntime.PyCallable { a, _ ->
          if (!isRunning()) stopSignal()
          val ev = pollHardwareEvent() ?: return@PyCallable 0
          fillEventObject(a.firstOrNull(), ev)
          1
        },
        "SDL_PumpEvents" to PygameMiniRuntime.PyCallable { _, _ -> if (!isRunning()) stopSignal(); null },
        "SDL_ShowCursor" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_GetKeyboardState" to PygameMiniRuntime.PyCallable { _, _ ->
          PygameMiniRuntime.PyObject("KeyState", mutableMapOf("__pressed__" to true))
        },
        "SDL_NumJoysticks" to PygameMiniRuntime.PyCallable { _, _ -> 1 },
        "SDL_JoystickOpen" to PygameMiniRuntime.PyCallable { _, _ -> PygameMiniRuntime.PyObject("SDL_Joystick", mutableMapOf("id" to 0)) },
        "SDL_JoystickClose" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_JoystickUpdate" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_JoystickName" to PygameMiniRuntime.PyCallable { _, _ -> "Anbernic RG35XXSP".toByteArray(Charsets.UTF_8) },
        "SDL_JoystickNumButtons" to PygameMiniRuntime.PyCallable { _, _ -> 12 },
        "SDL_JoystickNumAxes" to PygameMiniRuntime.PyCallable { _, _ -> 2 },
        "SDL_JoystickNumHats" to PygameMiniRuntime.PyCallable { _, _ -> 1 },
        "SDL_JoystickGetButton" to PygameMiniRuntime.PyCallable { a, _ ->
          val idx = toInt(a.getOrNull(1))
          val btn = SpButton.entries.firstOrNull { it.gamepadIndex == idx }
          if (btn != null && isButtonDown(btn)) 1 else 0
        },
        "SDL_JoystickGetHat" to PygameMiniRuntime.PyCallable { _, _ ->
          val (hx, hy) = getHatVector()
          (if (hy > 0) SDL_HAT_UP else 0) or
            (if (hy < 0) SDL_HAT_DOWN else 0) or
            (if (hx > 0) SDL_HAT_RIGHT else 0) or
            (if (hx < 0) SDL_HAT_LEFT else 0)
        },
        "SDL_JoystickGetAxis" to PygameMiniRuntime.PyCallable { a, _ ->
          val axis = toInt(a.getOrNull(1))
          val (hx, hy) = getHatVector()
          when (axis) {
            0 -> hx * 32767
            1 -> (-hy) * 32767
            else -> 0
          }
        },
        "SDL_IsGameController" to PygameMiniRuntime.PyCallable { _, _ -> 1 },
        "SDL_GameControllerOpen" to PygameMiniRuntime.PyCallable { _, _ -> PygameMiniRuntime.PyObject("SDL_GameController", mutableMapOf("id" to 0)) },
        "SDL_GameControllerClose" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_GameControllerUpdate" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_GameControllerName" to PygameMiniRuntime.PyCallable { _, _ -> "Anbernic RG35XXSP".toByteArray(Charsets.UTF_8) },
        "SDL_GameControllerGetButton" to PygameMiniRuntime.PyCallable { a, _ ->
          val btn = sdlControllerBtnToSp(toInt(a.getOrNull(1)))
          if (btn != null && isButtonDown(btn)) 1 else 0
        },
        "SDL_GameControllerGetAxis" to PygameMiniRuntime.PyCallable { a, _ ->
          val axis = toInt(a.getOrNull(1))
          val (hx, hy) = getHatVector()
          when (axis) {
            0 -> hx * 32767
            1 -> (-hy) * 32767
            else -> 0
          }
        },

        // Timing
        "SDL_GetTicks" to PygameMiniRuntime.PyCallable { _, _ -> getTicksMs().toInt() },
        "SDL_GetTicks64" to PygameMiniRuntime.PyCallable { _, _ -> getTicksMs().toInt() },
        "SDL_Delay" to PygameMiniRuntime.PyCallable { a, _ ->
          if (!isRunning()) stopSignal()
          val ms = toInt(a.firstOrNull()).toLong().coerceIn(0L, 1000L)
          if (ms > 0) Thread.sleep(ms)
          null
        },
        "SDL_GetPerformanceCounter" to PygameMiniRuntime.PyCallable { _, _ -> System.nanoTime() },
        "SDL_GetPerformanceFrequency" to PygameMiniRuntime.PyCallable { _, _ -> 1_000_000_000L },

        // Audio stubs
        "SDL_OpenAudioDevice" to PygameMiniRuntime.PyCallable { _, _ -> 1 },
        "SDL_CloseAudioDevice" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_PauseAudioDevice" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_QueueAudio" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "SDL_ClearQueuedAudio" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "SDL_GetQueuedAudioSize" to PygameMiniRuntime.PyCallable { _, _ -> 0 },

        // SDL2_ttf
        "TTF_Init" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "TTF_Quit" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "TTF_OpenFont" to PygameMiniRuntime.PyCallable { a, _ ->
          val path = readStringArg(a.getOrNull(0))
          val size = toDouble(a.getOrNull(1) ?: 18).toFloat()
          PygameMiniRuntime.PyObject("TTF_Font", mutableMapOf("_font" to makeFont(path, size)))
        },
        "TTF_CloseFont" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "TTF_SetFontStyle" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "TTF_FontHeight" to PygameMiniRuntime.PyCallable { a, _ ->
          val f = (a.firstOrNull() as? PygameMiniRuntime.PyObject)?.fields?.get("_font") as? SdlFont
          if (f != null) {
            val mh = ceil(f.paint.fontMetrics.descent - f.paint.fontMetrics.ascent).toInt()
            if (mh > 0) mh else ceil(f.paint.textSize * 1.2f).toInt().coerceAtLeast(1)
          } else 18
        },
        "TTF_FontLineSkip" to PygameMiniRuntime.PyCallable { a, _ ->
          val f = (a.firstOrNull() as? PygameMiniRuntime.PyObject)?.fields?.get("_font") as? SdlFont
          if (f != null) {
            val mh = ceil(f.paint.fontMetrics.descent - f.paint.fontMetrics.ascent + 2f).toInt()
            if (mh > 2) mh else ceil(f.paint.textSize * 1.2f + 2f).toInt().coerceAtLeast(1)
          } else 20
        },
        "TTF_SizeUTF8" to PygameMiniRuntime.PyCallable { a, _ ->
          val f = (a.getOrNull(0) as? PygameMiniRuntime.PyObject)?.fields?.get("_font") as? SdlFont
          val txt = readStringArg(a.getOrNull(1))
          val w = if (f != null) ceil(f.paint.measureText(txt)).toInt().coerceAtLeast(if (txt.isEmpty()) 0 else 1) else txt.length * 9
          val h = if (f != null) {
            val mh = ceil(f.paint.fontMetrics.descent - f.paint.fontMetrics.ascent).toInt()
            if (mh > 0) mh else ceil(f.paint.textSize * 1.2f).toInt().coerceAtLeast(1)
          } else 18
          writeOutScalar(a.getOrNull(2), w)
          writeOutScalar(a.getOrNull(3), h)
          0
        },
        "TTF_SizeText" to PygameMiniRuntime.PyCallable { a, _ ->
          val f = (a.getOrNull(0) as? PygameMiniRuntime.PyObject)?.fields?.get("_font") as? SdlFont
          val txt = readStringArg(a.getOrNull(1))
          val w = if (f != null) ceil(f.paint.measureText(txt)).toInt().coerceAtLeast(if (txt.isEmpty()) 0 else 1) else txt.length * 9
          val h = if (f != null) {
            val mh = ceil(f.paint.fontMetrics.descent - f.paint.fontMetrics.ascent).toInt()
            if (mh > 0) mh else ceil(f.paint.textSize * 1.2f).toInt().coerceAtLeast(1)
          } else 18
          writeOutScalar(a.getOrNull(2), w)
          writeOutScalar(a.getOrNull(3), h)
          0
        },
        "TTF_RenderUTF8_Blended" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2))) },
        "TTF_RenderUTF8_Solid" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2))) },
        "TTF_RenderUTF8_Shaded" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2), a.getOrNull(3))) },
        "TTF_RenderText_Blended" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2))) },
        "TTF_RenderText_Solid" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2))) },
        "TTF_RenderText_Shaded" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2), a.getOrNull(3))) },
        "TTF_RenderUTF8_Blended_Wrapped" to PygameMiniRuntime.PyCallable { a, _ -> wrapSurface(renderTextSurface(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2))) },

        // SDL2_image
        "IMG_Init" to PygameMiniRuntime.PyCallable { a, _ -> toInt(a.firstOrNull() ?: 3) },
        "IMG_Quit" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "IMG_GetError" to PygameMiniRuntime.PyCallable { _, _ -> lastError.toByteArray(Charsets.UTF_8) },
        "IMG_Load" to PygameMiniRuntime.PyCallable { a, _ ->
          val path = readStringArg(a.firstOrNull())
          val f = resolveFile(path, dirRoot)
          val bmp = if (f != null && f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
          if (bmp != null) {
            val s = PygameMiniRuntime.PySurface(bmp.width, bmp.height)
            s.canvas.drawBitmap(bmp, 0f, 0f, null)
            bmp.recycle()
            wrapSurface(s)
          } else {
            lastError = "IMG_Load missing: $path"
            null
          }
        },
        "IMG_LoadTexture" to PygameMiniRuntime.PyCallable { a, _ ->
          val path = readStringArg(a.getOrNull(1))
          val f = resolveFile(path, dirRoot)
          val bmp = if (f != null && f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
          if (bmp != null) {
            val s = PygameMiniRuntime.PySurface(bmp.width, bmp.height)
            s.canvas.drawBitmap(bmp, 0f, 0f, null)
            bmp.recycle()
            wrapTexture(SdlTexture(s.width, s.height, SDL_PIXELFORMAT_ARGB8888, s))
          } else {
            lastError = "IMG_LoadTexture missing: $path"
            null
          }
        },

        // SDL2_mixer
        "Mix_Init" to PygameMiniRuntime.PyCallable { a, _ -> toInt(a.firstOrNull() ?: 0) },
        "Mix_Quit" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_OpenAudio" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_CloseAudio" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_AllocateChannels" to PygameMiniRuntime.PyCallable { a, _ -> toInt(a.firstOrNull() ?: 8) },
        "Mix_LoadWAV" to PygameMiniRuntime.PyCallable { _, _ -> PygameMiniRuntime.PyObject("Mix_Chunk") },
        "Mix_LoadMUS" to PygameMiniRuntime.PyCallable { _, _ -> PygameMiniRuntime.PyObject("Mix_Music") },
        "Mix_PlayChannel" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_PlayChannelTimed" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_PlayMusic" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_HaltChannel" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_HaltMusic" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_PauseMusic" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_ResumeMusic" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_Volume" to PygameMiniRuntime.PyCallable { a, _ -> toInt(a.getOrNull(1) ?: 128) },
        "Mix_VolumeMusic" to PygameMiniRuntime.PyCallable { a, _ -> toInt(a.firstOrNull() ?: 128) },
        "Mix_FreeChunk" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_FreeMusic" to PygameMiniRuntime.PyCallable { _, _ -> null },
        "Mix_PlayingMusic" to PygameMiniRuntime.PyCallable { _, _ -> 0 },
        "Mix_GetError" to PygameMiniRuntime.PyCallable { _, _ -> ByteArray(0) },

        // SDL2 Constants (used by pysdl2 imports)
        "SDL_INIT_VIDEO" to 0x20,
        "SDL_INIT_AUDIO" to 0x10,
        "SDL_INIT_JOYSTICK" to 0x200,
        "SDL_INIT_GAMECONTROLLER" to 0x2000,
        "SDL_INIT_EVERYTHING" to 0x0000F231,
        "SDL_QUIT" to SDL_QUIT,
        "SDL_KEYDOWN" to SDL_KEYDOWN,
        "SDL_KEYUP" to SDL_KEYUP,
        "SDL_JOYAXISMOTION" to SDL_JOYAXISMOTION,
        "SDL_JOYHATMOTION" to SDL_JOYHATMOTION,
        "SDL_JOYBUTTONDOWN" to SDL_JOYBUTTONDOWN,
        "SDL_JOYBUTTONUP" to SDL_JOYBUTTONUP,
        "SDL_CONTROLLERAXISMOTION" to SDL_CONTROLLERAXISMOTION,
        "SDL_CONTROLLERBUTTONDOWN" to SDL_CONTROLLERBUTTONDOWN,
        "SDL_CONTROLLERBUTTONUP" to SDL_CONTROLLERBUTTONUP,
        "SDL_PIXELFORMAT_ARGB8888" to SDL_PIXELFORMAT_ARGB8888,
        "SDL_PIXELFORMAT_RGBA8888" to SDL_PIXELFORMAT_RGBA8888,
        "SDL_PIXELFORMAT_ABGR8888" to SDL_PIXELFORMAT_ABGR8888,
        "SDL_PIXELFORMAT_BGRA8888" to SDL_PIXELFORMAT_BGRA8888,
        "SDL_PIXELFORMAT_RGB888" to SDL_PIXELFORMAT_RGB888,
        "SDL_PIXELFORMAT_RGB24" to SDL_PIXELFORMAT_RGB24,
        "SDL_PIXELFORMAT_RGB565" to SDL_PIXELFORMAT_RGB565,
      )
      return PygameMiniRuntime.PyObject("CDLL", sdlFields)
    }

    val sdlLib = buildSdlLibrary()
    val libcLib = PygameMiniRuntime.PyObject(
      "CDLL",
      mutableMapOf(
        "strlen" to PygameMiniRuntime.PyCallable { a, _ -> readStringArg(a.firstOrNull()).length },
        "free" to PygameMiniRuntime.PyCallable { _, _ -> null },
      ),
    )

    val loadLibraryFn = PygameMiniRuntime.PyCallable { a, _ ->
      val libName = pyStr(a.firstOrNull()).lowercase()
      onLog(LogLevel.INFO, "ctypes bridge loading: $libName")
      when {
        "sdl" in libName || "ttf" in libName || "img" in libName || "mix" in libName || "image" in libName || "mixer" in libName -> sdlLib
        "libc" in libName || libName == "c" || "m.so" in libName || libName == "m" -> libcLib
        else -> sdlLib
      }
    }

    val utilMod = PygameMiniRuntime.PyObject(
      "module",
      mutableMapOf(
        "find_library" to PygameMiniRuntime.PyCallable { a, _ ->
          val name = pyStr(a.firstOrNull()).lowercase()
          when {
            "sdl2_ttf" in name -> "libSDL2_ttf-2.0.so.0"
            "sdl2_image" in name -> "libSDL2_image-2.0.so.0"
            "sdl2_mixer" in name -> "libSDL2_mixer-2.0.so.0"
            "sdl2" in name || "sdl" in name -> "libSDL2-2.0.so.0"
            name == "c" -> "libc.so.6"
            name == "m" -> "libm.so.6"
            else -> null
          }
        },
      ),
    )

    val structureClass = PygameMiniRuntime.PyClass("Structure", emptyList(), PygameMiniRuntime.PyEnv(null))
    val unionClass = PygameMiniRuntime.PyClass("Union", emptyList(), PygameMiniRuntime.PyEnv(null))

    val cdllLoader = PygameMiniRuntime.PyObject(
      "LibraryLoader",
      mutableMapOf(
        "LoadLibrary" to loadLibraryFn,
        "libc" to libcLib,
        "libm" to libcLib,
        "libSDL2" to sdlLib,
      ),
    )

    val ctypesFields = mutableMapOf<String, Any?>(
      "util" to utilMod,
      "CDLL" to loadLibraryFn,
      "PyDLL" to loadLibraryFn,
      "LibraryLoader" to PygameMiniRuntime.PyCallable { _, _ -> cdllLoader },
      "cdll" to cdllLoader,
      "Structure" to structureClass,
      "Union" to unionClass,
      "LittleEndianStructure" to structureClass,
      "BigEndianStructure" to structureClass,
      "byref" to PygameMiniRuntime.PyCallable { a, _ ->
        PygameMiniRuntime.PyObject("byref", mutableMapOf("_ref" to a.firstOrNull(), "contents" to a.firstOrNull()))
      },
      "pointer" to PygameMiniRuntime.PyCallable { a, _ ->
        PygameMiniRuntime.PyObject("pointer", mutableMapOf("_ref" to a.firstOrNull(), "contents" to a.firstOrNull()))
      },
      "POINTER" to PygameMiniRuntime.PyCallable { _, _ ->
        PygameMiniRuntime.PyCallable { a, _ ->
          PygameMiniRuntime.PyObject("pointer", mutableMapOf("_ref" to a.firstOrNull(), "contents" to a.firstOrNull()))
        }
      },
      "cast" to PygameMiniRuntime.PyCallable { a, _ ->
        val src = a.getOrNull(0)
        PygameMiniRuntime.PyObject("pointer", mutableMapOf("_ref" to unwrapPointer(src), "contents" to unwrapPointer(src)))
      },
      "sizeof" to PygameMiniRuntime.PyCallable { a, _ ->
        val v = a.firstOrNull()
        when (v) {
          is PygameMiniRuntime.PyObject -> toInt(v.fields["_ctype_size"] ?: (v.fields["_raw_buf"] as? ByteArray)?.size ?: 4)
          is ByteArray -> v.size
          is CtypesArrayType -> v.elemSize * v.length
          else -> 4
        }
      },
      "addressof" to PygameMiniRuntime.PyCallable { a, _ -> System.identityHashCode(a.firstOrNull()) },
      "create_string_buffer" to PygameMiniRuntime.PyCallable { a, _ ->
        val first = a.firstOrNull()
        val buf =
          when (first) {
            is Number -> ByteArray(first.toInt().coerceIn(0, 16_000_000))
            is ByteArray -> {
              val len = a.getOrNull(1)?.let { toInt(it) } ?: (first.size + 1)
              first.copyOf(len.coerceAtLeast(first.size))
            }
            is String -> {
              val raw = first.toByteArray(Charsets.UTF_8)
              val len = a.getOrNull(1)?.let { toInt(it) } ?: (raw.size + 1)
              raw.copyOf(len.coerceAtLeast(raw.size))
            }
            else -> ByteArray(0)
          }
        PygameMiniRuntime.PyObject(
          "CtypesStringBuffer",
          mutableMapOf(
            "_raw_buf" to buf,
            "raw" to buf,
            "value" to String(buf, Charsets.UTF_8).trimEnd('\u0000'),
          ),
        )
      },
      "string_at" to PygameMiniRuntime.PyCallable { a, _ ->
        readBytesLike(a.firstOrNull()) ?: ByteArray(0)
      },
      "memmove" to PygameMiniRuntime.PyCallable { a, _ ->
        val dst = readBytesLike(a.getOrNull(0))
        val src = readBytesLike(a.getOrNull(1))
        val n = toInt(a.getOrNull(2) ?: 0)
        if (dst != null && src != null && n > 0) {
          System.arraycopy(src, 0, dst, 0, minOf(n, src.size, dst.size))
        }
        a.getOrNull(0)
      },
      "memset" to PygameMiniRuntime.PyCallable { a, _ ->
        val dst = readBytesLike(a.getOrNull(0))
        val fill = toInt(a.getOrNull(1)).toByte()
        val n = toInt(a.getOrNull(2) ?: dst?.size ?: 0)
        if (dst != null && n > 0) {
          dst.fill(fill, 0, minOf(n, dst.size))
        }
        a.getOrNull(0)
      },
      "CFUNCTYPE" to PygameMiniRuntime.PyCallable { _, _ ->
        PygameMiniRuntime.PyCallable { a, _ -> a.firstOrNull() }
      },
    )

    val typeNames = listOf(
      "c_int", "c_uint", "c_int8", "c_uint8", "c_int16", "c_uint16",
      "c_int32", "c_uint32", "c_int64", "c_uint64",
      "c_byte", "c_ubyte", "c_short", "c_ushort",
      "c_long", "c_ulong", "c_longlong", "c_ulonglong",
      "c_size_t", "c_ssize_t", "c_float", "c_double",
      "c_bool", "c_char", "c_char_p", "c_wchar", "c_wchar_p", "c_void_p",
    )
    for (tn in typeNames) ctypesFields[tn] = makeCType(tn)

    val ctypesMod = PygameMiniRuntime.PyObject("module", ctypesFields)
    return mapOf(
      "ctypes" to ctypesMod,
      "ctypes.util" to utilMod,
      "sdl2" to sdlLib,
      "sdl2.ext" to sdlLib,
    )
  }

  private fun pyKeyToSdlKey(pyKey: Int): Int =
    when (pyKey) {
      273 -> 0x40000052 // SDLK_UP
      274 -> 0x40000051 // SDLK_DOWN
      275 -> 0x4000004F // SDLK_RIGHT
      276 -> 0x40000050 // SDLK_LEFT
      303 -> 0x400000E5 // SDLK_RSHIFT
      304 -> 0x400000E1 // SDLK_LSHIFT
      else -> pyKey
    }

  private fun sdlControllerBtnToSp(btn: Int): SpButton? =
    when (btn) {
      0 -> SpButton.A
      1 -> SpButton.B
      2 -> SpButton.X
      3 -> SpButton.Y
      4 -> SpButton.SELECT
      5 -> SpButton.MENU
      6 -> SpButton.START
      9 -> SpButton.L1
      10 -> SpButton.R1
      11 -> SpButton.UP
      12 -> SpButton.DOWN
      13 -> SpButton.LEFT
      14 -> SpButton.RIGHT
      else -> null
    }
}
