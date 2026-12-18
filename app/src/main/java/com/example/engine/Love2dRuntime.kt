package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import kotlin.math.PI
import kotlin.random.Random
import org.luaj.vm2.Globals
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.OneArgFunction
import org.luaj.vm2.lib.ThreeArgFunction
import org.luaj.vm2.lib.TwoArgFunction
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.ZeroArgFunction
import org.luaj.vm2.lib.jse.JsePlatform

/**
 * Pure-JVM Lua 5.2 + LÖVE2D 640x480 Runtime powered by LuaJ.
 * Executes real .love / main.lua / *.lua Anbernic apps on an Android Bitmap surface.
 */
class Love2dRuntime(
  private val appDir: File,
  private val entryFile: String,
  private val onLog: (LogLevel, String) -> Unit,
) {
  companion object {
    const val SCREEN_W = 640
    const val SCREEN_H = 480
  }

  private val backBitmap = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
  private val frontBitmap = Bitmap.createBitmap(SCREEN_W, SCREEN_H, Bitmap.Config.ARGB_8888)
  private val canvas = Canvas(backBitmap)

  private val fillPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
      color = Color.WHITE
      textSize = 18f
      typeface = Typeface.MONOSPACE
    }
  private val strokePaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      color = Color.WHITE
      strokeWidth = 1.5f
    }

  private var bgColor: Int = Color.BLACK
  private var currentColor: Int = Color.WHITE
  private var currentFontSize: Float = 18f
  private var currentLineWidth: Float = 1.5f

  private val globals: Globals = JsePlatform.standardGlobals()
  private var loveTable: LuaTable = LuaTable()
  private var joystickObj: LuaTable = LuaTable()

  private val pressedLoveKeys = mutableSetOf<String>()
  private val pressedGamepadBtns = mutableSetOf<String>()
  private val terminalLines = mutableListOf<String>()
  private var hasLoveDraw = false
  private var startTimeNs = System.nanoTime()
  private var lastDt = 1f / 60f
  private var fpsEstimate = 60

  var errorMessage: String? = null
    private set

  var isRunning: Boolean = false
    private set

  fun start(): Boolean {
    return try {
      errorMessage = null
      terminalLines.clear()
      startTimeNs = System.nanoTime()

      val scriptFile = resolveSafeFile(entryFile) ?: error("Entry script not found: $entryFile")
      val dirRoot = scriptFile.parentFile ?: appDir

      // Configure Lua package.path for local require()
      val pkg = globals.get("package")
      if (pkg.istable()) {
        val paths =
          listOf(
            "${dirRoot.absolutePath}/?.lua",
            "${dirRoot.absolutePath}/?/init.lua",
            "${appDir.absolutePath}/?.lua",
            "${appDir.absolutePath}/?/init.lua",
          ).joinToString(";")
        pkg.set("path", LuaValue.valueOf(paths))
      }

      // Capture print()
      globals.set(
        "print",
        object : VarArgFunction() {
          override fun invoke(args: Varargs): Varargs {
            val parts = (1..args.narg()).map { args.arg(it).tojstring() }
            val line = parts.joinToString("\t")
            synchronized(terminalLines) {
              terminalLines.add(line)
              if (terminalLines.size > 40) terminalLines.removeAt(0)
            }
            onLog(LogLevel.INFO, line)
            return LuaValue.NONE
          }
        },
      )

      installLoveApi(dirRoot)

      // Execute optional conf.lua first
      val confFile = File(dirRoot, "conf.lua")
      if (confFile.exists()) {
        runCatching { globals.loadfile(confFile.absolutePath).call() }
      }

      globals.loadfile(scriptFile.absolutePath).call()

      val loadFn = loveTable.get("load")
      if (loadFn.isfunction()) {
        val argTable = LuaTable()
        loadFn.call(argTable)
      }

      hasLoveDraw = loveTable.get("draw").isfunction() || loveTable.get("update").isfunction()
      isRunning = true
      if (!hasLoveDraw) {
        renderTerminalFallback()
        copyBackToFront()
      }
      true
    } catch (t: Throwable) {
      errorMessage = t.message ?: t.toString()
      onLog(LogLevel.ERROR, "Lua error: $errorMessage")
      renderErrorScreen(errorMessage!!)
      copyBackToFront()
      false
    }
  }

  fun onButtonEvent(button: SpButton, isDown: Boolean) {
    if (!isRunning || errorMessage != null) return
    val keyName = spButtonToLoveKey(button)
    val gpName = spButtonToGamepadButton(button)

    synchronized(pressedLoveKeys) {
      if (isDown) {
        pressedLoveKeys.add(keyName)
        if (gpName != null) pressedGamepadBtns.add(gpName)
      } else {
        pressedLoveKeys.remove(keyName)
        if (gpName != null) pressedGamepadBtns.remove(gpName)
      }
    }

    runCatching {
      val keyCb = loveTable.get(if (isDown) "keypressed" else "keyreleased")
      if (keyCb.isfunction()) {
        keyCb.call(LuaValue.valueOf(keyName), LuaValue.valueOf(keyName), LuaValue.FALSE)
      }
      if (gpName != null) {
        val gpCb = loveTable.get(if (isDown) "gamepadpressed" else "gamepadreleased")
        if (gpCb.isfunction()) {
          gpCb.call(joystickObj, LuaValue.valueOf(gpName))
        }
      }
    }.onFailure { err ->
      errorMessage = err.message ?: err.toString()
      onLog(LogLevel.ERROR, "Lua input error: $errorMessage")
    }
  }

  fun stepFrame(dtSeconds: Float): Bitmap {
    if (errorMessage != null) {
      renderErrorScreen(errorMessage!!)
      copyBackToFront()
      return frontBitmap
    }
    if (!isRunning) return frontBitmap

    lastDt = dtSeconds.coerceIn(0.001f, 0.1f)
    fpsEstimate = (1f / lastDt).toInt().coerceIn(1, 120)

    if (!hasLoveDraw) {
      renderTerminalFallback()
      copyBackToFront()
      return frontBitmap
    }

    try {
      val updateFn = loveTable.get("update")
      if (updateFn.isfunction()) {
        updateFn.call(LuaValue.valueOf(lastDt.toDouble()))
      }

      canvas.drawColor(bgColor)
      currentColor = Color.WHITE
      currentFontSize = 18f
      currentLineWidth = 1.5f

      val drawFn = loveTable.get("draw")
      if (drawFn.isfunction()) {
        val saveCount = canvas.save()
        drawFn.call()
        canvas.restoreToCount(saveCount)
      }
    } catch (t: Throwable) {
      errorMessage = t.message ?: t.toString()
      onLog(LogLevel.ERROR, "Lua frame error: $errorMessage")
      renderErrorScreen(errorMessage!!)
    }

    copyBackToFront()
    return frontBitmap
  }

  private fun copyBackToFront() {
    synchronized(frontBitmap) {
      val c = Canvas(frontBitmap)
      c.drawBitmap(backBitmap, 0f, 0f, null)
    }
  }

  fun getDisplayBitmap(): Bitmap = frontBitmap

  private fun installLoveApi(dirRoot: File) {
    loveTable = LuaTable()

    // love.graphics
    val graphics = LuaTable()
    graphics.set("getWidth", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf(SCREEN_W)
    })
    graphics.set("getHeight", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf(SCREEN_H)
    })
    graphics.set("getDimensions", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs =
        LuaValue.varargsOf(arrayOf(LuaValue.valueOf(SCREEN_W), LuaValue.valueOf(SCREEN_H)))
    })
    graphics.set("setColor", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        currentColor = parseLoveColor(args)
        return LuaValue.NONE
      }
    })
    graphics.set("getColor", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        return LuaValue.varargsOf(
          arrayOf(
            LuaValue.valueOf(Color.red(currentColor) / 255.0),
            LuaValue.valueOf(Color.green(currentColor) / 255.0),
            LuaValue.valueOf(Color.blue(currentColor) / 255.0),
            LuaValue.valueOf(Color.alpha(currentColor) / 255.0),
          )
        )
      }
    })
    graphics.set("setBackgroundColor", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        bgColor = parseLoveColor(args)
        return LuaValue.NONE
      }
    })
    graphics.set("clear", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val c = if (args.narg() >= 3) parseLoveColor(args) else bgColor
        canvas.drawColor(c)
        return LuaValue.NONE
      }
    })
    graphics.set("setLineWidth", object : OneArgFunction() {
      override fun call(arg: LuaValue): LuaValue {
        currentLineWidth = arg.tofloat().coerceAtLeast(1f)
        return LuaValue.NONE
      }
    })
    graphics.set("rectangle", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val mode = args.checkjstring(1)
        val x = args.checkdouble(2).toFloat()
        val y = args.checkdouble(3).toFloat()
        val w = args.checkdouble(4).toFloat()
        val h = args.checkdouble(5).toFloat()
        val rx = if (args.narg() >= 6 && args.isnumber(6)) args.todouble(6).toFloat() else 0f
        val ry = if (args.narg() >= 7 && args.isnumber(7)) args.todouble(7).toFloat() else rx
        val p = activePaint(mode)
        if (rx > 0f || ry > 0f) {
          canvas.drawRoundRect(RectF(x, y, x + w, y + h), rx, ry, p)
        } else {
          canvas.drawRect(x, y, x + w, y + h, p)
        }
        return LuaValue.NONE
      }
    })
    graphics.set("circle", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val mode = args.checkjstring(1)
        val x = args.checkdouble(2).toFloat()
        val y = args.checkdouble(3).toFloat()
        val r = args.checkdouble(4).toFloat()
        canvas.drawCircle(x, y, r, activePaint(mode))
        return LuaValue.NONE
      }
    })
    graphics.set("ellipse", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val mode = args.checkjstring(1)
        val x = args.checkdouble(2).toFloat()
        val y = args.checkdouble(3).toFloat()
        val rx = args.checkdouble(4).toFloat()
        val ry = args.checkdouble(5).toFloat()
        canvas.drawOval(RectF(x - rx, y - ry, x + rx, y + ry), activePaint(mode))
        return LuaValue.NONE
      }
    })
    graphics.set("line", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val pts = mutableListOf<Float>()
        if (args.narg() == 1 && args.istable(1)) {
          val tbl = args.checktable(1)
          for (i in 1..tbl.length()) pts.add(tbl.get(i).tofloat())
        } else {
          for (i in 1..args.narg()) pts.add(args.tofloat(i))
        }
        val p = activePaint("line")
        var i = 0
        while (i + 3 < pts.size) {
          canvas.drawLine(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], p)
          i += 2
        }
        return LuaValue.NONE
      }
    })
    graphics.set("polygon", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val mode = args.checkjstring(1)
        val pts = mutableListOf<Float>()
        if (args.narg() == 2 && args.istable(2)) {
          val tbl = args.checktable(2)
          for (i in 1..tbl.length()) pts.add(tbl.get(i).tofloat())
        } else {
          for (i in 2..args.narg()) pts.add(args.tofloat(i))
        }
        if (pts.size >= 6) {
          val path = Path().apply {
            moveTo(pts[0], pts[1])
            var i = 2
            while (i + 1 < pts.size) {
              lineTo(pts[i], pts[i + 1])
              i += 2
            }
            close()
          }
          canvas.drawPath(path, activePaint(mode))
        }
        return LuaValue.NONE
      }
    })
    graphics.set("points", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val p = activePaint("fill")
        var i = 1
        while (i + 1 <= args.narg()) {
          canvas.drawPoint(args.tofloat(i), args.tofloat(i + 1), p)
          i += 2
        }
        return LuaValue.NONE
      }
    })
    graphics.set("print", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val text = args.arg(1).tojstring()
        val x = if (args.narg() >= 2) args.tofloat(2) else 0f
        val y = if (args.narg() >= 3) args.tofloat(3) else 0f
        val r = if (args.narg() >= 4 && args.isnumber(4)) args.tofloat(4) else 0f
        val sx = if (args.narg() >= 5 && args.isnumber(5)) args.tofloat(5) else 1f
        val sy = if (args.narg() >= 6 && args.isnumber(6)) args.tofloat(6) else sx
        drawText(text, x, y, r, sx, sy)
        return LuaValue.NONE
      }
    })
    graphics.set("printf", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val text = args.arg(1).tojstring()
        val x = args.optdouble(2, 0.0).toFloat()
        val y = args.optdouble(3, 0.0).toFloat()
        val limit = args.optdouble(4, SCREEN_W.toDouble()).toFloat()
        val align = args.optjstring(5, "left")
        drawWrappedText(text, x, y, limit, align)
        return LuaValue.NONE
      }
    })

    // Font support
    fun makeFontObj(sizePx: Float): LuaTable {
      val fontTbl = LuaTable()
      fontTbl.set("_size", LuaValue.valueOf(sizePx.toDouble()))
      fontTbl.set("getHeight", object : ZeroArgFunction() {
        override fun call() = LuaValue.valueOf(sizePx.toDouble())
      })
      fontTbl.set("getWidth", object : TwoArgFunction() {
        override fun call(self: LuaValue, s: LuaValue): LuaValue {
          val p = Paint().apply { textSize = sizePx; typeface = Typeface.MONOSPACE }
          return LuaValue.valueOf(p.measureText(s.tojstring()).toDouble())
        }
      })
      return fontTbl
    }

    var activeFontObj = makeFontObj(18f)
    graphics.set("newFont", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val sz =
          when {
            args.narg() >= 2 && args.isnumber(2) -> args.tofloat(2)
            args.narg() >= 1 && args.isnumber(1) -> args.tofloat(1)
            else -> 18f
          }
        return makeFontObj(sz.coerceIn(8f, 96f))
      }
    })
    graphics.set("setNewFont", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val sz = if (args.narg() >= 1 && args.isnumber(1)) args.tofloat(1) else 18f
        currentFontSize = sz.coerceIn(8f, 96f)
        activeFontObj = makeFontObj(currentFontSize)
        return activeFontObj
      }
    })
    graphics.set("setFont", object : OneArgFunction() {
      override fun call(arg: LuaValue): LuaValue {
        if (arg.istable()) {
          val sz = arg.get("_size")
          if (sz.isnumber()) currentFontSize = sz.tofloat()
          activeFontObj = arg.checktable()
        }
        return LuaValue.NONE
      }
    })
    graphics.set("getFont", object : ZeroArgFunction() {
      override fun call() = activeFontObj
    })

    // Image & Quad loading
    val loadedBitmaps = mutableMapOf<Int, Bitmap>()
    var nextImgId = 1
    graphics.set("newImage", object : OneArgFunction() {
      override fun call(pathVal: LuaValue): LuaValue {
        val rel = pathVal.tojstring()
        val f = resolveSafeFile(rel, dirRoot)
        val bmp = if (f != null && f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        val finalBmp = bmp ?: Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val id = nextImgId++
        loadedBitmaps[id] = finalBmp
        val imgTbl = LuaTable()
        imgTbl.set("_id", LuaValue.valueOf(id))
        imgTbl.set("getWidth", object : ZeroArgFunction() {
          override fun call() = LuaValue.valueOf(finalBmp.width)
        })
        imgTbl.set("getHeight", object : ZeroArgFunction() {
          override fun call() = LuaValue.valueOf(finalBmp.height)
        })
        imgTbl.set("getDimensions", object : VarArgFunction() {
          override fun invoke(args: Varargs): Varargs =
            LuaValue.varargsOf(arrayOf(LuaValue.valueOf(finalBmp.width), LuaValue.valueOf(finalBmp.height)))
        })
        return imgTbl
      }
    })
    graphics.set("newQuad", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val q = LuaTable()
        q.set("x", args.arg(1))
        q.set("y", args.arg(2))
        q.set("w", args.arg(3))
        q.set("h", args.arg(4))
        return q
      }
    })
    graphics.set("draw", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        val drawable = args.arg(1)
        if (!drawable.istable()) return LuaValue.NONE
        val id = drawable.get("_id").toint()
        val bmp = loadedBitmaps[id] ?: return LuaValue.NONE
        val hasQuad = args.narg() >= 2 && args.arg(2).istable() && args.arg(2).get("w").isnumber()
        val idxOffset = if (hasQuad) 1 else 0
        val x = args.optdouble(2 + idxOffset, 0.0).toFloat()
        val y = args.optdouble(3 + idxOffset, 0.0).toFloat()
        val r = args.optdouble(4 + idxOffset, 0.0).toFloat()
        val sx = args.optdouble(5 + idxOffset, 1.0).toFloat()
        val sy = args.optdouble(6 + idxOffset, sx.toDouble()).toFloat()
        val ox = args.optdouble(7 + idxOffset, 0.0).toFloat()
        val oy = args.optdouble(8 + idxOffset, 0.0).toFloat()

        canvas.save()
        canvas.translate(x, y)
        if (r != 0f) canvas.rotate((r * 180.0 / PI).toFloat())
        canvas.scale(sx, sy)
        canvas.translate(-ox, -oy)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        if (hasQuad) {
          val q = args.arg(2).checktable()
          val qx = q.get("x").toint()
          val qy = q.get("y").toint()
          val qw = q.get("w").toint()
          val qh = q.get("h").toint()
          canvas.drawBitmap(bmp, Rect(qx, qy, qx + qw, qy + qh), RectF(0f, 0f, qw.toFloat(), qh.toFloat()), p)
        } else {
          canvas.drawBitmap(bmp, 0f, 0f, p)
        }
        canvas.restore()
        return LuaValue.NONE
      }
    })
    graphics.set("push", object : ZeroArgFunction() {
      override fun call(): LuaValue {
        canvas.save()
        return LuaValue.NONE
      }
    })
    graphics.set("pop", object : ZeroArgFunction() {
      override fun call(): LuaValue {
        if (canvas.saveCount > 1) canvas.restore()
        return LuaValue.NONE
      }
    })
    graphics.set("translate", object : TwoArgFunction() {
      override fun call(dx: LuaValue, dy: LuaValue): LuaValue {
        canvas.translate(dx.tofloat(), dy.tofloat())
        return LuaValue.NONE
      }
    })
    graphics.set("rotate", object : OneArgFunction() {
      override fun call(angle: LuaValue): LuaValue {
        canvas.rotate((angle.todouble() * 180.0 / PI).toFloat())
        return LuaValue.NONE
      }
    })
    graphics.set("scale", object : TwoArgFunction() {
      override fun call(sx: LuaValue, sy: LuaValue): LuaValue {
        val x = sx.tofloat()
        val y = if (sy.isnil()) x else sy.tofloat()
        canvas.scale(x, y)
        return LuaValue.NONE
      }
    })
    loveTable.set("graphics", graphics)

    // love.keyboard
    val keyboard = LuaTable()
    keyboard.set("isDown", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        synchronized(pressedLoveKeys) {
          for (i in 1..args.narg()) {
            if (args.arg(i).tojstring().lowercase() in pressedLoveKeys) return LuaValue.TRUE
          }
        }
        return LuaValue.FALSE
      }
    })
    loveTable.set("keyboard", keyboard)

    // love.joystick
    joystickObj = LuaTable()
    joystickObj.set("getName", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf("Anbernic RG35XXSP Gamepad")
    })
    joystickObj.set("isGamepad", object : ZeroArgFunction() {
      override fun call() = LuaValue.TRUE
    })
    joystickObj.set("isGamepadDown", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        synchronized(pressedLoveKeys) {
          for (i in 1..args.narg()) {
            val idx = if (i == 1 && args.arg(1).istable()) continue else i
            if (args.arg(idx).tojstring().lowercase() in pressedGamepadBtns) return LuaValue.TRUE
          }
        }
        return LuaValue.FALSE
      }
    })
    joystickObj.set("getGamepadAxis", object : TwoArgFunction() {
      override fun call(self: LuaValue, axisVal: LuaValue): LuaValue {
        val axis = axisVal.tojstring().lowercase()
        val v =
          synchronized(pressedLoveKeys) {
            when (axis) {
              "leftx" -> (if ("right" in pressedLoveKeys) 1.0 else 0.0) - (if ("left" in pressedLoveKeys) 1.0 else 0.0)
              "lefty" -> (if ("down" in pressedLoveKeys) 1.0 else 0.0) - (if ("up" in pressedLoveKeys) 1.0 else 0.0)
              else -> 0.0
            }
          }
        return LuaValue.valueOf(v)
      }
    })
    val joystick = LuaTable()
    joystick.set("getJoysticks", object : ZeroArgFunction() {
      override fun call(): LuaValue {
        val list = LuaTable()
        list.set(1, joystickObj)
        return list
      }
    })
    loveTable.set("joystick", joystick)

    // love.timer
    val timer = LuaTable()
    timer.set("getTime", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf((System.nanoTime() - startTimeNs) / 1_000_000_000.0)
    })
    timer.set("getDelta", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf(lastDt.toDouble())
    })
    timer.set("getFPS", object : ZeroArgFunction() {
      override fun call() = LuaValue.valueOf(fpsEstimate)
    })
    loveTable.set("timer", timer)

    // love.math
    val lMath = LuaTable()
    lMath.set("random", object : VarArgFunction() {
      override fun invoke(args: Varargs): Varargs {
        return when (args.narg()) {
          0 -> LuaValue.valueOf(Random.nextDouble())
          1 -> LuaValue.valueOf(Random.nextInt(1, args.checkint(1).coerceAtLeast(1) + 1))
          else -> {
            val lo = args.checkint(1)
            val hi = args.checkint(2).coerceAtLeast(lo)
            LuaValue.valueOf(Random.nextInt(lo, hi + 1))
          }
        }
      }
    })
    loveTable.set("math", lMath)

    // love.filesystem (sandboxed)
    val fs = LuaTable()
    fs.set("read", object : OneArgFunction() {
      override fun call(pathVal: LuaValue): LuaValue {
        val f = resolveSafeFile(pathVal.tojstring(), dirRoot) ?: return LuaValue.NIL
        return if (f.exists() && f.isFile) LuaValue.valueOf(f.readText()) else LuaValue.NIL
      }
    })
    fs.set("getInfo", object : OneArgFunction() {
      override fun call(pathVal: LuaValue): LuaValue {
        val f = resolveSafeFile(pathVal.tojstring(), dirRoot) ?: return LuaValue.NIL
        if (!f.exists()) return LuaValue.NIL
        val info = LuaTable()
        info.set("type", LuaValue.valueOf(if (f.isDirectory) "directory" else "file"))
        info.set("size", LuaValue.valueOf(f.length().toDouble()))
        return info
      }
    })
    fs.set("getDirectoryItems", object : OneArgFunction() {
      override fun call(pathVal: LuaValue): LuaValue {
        val dir = resolveSafeFile(pathVal.optjstring(""), dirRoot) ?: return LuaTable()
        val list = LuaTable()
        dir.listFiles()?.forEachIndexed { idx, file -> list.set(idx + 1, LuaValue.valueOf(file.name)) }
        return list
      }
    })
    loveTable.set("filesystem", fs)

    // love.window & love.audio & love.event
    val window = LuaTable()
    window.set("setTitle", object : OneArgFunction() { override fun call(a: LuaValue) = LuaValue.NONE })
    window.set("setMode", object : VarArgFunction() { override fun invoke(a: Varargs) = LuaValue.TRUE })
    window.set("getMode", object : VarArgFunction() {
      override fun invoke(a: Varargs) =
        LuaValue.varargsOf(arrayOf(LuaValue.valueOf(SCREEN_W), LuaValue.valueOf(SCREEN_H), LuaTable()))
    })
    loveTable.set("window", window)

    val audio = LuaTable()
    audio.set("newSource", object : VarArgFunction() {
      override fun invoke(a: Varargs): Varargs {
        val src = LuaTable()
        val noop = object : ZeroArgFunction() { override fun call() = LuaValue.NONE }
        src.set("play", noop)
        src.set("stop", noop)
        src.set("pause", noop)
        src.set("setLooping", noop)
        src.set("setVolume", noop)
        src.set("isPlaying", object : ZeroArgFunction() { override fun call() = LuaValue.FALSE })
        return src
      }
    })
    loveTable.set("audio", audio)

    val event = LuaTable()
    event.set("quit", object : ZeroArgFunction() {
      override fun call(): LuaValue {
        isRunning = false
        return LuaValue.NONE
      }
    })
    loveTable.set("event", event)

    globals.set("love", loveTable)
  }

  private fun parseLoveColor(args: Varargs): Int {
    val nums =
      if (args.narg() == 1 && args.istable(1)) {
        val t = args.checktable(1)
        listOf(t.get(1).todouble(), t.get(2).todouble(), t.get(3).todouble(), t.get(4).optdouble(1.0))
      } else {
        listOf(
          args.optdouble(1, 1.0),
          args.optdouble(2, 1.0),
          args.optdouble(3, 1.0),
          args.optdouble(4, 1.0),
        )
      }
    val uses255 = nums.any { it > 1.0 }
    fun ch(v: Double): Int =
      (if (uses255) v else v * 255.0).toInt().coerceIn(0, 255)
    val aDefault = if (uses255 && args.narg() < 4) 255 else ch(nums[3])
    return Color.argb(aDefault, ch(nums[0]), ch(nums[1]), ch(nums[2]))
  }

  private fun activePaint(mode: String): Paint {
    return if (mode == "line") {
      strokePaint.apply {
        color = currentColor
        strokeWidth = currentLineWidth
      }
    } else {
      fillPaint.apply { color = currentColor }
    }
  }

  private fun drawText(text: String, x: Float, y: Float, r: Float, sx: Float, sy: Float) {
    fillPaint.color = currentColor
    fillPaint.textSize = currentFontSize
    val lines = text.split('\n')
    val lineHeight = currentFontSize * 1.25f
    canvas.save()
    canvas.translate(x, y)
    if (r != 0f) canvas.rotate((r * 180.0 / PI).toFloat())
    canvas.scale(sx, sy)
    lines.forEachIndexed { idx, line ->
      canvas.drawText(line, 0f, currentFontSize + idx * lineHeight, fillPaint)
    }
    canvas.restore()
  }

  private fun drawWrappedText(text: String, x: Float, y: Float, limit: Float, align: String) {
    fillPaint.color = currentColor
    fillPaint.textSize = currentFontSize
    val words = text.split(" ")
    val lines = mutableListOf<String>()
    var current = ""
    for (w in words) {
      val cand = if (current.isEmpty()) w else "$current $w"
      if (fillPaint.measureText(cand) <= limit) {
        current = cand
      } else {
        if (current.isNotEmpty()) lines.add(current)
        current = w
      }
    }
    if (current.isNotEmpty()) lines.add(current)

    val lineHeight = currentFontSize * 1.25f
    lines.forEachIndexed { idx, line ->
      val w = fillPaint.measureText(line)
      val dx =
        when (align) {
          "center" -> (limit - w) / 2f
          "right" -> limit - w
          else -> 0f
        }
      canvas.drawText(line, x + dx, y + currentFontSize + idx * lineHeight, fillPaint)
    }
  }

  private fun renderTerminalFallback() {
    canvas.drawColor(Color.rgb(8, 12, 20))
    fillPaint.color = Color.rgb(56, 189, 248)
    fillPaint.textSize = 15f
    canvas.drawText("LUA STDOUT (640x480)", 16f, 28f, fillPaint)
    fillPaint.color = Color.rgb(226, 232, 240)
    fillPaint.textSize = 13f
    synchronized(terminalLines) {
      terminalLines.takeLast(22).forEachIndexed { idx, line ->
        canvas.drawText(line, 16f, 54f + idx * 18f, fillPaint)
      }
    }
  }

  private fun renderErrorScreen(msg: String) {
    canvas.drawColor(Color.rgb(30, 41, 82))
    fillPaint.color = Color.WHITE
    fillPaint.textSize = 18f
    canvas.drawText("LÖVE2D / LUA RUNTIME ERROR", 24f, 44f, fillPaint)
    fillPaint.textSize = 13f
    fillPaint.color = Color.rgb(253, 224, 71)
    drawWrappedText(msg, 24f, 76f, SCREEN_W - 48f, "left")
  }

  private fun resolveSafeFile(relPath: String, base: File = appDir): File? {
    val clean = relPath.trimStart('/')
    val candidate = if (clean.isEmpty()) base else File(base, clean)
    val inBase = candidate.canonicalPath.startsWith(appDir.canonicalPath)
    if (inBase && candidate.exists()) return candidate
    val fallback = File(appDir, clean)
    return if (fallback.canonicalPath.startsWith(appDir.canonicalPath)) fallback else null
  }

  private fun spButtonToLoveKey(b: SpButton): String =
    when (b) {
      SpButton.UP -> "up"
      SpButton.DOWN -> "down"
      SpButton.LEFT -> "left"
      SpButton.RIGHT -> "right"
      SpButton.A -> "z"
      SpButton.B -> "x"
      SpButton.X -> "a"
      SpButton.Y -> "s"
      SpButton.L1 -> "q"
      SpButton.L2 -> "1"
      SpButton.R1 -> "e"
      SpButton.R2 -> "2"
      SpButton.SELECT -> "rshift"
      SpButton.START -> "return"
      SpButton.MENU -> "escape"
      SpButton.VOL_UP -> "="
      SpButton.VOL_DOWN -> "-"
    }

  private fun spButtonToGamepadButton(b: SpButton): String? =
    when (b) {
      SpButton.UP -> "dpup"
      SpButton.DOWN -> "dpdown"
      SpButton.LEFT -> "dpleft"
      SpButton.RIGHT -> "dpright"
      SpButton.A -> "b"
      SpButton.B -> "a"
      SpButton.X -> "y"
      SpButton.Y -> "x"
      SpButton.L1 -> "leftshoulder"
      SpButton.R1 -> "rightshoulder"
      SpButton.SELECT -> "back"
      SpButton.START -> "start"
      SpButton.MENU -> "guide"
      else -> null
    }
}
