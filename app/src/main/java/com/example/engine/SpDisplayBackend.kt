package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.model.LogLevel
import com.example.model.SpButton
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

/**
 * Thin Android Bitmap/Canvas display, asset, font, and controller backend exposed to the
 * real embedded CPython 3.11 runtime (Chaquopy).
 *
 * Python code (both ctypes/SDL2 and pygame bridges) drives this backend directly using
 * integer handles and raw pixel buffers — zero Kotlin Python interpretation occurs here.
 */
class SpDisplayBackend(
  private val onLog: (LogLevel, String) -> Unit,
  private val onFramePresented: (Bitmap) -> Unit,
) {
  companion object {
    const val DISPLAY_WIDTH = 640
    const val DISPLAY_HEIGHT = 480

    // SDL2 PixelFormat constants
    const val SDL_PIXELFORMAT_RGB565 = 0x15151002
    const val SDL_PIXELFORMAT_RGB24 = 0x17101803
    const val SDL_PIXELFORMAT_RGB888 = 0x16161804
    const val SDL_PIXELFORMAT_ARGB8888 = 0x16362004
    const val SDL_PIXELFORMAT_RGBA8888 = 0x16462004
    const val SDL_PIXELFORMAT_ABGR8888 = 0x16762004
    const val SDL_PIXELFORMAT_BGRA8888 = 0x16862004

    // SDL2 Event type constants
    const val SDL_QUIT = 0x100
    const val SDL_KEYDOWN = 0x300
    const val SDL_KEYUP = 0x301
    const val SDL_JOYAXISMOTION = 0x600
    const val SDL_JOYHATMOTION = 0x602
    const val SDL_JOYBUTTONDOWN = 0x603
    const val SDL_JOYBUTTONUP = 0x604
    const val SDL_JOYDEVICEADDED = 0x605
    const val SDL_CONTROLLERAXISMOTION = 0x650
    const val SDL_CONTROLLERBUTTONDOWN = 0x651
    const val SDL_CONTROLLERBUTTONUP = 0x652
    const val SDL_CONTROLLERDEVICEADDED = 0x653

    // Verified Anbernic RG35XXSP Stock OS SDL joystick name
    const val JOYSTICK_NAME = "ANBERNIC-keys"

    // SDL_Hat bitmasks
    const val SDL_HAT_CENTERED = 0
    const val SDL_HAT_UP = 1
    const val SDL_HAT_RIGHT = 2
    const val SDL_HAT_DOWN = 4
    const val SDL_HAT_LEFT = 8

    // SDL_BlendMode constants
    const val SDL_BLENDMODE_NONE = 0
    const val SDL_BLENDMODE_BLEND = 1
    const val SDL_BLENDMODE_ADD = 2
    const val SDL_BLENDMODE_MOD = 4

    // SDL_RendererFlip constants
    const val SDL_FLIP_HORIZONTAL = 1
    const val SDL_FLIP_VERTICAL = 2

    // SDL2 Keysym constants (matching RG35XXSP keyboard mapping)
    const val SDLK_RETURN = 13
    const val SDLK_ESCAPE = 27
    const val SDLK_SPACE = 32
    const val SDLK_a = 97
    const val SDLK_d = 100
    const val SDLK_e = 101
    const val SDLK_q = 113
    const val SDLK_s = 115
    const val SDLK_w = 119
    const val SDLK_x = 120
    const val SDLK_z = 122
    const val SDLK_RIGHT = 0x4000004F
    const val SDLK_LEFT = 0x40000050
    const val SDLK_DOWN = 0x40000051
    const val SDLK_UP = 0x40000052
    const val SDLK_LSHIFT = 0x400000E1
    const val SDLK_RSHIFT = 0x400000E5
    const val SDLK_LCTRL = 0x400000E0
    const val SDLK_BACKSPACE = 8
    const val SDLK_TAB = 9

    // SDL2 Scancode constants
    const val SDL_SCANCODE_A = 4
    const val SDL_SCANCODE_D = 7
    const val SDL_SCANCODE_E = 8
    const val SDL_SCANCODE_Q = 20
    const val SDL_SCANCODE_S = 22
    const val SDL_SCANCODE_W = 26
    const val SDL_SCANCODE_X = 27
    const val SDL_SCANCODE_Z = 29
    const val SDL_SCANCODE_RETURN = 40
    const val SDL_SCANCODE_ESCAPE = 41
    const val SDL_SCANCODE_BACKSPACE = 42
    const val SDL_SCANCODE_TAB = 43
    const val SDL_SCANCODE_SPACE = 44
    const val SDL_SCANCODE_RIGHT = 79
    const val SDL_SCANCODE_LEFT = 80
    const val SDL_SCANCODE_DOWN = 81
    const val SDL_SCANCODE_UP = 82
    const val SDL_SCANCODE_LCTRL = 224
    const val SDL_SCANCODE_LSHIFT = 225
    const val SDL_SCANCODE_RSHIFT = 229

    // SDL GameControllerButton indices (standard SDL2 enum)
    const val SDL_CONTROLLER_BUTTON_A = 0
    const val SDL_CONTROLLER_BUTTON_B = 1
    const val SDL_CONTROLLER_BUTTON_X = 2
    const val SDL_CONTROLLER_BUTTON_Y = 3
    const val SDL_CONTROLLER_BUTTON_BACK = 4
    const val SDL_CONTROLLER_BUTTON_GUIDE = 5
    const val SDL_CONTROLLER_BUTTON_START = 6
    const val SDL_CONTROLLER_BUTTON_LEFTSHOULDER = 9
    const val SDL_CONTROLLER_BUTTON_RIGHTSHOULDER = 10
    const val SDL_CONTROLLER_BUTTON_DPAD_UP = 11
    const val SDL_CONTROLLER_BUTTON_DPAD_DOWN = 12
    const val SDL_CONTROLLER_BUTTON_DPAD_LEFT = 13
    const val SDL_CONTROLLER_BUTTON_DPAD_RIGHT = 14
  }

  private class SurfaceHolder(
    val bitmap: Bitmap,
    val canvas: Canvas = Canvas(bitmap),
    var colorKey: Int? = null,
    var alpha: Int = 255,
  )

  private class TextureHolder(
    val bitmap: Bitmap,
    val canvas: Canvas = Canvas(bitmap),
    val format: Int = SDL_PIXELFORMAT_ARGB8888,
    var blendMode: Int = SDL_BLENDMODE_BLEND,
    var alphaMod: Int = 255,
    var colorModR: Int = 255,
    var colorModG: Int = 255,
    var colorModB: Int = 255,
  )

  private class FontHolder(
    val paint: Paint,
    val path: String,
    val ptSize: Float,
  )

  private val frontBitmap: Bitmap = Bitmap.createBitmap(DISPLAY_WIDTH, DISPLAY_HEIGHT, Bitmap.Config.ARGB_8888)
  private var backBitmap: Bitmap = Bitmap.createBitmap(DISPLAY_WIDTH, DISPLAY_HEIGHT, Bitmap.Config.ARGB_8888)
  private var backCanvas: Canvas = Canvas(backBitmap)

  private val surfaces = ConcurrentHashMap<Int, SurfaceHolder>()
  private val textures = ConcurrentHashMap<Int, TextureHolder>()
  private val fonts = ConcurrentHashMap<Int, FontHolder>()
  private val nextId = AtomicInteger(100)

  @Volatile private var activeRenderTargetTexId: Int = 0
  @Volatile private var drawBlendMode: Int = SDL_BLENDMODE_NONE
  @Volatile private var clipEnabled: Boolean = false
  @Volatile private var clipRect: RectF = RectF(0f, 0f, DISPLAY_WIDTH.toFloat(), DISPLAY_HEIGHT.toFloat())
  @Volatile private var renderScaleX: Float = 1f
  @Volatile private var renderScaleY: Float = 1f
  @Volatile private var hasPresentedFrame: Boolean = false
  @Volatile private var logicalWidth: Int = DISPLAY_WIDTH
  @Volatile private var logicalHeight: Int = DISPLAY_HEIGHT

  private val frameCounter = AtomicLong(0L)
  private val stopRequested = AtomicBoolean(false)
  private val eventQueue = ConcurrentLinkedQueue<IntArray>()
  private val pressedButtons = ConcurrentHashMap.newKeySet<SpButton>()
  private val startTimeMs = System.currentTimeMillis()
  private val startTimeNs = System.nanoTime()

  init {
    backCanvas.drawColor(Color.rgb(8, 12, 20))
    synchronized(frontBitmap) {
      Canvas(frontBitmap).drawColor(Color.rgb(8, 12, 20))
    }
  }

  fun getDisplayBitmap(): Bitmap = frontBitmap

  fun getFrameCount(): Long = frameCounter.get()

  fun hasPresented(): Boolean = hasPresentedFrame

  fun isStopRequested(): Boolean = stopRequested.get()

  fun requestStop() {
    stopRequested.set(true)
    eventQueue.add(intArrayOf(SDL_QUIT, 0, 0, 0, 0, 0, 1, 0))
  }

  fun getTicksMs(): Long = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)

  fun getPerformanceCounter(): Long = System.nanoTime() - startTimeNs

  fun getPerformanceFrequency(): Long = 1_000_000_000L

  // --- Logging & Diagnostics ---

  fun logInfo(message: String) = onLog(LogLevel.INFO, message)

  fun logWarn(message: String) = onLog(LogLevel.WARN, message)

  fun logError(message: String) = onLog(LogLevel.ERROR, message)

  fun logUnsupported(api: String, detail: String) {
    onLog(LogLevel.ERROR, "[UNSUPPORTED API] $api: $detail")
  }

  // --- Controller / Event Bridge ---

  private val deviceAddedSent = AtomicBoolean(false)

  fun enqueueDeviceAddedEvents() {
    if (deviceAddedSent.compareAndSet(false, true)) {
      eventQueue.add(intArrayOf(SDL_JOYDEVICEADDED, 0, 0, 0, 0, 0, 0, 0))
      eventQueue.add(intArrayOf(SDL_CONTROLLERDEVICEADDED, 0, 0, 0, 0, 0, 0, 0))
    }
  }

  fun onButtonEvent(button: SpButton, isDown: Boolean) {
    if (isDown) pressedButtons.add(button) else pressedButtons.remove(button)

    val evType = if (isDown) SDL_KEYDOWN else SDL_KEYUP
    val keySym = buttonToSdlKey(button)
    val scanCode = buttonToSdlScancode(button)
    val ctrlBtn = buttonToSdlControllerButton(button)
    val joyBtn = buttonToJoyButtonIndex(button)

    if (keySym != 0) {
      eventQueue.add(intArrayOf(evType, keySym, scanCode, getHeldHatValue(), joyBtn, ctrlBtn, if (isDown) 1 else 0, 0))
    }

    if (button == SpButton.UP || button == SpButton.DOWN || button == SpButton.LEFT || button == SpButton.RIGHT) {
      eventQueue.add(intArrayOf(SDL_JOYHATMOTION, 0, 0, getHeldHatValue(), 0, -1, 0, 0))
    } else if (joyBtn >= 0) {
      eventQueue.add(
        intArrayOf(
          if (isDown) SDL_JOYBUTTONDOWN else SDL_JOYBUTTONUP,
          0,
          0,
          getHeldHatValue(),
          joyBtn,
          ctrlBtn,
          if (isDown) 1 else 0,
          0,
        )
      )
    }

    if (ctrlBtn >= 0) {
      eventQueue.add(
        intArrayOf(
          if (isDown) SDL_CONTROLLERBUTTONDOWN else SDL_CONTROLLERBUTTONUP,
          keySym,
          scanCode,
          getHeldHatValue(),
          joyBtn,
          ctrlBtn,
          if (isDown) 1 else 0,
          0,
        )
      )
    }
  }

  /** Returns null if queue is empty, or an 8-element IntArray: [type, keySym, scan, hat, joyBtn, ctrlBtn, isDown, mod]. */
  fun pollEvent(): IntArray? = eventQueue.poll()

  fun clearEvents() {
    eventQueue.clear()
  }

  fun getHeldHatValue(): Int {
    var hat = SDL_HAT_CENTERED
    if (SpButton.UP in pressedButtons) hat = hat or SDL_HAT_UP
    if (SpButton.DOWN in pressedButtons) hat = hat or SDL_HAT_DOWN
    if (SpButton.LEFT in pressedButtons) hat = hat or SDL_HAT_LEFT
    if (SpButton.RIGHT in pressedButtons) hat = hat or SDL_HAT_RIGHT
    return hat
  }

  fun getHeldHatX(): Int =
    (if (SpButton.RIGHT in pressedButtons) 1 else 0) - (if (SpButton.LEFT in pressedButtons) 1 else 0)

  fun getHeldHatY(): Int =
    (if (SpButton.UP in pressedButtons) 1 else 0) - (if (SpButton.DOWN in pressedButtons) 1 else 0)

  fun isJoyButtonPressed(joyIndex: Int): Boolean =
    pressedButtons.any { buttonToJoyButtonIndex(it) == joyIndex }

  fun isControllerButtonPressed(ctrlIndex: Int): Boolean =
    pressedButtons.any { buttonToSdlControllerButton(it) == ctrlIndex }

  fun isKeySymPressed(sym: Int): Boolean =
    pressedButtons.any { buttonToSdlKey(it) == sym }

  fun buttonToJoyButtonIndex(b: SpButton): Int =
    // Verified ANBERNIC RG35XX SP Stock OS raw SDL joystick ("ANBERNIC-keys") indices
    when (b) {
      SpButton.A -> 0
      SpButton.B -> 1
      SpButton.Y -> 2
      SpButton.X -> 3
      SpButton.L1 -> 4
      SpButton.R1 -> 5
      SpButton.SELECT -> 6
      SpButton.START -> 7
      SpButton.MENU -> 8
      SpButton.L2 -> 9
      SpButton.R2 -> 10
      else -> -1
    }

  private fun buttonToSdlKey(b: SpButton): Int =
    when (b) {
      SpButton.UP -> SDLK_UP
      SpButton.DOWN -> SDLK_DOWN
      SpButton.LEFT -> SDLK_LEFT
      SpButton.RIGHT -> SDLK_RIGHT
      SpButton.A -> SDLK_z
      SpButton.B -> SDLK_x
      SpButton.X -> SDLK_a
      SpButton.Y -> SDLK_s
      SpButton.L1 -> SDLK_q
      SpButton.R1 -> SDLK_e
      SpButton.L2 -> SDLK_TAB
      SpButton.R2 -> SDLK_BACKSPACE
      SpButton.START -> SDLK_RETURN
      SpButton.SELECT -> SDLK_RSHIFT
      SpButton.MENU -> SDLK_ESCAPE
      SpButton.VOL_UP, SpButton.VOL_DOWN -> 0
    }

  private fun buttonToSdlScancode(b: SpButton): Int =
    when (b) {
      SpButton.UP -> SDL_SCANCODE_UP
      SpButton.DOWN -> SDL_SCANCODE_DOWN
      SpButton.LEFT -> SDL_SCANCODE_LEFT
      SpButton.RIGHT -> SDL_SCANCODE_RIGHT
      SpButton.A -> SDL_SCANCODE_Z
      SpButton.B -> SDL_SCANCODE_X
      SpButton.X -> SDL_SCANCODE_A
      SpButton.Y -> SDL_SCANCODE_S
      SpButton.L1 -> SDL_SCANCODE_Q
      SpButton.R1 -> SDL_SCANCODE_E
      SpButton.L2 -> SDL_SCANCODE_TAB
      SpButton.R2 -> SDL_SCANCODE_BACKSPACE
      SpButton.START -> SDL_SCANCODE_RETURN
      SpButton.SELECT -> SDL_SCANCODE_RSHIFT
      SpButton.MENU -> SDL_SCANCODE_ESCAPE
      SpButton.VOL_UP, SpButton.VOL_DOWN -> 0
    }

  private fun buttonToSdlControllerButton(b: SpButton): Int =
    when (b) {
      SpButton.A -> SDL_CONTROLLER_BUTTON_A
      SpButton.B -> SDL_CONTROLLER_BUTTON_B
      SpButton.X -> SDL_CONTROLLER_BUTTON_X
      SpButton.Y -> SDL_CONTROLLER_BUTTON_Y
      SpButton.SELECT -> SDL_CONTROLLER_BUTTON_BACK
      SpButton.MENU -> SDL_CONTROLLER_BUTTON_GUIDE
      SpButton.START -> SDL_CONTROLLER_BUTTON_START
      SpButton.L1 -> SDL_CONTROLLER_BUTTON_LEFTSHOULDER
      SpButton.R1 -> SDL_CONTROLLER_BUTTON_RIGHTSHOULDER
      SpButton.UP -> SDL_CONTROLLER_BUTTON_DPAD_UP
      SpButton.DOWN -> SDL_CONTROLLER_BUTTON_DPAD_DOWN
      SpButton.LEFT -> SDL_CONTROLLER_BUTTON_DPAD_LEFT
      SpButton.RIGHT -> SDL_CONTROLLER_BUTTON_DPAD_RIGHT
      else -> -1
    }

  // --- Display & Render Target ---

  fun setDisplayMode(w: Int, h: Int) {
    val safeW = w.coerceIn(16, 2048)
    val safeH = h.coerceIn(16, 2048)
    synchronized(this) {
      if (backBitmap.width != safeW || backBitmap.height != safeH) {
        backBitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        backCanvas = Canvas(backBitmap)
      }
      logicalWidth = safeW
      logicalHeight = safeH
    }
  }

  fun setLogicalSize(w: Int, h: Int) {
    if (w > 0 && h > 0) {
      logicalWidth = w
      logicalHeight = h
      if (activeRenderTargetTexId == 0) {
        setDisplayMode(w, h)
      }
    }
  }

  fun getDisplaySize(): IntArray = intArrayOf(logicalWidth, logicalHeight)

  fun setRenderTarget(texId: Int) {
    activeRenderTargetTexId = if (texId > 0 && textures.containsKey(texId)) texId else 0
  }

  fun setDrawBlendMode(mode: Int) {
    drawBlendMode = mode
  }

  fun setRenderScale(sx: Float, sy: Float) {
    renderScaleX = if (sx > 0f) sx else 1f
    renderScaleY = if (sy > 0f) sy else 1f
  }

  fun setClipRect(enabled: Boolean, x: Int, y: Int, w: Int, h: Int) {
    clipEnabled = enabled
    if (enabled) {
      clipRect = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
    }
  }

  private fun activeCanvasAndSize(): Pair<Canvas, Bitmap> {
    val target = if (activeRenderTargetTexId > 0) textures[activeRenderTargetTexId] else null
    return if (target != null) Pair(target.canvas, target.bitmap) else Pair(backCanvas, backBitmap)
  }

  private fun makeDrawPaint(r: Int, g: Int, b: Int, a: Int, style: Paint.Style, strokeW: Float = 1f): Paint {
    val p = Paint().apply {
      color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
      this.style = style
      strokeWidth = strokeW
      isAntiAlias = false
    }
    when (drawBlendMode) {
      SDL_BLENDMODE_ADD -> p.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
      SDL_BLENDMODE_MOD -> p.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
      SDL_BLENDMODE_NONE -> if (a == 255) p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    return p
  }

  private fun drawWithState(block: (Canvas) -> Unit) {
    synchronized(this) {
      val (c, _) = activeCanvasAndSize()
      c.save()
      if (clipEnabled) c.clipRect(clipRect)
      if (renderScaleX != 1f || renderScaleY != 1f) c.scale(renderScaleX, renderScaleY)
      block(c)
      c.restore()
    }
  }

  fun clear(r: Int, g: Int, b: Int, a: Int) {
    synchronized(this) {
      val (c, _) = activeCanvasAndSize()
      c.drawColor(Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)), PorterDuff.Mode.SRC)
    }
  }

  fun fillRect(x: Float, y: Float, w: Float, h: Float, r: Int, g: Int, b: Int, a: Int) {
    drawWithState { c ->
      c.drawRect(x, y, x + w, y + h, makeDrawPaint(r, g, b, a, Paint.Style.FILL))
    }
  }

  fun drawRect(x: Float, y: Float, w: Float, h: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float = 1f) {
    drawWithState { c ->
      c.drawRect(x, y, x + w, y + h, makeDrawPaint(r, g, b, a, Paint.Style.STROKE, strokeW))
    }
  }

  fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float = 1f) {
    drawWithState { c ->
      c.drawLine(x1, y1, x2, y2, makeDrawPaint(r, g, b, a, Paint.Style.STROKE, strokeW))
    }
  }

  fun drawPoint(x: Float, y: Float, r: Int, g: Int, b: Int, a: Int) {
    drawWithState { c ->
      c.drawRect(x, y, x + 1f, y + 1f, makeDrawPaint(r, g, b, a, Paint.Style.FILL))
    }
  }

  fun drawCircle(cx: Float, cy: Float, radius: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float = 0f) {
    drawWithState { c ->
      val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
      c.drawCircle(cx, cy, radius, makeDrawPaint(r, g, b, a, style, strokeW.coerceAtLeast(1f)))
    }
  }

  fun drawEllipse(x: Float, y: Float, w: Float, h: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float = 0f) {
    drawWithState { c ->
      val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
      c.drawOval(RectF(x, y, x + w, y + h), makeDrawPaint(r, g, b, a, style, strokeW.coerceAtLeast(1f)))
    }
  }

  fun drawPolygon(pointsXy: FloatArray, r: Int, g: Int, b: Int, a: Int, strokeW: Float = 0f) {
    if (pointsXy.size < 4) return
    drawWithState { c ->
      val path = Path()
      path.moveTo(pointsXy[0], pointsXy[1])
      var i = 2
      while (i + 1 < pointsXy.size) {
        path.lineTo(pointsXy[i], pointsXy[i + 1])
        i += 2
      }
      path.close()
      val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
      c.drawPath(path, makeDrawPaint(r, g, b, a, style, strokeW.coerceAtLeast(1f)))
    }
  }

  fun present() {
    synchronized(this) {
      synchronized(frontBitmap) {
        val fc = Canvas(frontBitmap)
        fc.drawColor(Color.BLACK)
        val src = Rect(0, 0, backBitmap.width, backBitmap.height)
        val dst = Rect(0, 0, DISPLAY_WIDTH, DISPLAY_HEIGHT)
        fc.drawBitmap(backBitmap, src, dst, Paint().apply { isFilterBitmap = false })
      }
      hasPresentedFrame = true
      frameCounter.incrementAndGet()
    }
    onFramePresented(frontBitmap)
  }

  // --- Surfaces (CPU-side bitmaps, used by SDL_Surface & pygame.Surface) ---

  fun createSurface(w: Int, h: Int): Int {
    val id = nextId.incrementAndGet()
    val bmp = Bitmap.createBitmap(w.coerceIn(1, 2048), h.coerceIn(1, 2048), Bitmap.Config.ARGB_8888)
    surfaces[id] = SurfaceHolder(bmp)
    return id
  }

  fun freeSurface(id: Int) {
    surfaces.remove(id)
  }

  fun getSurfaceSize(id: Int): IntArray {
    val s = surfaces[id] ?: return intArrayOf(0, 0)
    return intArrayOf(s.bitmap.width, s.bitmap.height)
  }

  fun copySurface(id: Int): Int {
    val s = surfaces[id] ?: return 0
    val bmp = runCatching { s.bitmap.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull() ?: return 0
    val newId = nextId.incrementAndGet()
    surfaces[newId] = SurfaceHolder(bmp, colorKey = s.colorKey, alpha = s.alpha)
    return newId
  }

  fun loadImageSurface(path: String): Int {
    val file = File(path)
    if (!file.exists()) return 0
    val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return 0
    val mutable = runCatching { decoded.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
    if (mutable == null) {
      decoded.recycle()
      return 0
    }
    if (decoded != mutable) decoded.recycle()
    val id = nextId.incrementAndGet()
    surfaces[id] = SurfaceHolder(mutable)
    return id
  }

  fun loadImageSurfaceBytes(data: ByteArray): Int {
    if (data.isEmpty()) return 0
    val decoded = runCatching { BitmapFactory.decodeByteArray(data, 0, data.size) }.getOrNull() ?: return 0
    val mutable = runCatching { decoded.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
    if (mutable == null) {
      decoded.recycle()
      return 0
    }
    if (decoded != mutable) decoded.recycle()
    val id = nextId.incrementAndGet()
    surfaces[id] = SurfaceHolder(mutable)
    return id
  }

  fun saveSurfaceBmp(surfId: Int, path: String): Boolean {
    val s = surfaces[surfId] ?: return false
    val outFile = File(path)
    return runCatching {
      outFile.parentFile?.mkdirs()
      if (path.endsWith(".png", ignoreCase = true)) {
        outFile.outputStream().use { s.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
      } else {
        // Write standard 32-bit uncompressed BGRA BMP (top-down via negative height)
        val w = s.bitmap.width
        val h = s.bitmap.height
        val rowSize = w * 4
        val imgSize = rowSize * h
        val fileSize = 54 + imgSize
        val buf = java.nio.ByteBuffer.allocate(fileSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put('B'.code.toByte()).put('M'.code.toByte())
        buf.putInt(fileSize)
        buf.putInt(0)
        buf.putInt(54)
        buf.putInt(40)
        buf.putInt(w)
        buf.putInt(-h)
        buf.putShort(1)
        buf.putShort(32)
        buf.putInt(0)
        buf.putInt(imgSize)
        buf.putInt(2835).putInt(2835)
        buf.putInt(0).putInt(0)
        val pixels = IntArray(w * h)
        s.bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (px in pixels) {
          buf.put(Color.blue(px).toByte())
          buf.put(Color.green(px).toByte())
          buf.put(Color.red(px).toByte())
          buf.put(Color.alpha(px).toByte())
        }
        outFile.writeBytes(buf.array())
      }
      true
    }.getOrDefault(false)
  }

  fun readPixels(
    hasRect: Boolean,
    rx: Int,
    ry: Int,
    rw: Int,
    rh: Int,
    format: Int,
    rawPitch: Int,
  ): ByteArray {
    val (_, bmp) = activeCanvasAndSize()
    val x = if (hasRect) rx.coerceIn(0, bmp.width - 1) else 0
    val y = if (hasRect) ry.coerceIn(0, bmp.height - 1) else 0
    val w = if (hasRect) rw.coerceIn(1, bmp.width - x) else bmp.width
    val h = if (hasRect) rh.coerceIn(1, bmp.height - y) else bmp.height
    val bpp = when (format) {
      SDL_PIXELFORMAT_RGB565 -> 2
      SDL_PIXELFORMAT_RGB24 -> 3
      else -> 4
    }
    val pitch = if (rawPitch > 0) rawPitch else w * bpp
    val pixels = IntArray(w * h)
    synchronized(this) {
      bmp.getPixels(pixels, 0, w, x, y, w, h)
    }
    val out = ByteArray(pitch * h)
    for (row in 0 until h) {
      val rowStart = row * pitch
      for (col in 0 until w) {
        val c = pixels[row * w + col]
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        val a = Color.alpha(c)
        val i = rowStart + col * bpp
        if (i + bpp > out.size) break
        when (format) {
          SDL_PIXELFORMAT_RGB565 -> {
            val v = ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
            out[i] = (v and 0xFF).toByte()
            out[i + 1] = ((v shr 8) and 0xFF).toByte()
          }
          SDL_PIXELFORMAT_RGB24 -> {
            out[i] = r.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = b.toByte()
          }
          SDL_PIXELFORMAT_RGBA8888 -> {
            out[i] = a.toByte()
            out[i + 1] = b.toByte()
            out[i + 2] = g.toByte()
            out[i + 3] = r.toByte()
          }
          SDL_PIXELFORMAT_ABGR8888 -> {
            out[i] = r.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = b.toByte()
            out[i + 3] = a.toByte()
          }
          SDL_PIXELFORMAT_BGRA8888 -> {
            out[i] = a.toByte()
            out[i + 1] = r.toByte()
            out[i + 2] = g.toByte()
            out[i + 3] = b.toByte()
          }
          SDL_PIXELFORMAT_RGB888 -> {
            out[i] = b.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = r.toByte()
            out[i + 3] = 0xFF.toByte()
          }
          else -> {
            // ARGB8888 little-endian: [B, G, R, A]
            out[i] = b.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = r.toByte()
            out[i + 3] = a.toByte()
          }
        }
      }
    }
    return out
  }

  fun setSurfaceColorKey(id: Int, enabled: Boolean, r: Int, g: Int, b: Int) {
    val s = surfaces[id] ?: return
    if (!enabled) {
      s.colorKey = null
      return
    }
    val key = Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    s.colorKey = key
    val w = s.bitmap.width
    val h = s.bitmap.height
    val pixels = IntArray(w * h)
    s.bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val keyRgb = key and 0x00FFFFFF
    for (i in pixels.indices) {
      if ((pixels[i] and 0x00FFFFFF) == keyRgb) {
        pixels[i] = pixels[i] and 0x00FFFFFF
      }
    }
    s.bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
  }

  fun setSurfaceAlpha(id: Int, alpha: Int) {
    surfaces[id]?.alpha = alpha.coerceIn(0, 255)
  }

  fun fillSurfaceRect(
    id: Int,
    hasRect: Boolean,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    r: Int,
    g: Int,
    b: Int,
    a: Int,
  ) {
    val s = surfaces[id] ?: return
    val col = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    synchronized(s) {
      if (!hasRect) {
        s.canvas.drawColor(col, PorterDuff.Mode.SRC)
      } else {
        s.canvas.drawRect(x, y, x + w, y + h, Paint().apply { color = col; style = Paint.Style.FILL })
      }
    }
  }

  fun drawOnSurfaceRect(id: Int, x: Float, y: Float, w: Float, h: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float) {
    val s = surfaces[id] ?: return
    val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
    val p = Paint().apply { color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)); this.style = style; strokeWidth = strokeW.coerceAtLeast(1f) }
    synchronized(s) { s.canvas.drawRect(x, y, x + w, y + h, p) }
  }

  fun drawOnSurfaceCircle(id: Int, cx: Float, cy: Float, radius: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float) {
    val s = surfaces[id] ?: return
    val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
    val p = Paint().apply { color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)); this.style = style; strokeWidth = strokeW.coerceAtLeast(1f) }
    synchronized(s) { s.canvas.drawCircle(cx, cy, radius, p) }
  }

  fun drawOnSurfaceLine(id: Int, x1: Float, y1: Float, x2: Float, y2: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float) {
    val s = surfaces[id] ?: return
    val p = Paint().apply { color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)); style = Paint.Style.STROKE; strokeWidth = strokeW.coerceAtLeast(1f) }
    synchronized(s) { s.canvas.drawLine(x1, y1, x2, y2, p) }
  }

  fun drawOnSurfacePolygon(id: Int, pointsXy: FloatArray, r: Int, g: Int, b: Int, a: Int, strokeW: Float) {
    if (pointsXy.size < 4) return
    val s = surfaces[id] ?: return
    val path = Path().apply {
      moveTo(pointsXy[0], pointsXy[1])
      var i = 2
      while (i + 1 < pointsXy.size) {
        lineTo(pointsXy[i], pointsXy[i + 1])
        i += 2
      }
      close()
    }
    val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
    val p = Paint().apply { color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)); this.style = style; strokeWidth = strokeW.coerceAtLeast(1f) }
    synchronized(s) { s.canvas.drawPath(path, p) }
  }

  fun drawOnSurfaceEllipse(id: Int, x: Float, y: Float, w: Float, h: Float, r: Int, g: Int, b: Int, a: Int, strokeW: Float) {
    val s = surfaces[id] ?: return
    val style = if (strokeW > 0f) Paint.Style.STROKE else Paint.Style.FILL
    val p = Paint().apply { color = Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)); this.style = style; strokeWidth = strokeW.coerceAtLeast(1f) }
    synchronized(s) { s.canvas.drawOval(RectF(x, y, x + w, y + h), p) }
  }

  fun getSurfacePixel(id: Int, x: Int, y: Int): IntArray {
    val s = surfaces[id] ?: return intArrayOf(0, 0, 0, 0)
    if (x !in 0 until s.bitmap.width || y !in 0 until s.bitmap.height) return intArrayOf(0, 0, 0, 0)
    val c = s.bitmap.getPixel(x, y)
    return intArrayOf(Color.red(c), Color.green(c), Color.blue(c), Color.alpha(c))
  }

  fun setSurfacePixel(id: Int, x: Int, y: Int, r: Int, g: Int, b: Int, a: Int) {
    val s = surfaces[id] ?: return
    if (x !in 0 until s.bitmap.width || y !in 0 until s.bitmap.height) return
    s.bitmap.setPixel(x, y, Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)))
  }

  fun blitSurface(
    srcId: Int,
    dstId: Int, // 0 means display backBuffer
    hasSrc: Boolean,
    sx: Int,
    sy: Int,
    sw: Int,
    sh: Int,
    dx: Int,
    dy: Int,
    dw: Int,
    dh: Int,
  ) {
    val src = surfaces[srcId] ?: return
    val srcRect = if (hasSrc) Rect(sx, sy, sx + sw, sy + sh) else Rect(0, 0, src.bitmap.width, src.bitmap.height)
    val outW = if (dw > 0) dw else srcRect.width()
    val outH = if (dh > 0) dh else srcRect.height()
    val dstRect = Rect(dx, dy, dx + outW, dy + outH)
    val paint = Paint().apply {
      isFilterBitmap = false
      alpha = src.alpha
    }
    if (dstId == 0) {
      drawWithState { c -> c.drawBitmap(src.bitmap, srcRect, dstRect, paint) }
    } else {
      val dst = surfaces[dstId] ?: return
      synchronized(dst) { dst.canvas.drawBitmap(src.bitmap, srcRect, dstRect, paint) }
    }
  }

  fun transformSurface(srcId: Int, newW: Int, newH: Int, angleDeg: Float, flipH: Boolean, flipV: Boolean): Int {
    val src = surfaces[srcId] ?: return 0
    val m = Matrix()
    if (newW > 0 && newH > 0 && (newW != src.bitmap.width || newH != src.bitmap.height)) {
      m.postScale(newW.toFloat() / src.bitmap.width.coerceAtLeast(1), newH.toFloat() / src.bitmap.height.coerceAtLeast(1))
    }
    if (flipH || flipV) {
      m.postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
    }
    if (angleDeg != 0f) {
      m.postRotate(-angleDeg)
    }
    val transformed = Bitmap.createBitmap(src.bitmap, 0, 0, src.bitmap.width, src.bitmap.height, m, false)
    val mutable = if (transformed.isMutable) transformed else transformed.copy(Bitmap.Config.ARGB_8888, true)
    if (mutable != transformed) transformed.recycle()
    val id = nextId.incrementAndGet()
    surfaces[id] = SurfaceHolder(mutable, alpha = src.alpha)
    return id
  }

  fun updateSurfaceBytes(surfId: Int, data: ByteArray, pitch: Int, format: Int): Int {
    val s = surfaces[surfId] ?: return -1
    decodePixelsIntoBitmap(s.bitmap, 0, 0, s.bitmap.width, s.bitmap.height, data, pitch, format)
    return 0
  }

  // --- Textures (SDL_Texture) ---

  fun createTexture(w: Int, h: Int, format: Int): Int {
    val id = nextId.incrementAndGet()
    val bmp = Bitmap.createBitmap(w.coerceIn(1, 2048), h.coerceIn(1, 2048), Bitmap.Config.ARGB_8888)
    textures[id] = TextureHolder(bmp, format = format)
    return id
  }

  fun createTextureFromSurface(surfId: Int): Int {
    val src = surfaces[surfId] ?: return 0
    val bmp = runCatching { src.bitmap.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull() ?: return 0
    val id = nextId.incrementAndGet()
    textures[id] = TextureHolder(bmp)
    return id
  }

  fun destroyTexture(id: Int) {
    textures.remove(id)
    if (activeRenderTargetTexId == id) activeRenderTargetTexId = 0
  }

  fun queryTexture(id: Int): IntArray {
    val t = textures[id] ?: return intArrayOf(0, 0, 0)
    return intArrayOf(t.format, t.bitmap.width, t.bitmap.height)
  }

  fun setTextureBlendMode(id: Int, mode: Int) {
    textures[id]?.blendMode = mode
  }

  fun setTextureAlphaMod(id: Int, alpha: Int) {
    textures[id]?.alphaMod = alpha.coerceIn(0, 255)
  }

  fun setTextureColorMod(id: Int, r: Int, g: Int, b: Int) {
    textures[id]?.let {
      it.colorModR = r.coerceIn(0, 255)
      it.colorModG = g.coerceIn(0, 255)
      it.colorModB = b.coerceIn(0, 255)
    }
  }

  fun updateTextureBytes(
    texId: Int,
    hasRect: Boolean,
    rx: Int,
    ry: Int,
    rw: Int,
    rh: Int,
    data: ByteArray,
    pitch: Int,
    format: Int,
  ): Int {
    val tex = textures[texId] ?: return -1
    val x = if (hasRect) rx.coerceIn(0, tex.bitmap.width - 1) else 0
    val y = if (hasRect) ry.coerceIn(0, tex.bitmap.height - 1) else 0
    val w = if (hasRect) rw.coerceIn(1, tex.bitmap.width - x) else tex.bitmap.width
    val h = if (hasRect) rh.coerceIn(1, tex.bitmap.height - y) else tex.bitmap.height
    decodePixelsIntoBitmap(tex.bitmap, x, y, w, h, data, pitch, if (format != 0) format else tex.format)
    return 0
  }

  private fun decodePixelsIntoBitmap(
    bmp: Bitmap,
    dstX: Int,
    dstY: Int,
    w: Int,
    h: Int,
    data: ByteArray,
    rawPitch: Int,
    format: Int,
  ) {
    val bpp = when (format) {
      SDL_PIXELFORMAT_RGB565 -> 2
      SDL_PIXELFORMAT_RGB24 -> 3
      else -> 4
    }
    val pitch = if (rawPitch > 0) rawPitch else w * bpp
    val pixels = IntArray(w * h)
    for (row in 0 until h) {
      val rowStart = row * pitch
      for (col in 0 until w) {
        val i = rowStart + col * bpp
        if (i + bpp > data.size) break
        val argb = when (format) {
          SDL_PIXELFORMAT_RGB565 -> {
            val lo = data[i].toInt() and 0xFF
            val hi = data[i + 1].toInt() and 0xFF
            val v = lo or (hi shl 8)
            val r = ((v shr 11) and 0x1F) * 255 / 31
            val g = ((v shr 5) and 0x3F) * 255 / 63
            val b = (v and 0x1F) * 255 / 31
            Color.argb(255, r, g, b)
          }
          SDL_PIXELFORMAT_RGB24 -> {
            Color.argb(255, data[i].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i + 2].toInt() and 0xFF)
          }
          SDL_PIXELFORMAT_RGB888 -> {
            // Little-endian XRGB8888 -> [B, G, R, X]
            Color.argb(255, data[i + 2].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i].toInt() and 0xFF)
          }
          SDL_PIXELFORMAT_RGBA8888 -> {
            // Little-endian RGBA8888 -> [A, B, G, R]
            Color.argb(data[i].toInt() and 0xFF, data[i + 3].toInt() and 0xFF, data[i + 2].toInt() and 0xFF, data[i + 1].toInt() and 0xFF)
          }
          SDL_PIXELFORMAT_ABGR8888 -> {
            // Little-endian ABGR8888 -> [R, G, B, A]
            Color.argb(data[i + 3].toInt() and 0xFF, data[i].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i + 2].toInt() and 0xFF)
          }
          SDL_PIXELFORMAT_BGRA8888 -> {
            // Little-endian BGRA8888 -> [A, R, G, B]
            Color.argb(data[i].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i + 2].toInt() and 0xFF, data[i + 3].toInt() and 0xFF)
          }
          SDL_PIXELFORMAT_ARGB8888 -> {
            // Little-endian ARGB8888 -> [B, G, R, A]
            Color.argb(data[i + 3].toInt() and 0xFF, data[i + 2].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i].toInt() and 0xFF)
          }
          else -> {
            // Fallback little-endian ARGB8888 with opaque alpha if byte 3 is 0 across RGB888 data
            Color.argb(data[i + 3].toInt() and 0xFF, data[i + 2].toInt() and 0xFF, data[i + 1].toInt() and 0xFF, data[i].toInt() and 0xFF)
          }
        }
        pixels[row * w + col] = argb
      }
    }
    bmp.setPixels(pixels, 0, w, dstX, dstY, w, h)
  }

  fun renderCopy(
    texId: Int,
    hasSrc: Boolean,
    sx: Int,
    sy: Int,
    sw: Int,
    sh: Int,
    hasDst: Boolean,
    dx: Float,
    dy: Float,
    dw: Float,
    dh: Float,
    angleDeg: Double = 0.0,
    hasCenter: Boolean = false,
    cx: Float = 0f,
    cy: Float = 0f,
    flip: Int = 0,
  ) {
    val tex = textures[texId] ?: return
    val srcRect = if (hasSrc) Rect(sx, sy, sx + sw, sy + sh) else Rect(0, 0, tex.bitmap.width, tex.bitmap.height)
    drawWithState { c ->
      val (_, targetBmp) = activeCanvasAndSize()
      val dstRect =
        if (hasDst) RectF(dx, dy, dx + dw, dy + dh)
        else RectF(0f, 0f, targetBmp.width.toFloat(), targetBmp.height.toFloat())
      val paint = Paint().apply {
        isFilterBitmap = false
        alpha = tex.alphaMod
      }
      if (tex.colorModR != 255 || tex.colorModG != 255 || tex.colorModB != 255) {
        paint.colorFilter =
          PorterDuffColorFilter(Color.rgb(tex.colorModR, tex.colorModG, tex.colorModB), PorterDuff.Mode.MULTIPLY)
      }
      when (tex.blendMode) {
        SDL_BLENDMODE_ADD -> paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        SDL_BLENDMODE_MOD -> paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        SDL_BLENDMODE_NONE -> paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
      }

      if (angleDeg != 0.0 || flip != 0) {
        c.save()
        val px = if (hasCenter) dstRect.left + cx else dstRect.centerX()
        val py = if (hasCenter) dstRect.top + cy else dstRect.centerY()
        if (angleDeg != 0.0) c.rotate(angleDeg.toFloat(), px, py)
        if (flip != 0) {
          c.scale(
            if ((flip and SDL_FLIP_HORIZONTAL) != 0) -1f else 1f,
            if ((flip and SDL_FLIP_VERTICAL) != 0) -1f else 1f,
            px,
            py,
          )
        }
        c.drawBitmap(tex.bitmap, srcRect, dstRect, paint)
        c.restore()
      } else {
        c.drawBitmap(tex.bitmap, srcRect, dstRect, paint)
      }
    }
  }

  // --- Fonts (TTF) ---

  fun openFont(path: String, ptSize: Float, bold: Boolean = false, italic: Boolean = false): Int {
    val safeSize = ptSize.coerceIn(6f, 160f)
    val style =
      when {
        bold && italic -> Typeface.BOLD_ITALIC
        bold -> Typeface.BOLD
        italic -> Typeface.ITALIC
        else -> Typeface.NORMAL
      }
    val tf =
      if (path.isNotBlank() && File(path).exists()) {
        runCatching { Typeface.create(Typeface.createFromFile(File(path)), style) }
          .getOrElse { Typeface.create(Typeface.MONOSPACE, style) }
      } else {
        Typeface.create(Typeface.MONOSPACE, style)
      }
    val paint = Paint().apply {
      typeface = tf
      textSize = safeSize
      isAntiAlias = true
    }
    val id = nextId.incrementAndGet()
    fonts[id] = FontHolder(paint, path, safeSize)
    return id
  }

  fun closeFont(id: Int) {
    fonts.remove(id)
  }

  fun fontHeight(id: Int): Int {
    val f = fonts[id] ?: return 18
    val mh = ceil(f.paint.fontMetrics.descent - f.paint.fontMetrics.ascent).toInt()
    return if (mh > 0) mh else ceil(f.ptSize * 1.2f).toInt().coerceAtLeast(1)
  }

  fun fontLineSkip(id: Int): Int = fontHeight(id) + 2

  fun measureText(id: Int, text: String): IntArray {
    val f = fonts[id] ?: return intArrayOf(text.length * 9, 18)
    val w = ceil(f.paint.measureText(text)).toInt().coerceAtLeast(if (text.isEmpty()) 0 else 1)
    return intArrayOf(w, fontHeight(id))
  }

  fun renderTextSurface(
    fontId: Int,
    text: String,
    fgR: Int,
    fgG: Int,
    fgB: Int,
    fgA: Int,
    useBg: Boolean,
    bgR: Int,
    bgG: Int,
    bgB: Int,
    bgA: Int,
    wrapWidth: Int = 0,
  ): Int {
    val f = fonts[fontId] ?: fonts[openFont("", 18f)]!!
    val paint = Paint(f.paint).apply {
      color = Color.argb(fgA.coerceIn(0, 255), fgR.coerceIn(0, 255), fgG.coerceIn(0, 255), fgB.coerceIn(0, 255))
    }
    val lines =
      if (wrapWidth > 0 && text.isNotEmpty()) wrapText(text, paint, wrapWidth.toFloat())
      else text.split("\n")
    val lineH = fontHeight(fontId)
    val maxW = lines.maxOfOrNull { ceil(paint.measureText(it)).toInt() }?.coerceAtLeast(1) ?: 1
    val totalH = (lineH * lines.size.coerceAtLeast(1)).coerceAtLeast(1)
    val surfId = createSurface(maxW, totalH)
    val holder = surfaces[surfId] ?: return 0
    if (useBg) {
      holder.canvas.drawColor(Color.argb(bgA.coerceIn(0, 255), bgR.coerceIn(0, 255), bgG.coerceIn(0, 255), bgB.coerceIn(0, 255)))
    }
    val fm = paint.fontMetrics
    val ascent = if (fm.ascent < 0f) -fm.ascent else f.ptSize
    lines.forEachIndexed { idx, line ->
      holder.canvas.drawText(line, 0f, ascent + idx * lineH, paint)
    }
    return surfId
  }

  private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
    val out = mutableListOf<String>()
    for (paragraph in text.split("\n")) {
      if (paragraph.isEmpty()) {
        out.add("")
        continue
      }
      var current = ""
      for (word in paragraph.split(" ")) {
        val candidate = if (current.isEmpty()) word else "$current $word"
        if (paint.measureText(candidate) <= maxWidth || current.isEmpty()) {
          current = candidate
        } else {
          out.add(current)
          current = word
        }
      }
      if (current.isNotEmpty()) out.add(current)
    }
    return out
  }

  // --- Built-in Diagnostic Screens ---

  fun renderDiagnosticError(title: String, fullTraceback: String) {
    synchronized(this) {
      val c = Canvas(backBitmap)
      val w = backBitmap.width.toFloat()
      val h = backBitmap.height.toFloat()
      c.drawColor(Color.rgb(34, 8, 16))
      val headerPaint = Paint().apply {
        color = Color.rgb(244, 63, 94)
        textSize = (w * 0.025f).coerceIn(12f, 18f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        isAntiAlias = true
      }
      c.drawText(title, 18f, 32f, headerPaint)
      val bodyPaint = Paint().apply {
        color = Color.rgb(248, 250, 252)
        textSize = (w * 0.0175f).coerceIn(9f, 12.5f)
        typeface = Typeface.MONOSPACE
        isAntiAlias = true
      }
      val wrapped = wrapText(fullTraceback, bodyPaint, w - 36f)
      var y = 56f
      val step = bodyPaint.textSize * 1.35f
      for (line in wrapped) {
        if (y > h - 22f) {
          bodyPaint.color = Color.rgb(251, 191, 36)
          c.drawText("... full traceback in Developer Console (>_)", 18f, h - 10f, bodyPaint)
          break
        }
        c.drawText(line, 18f, y, bodyPaint)
        y += step
      }
    }
    present()
  }

  fun renderTerminalText(text: String) {
    renderTerminalLines(text.split("\n"))
  }

  fun renderTerminalLines(lines: List<String>) {
    synchronized(this) {
      val c = Canvas(backBitmap)
      val w = backBitmap.width.toFloat()
      val h = backBitmap.height.toFloat()
      c.drawColor(Color.rgb(8, 13, 22))
      val paint = Paint().apply {
        color = Color.rgb(56, 189, 248)
        textSize = 14f
        typeface = Typeface.MONOSPACE
        isAntiAlias = true
      }
      c.drawText("CPYTHON 3.11 STDOUT", 18f, 28f, paint)
      paint.color = Color.rgb(226, 232, 240)
      paint.textSize = 12f
      val maxLines = ((h - 52f) / 16f).toInt().coerceAtLeast(1)
      lines.takeLast(maxLines).forEachIndexed { idx, line ->
        c.drawText(line.take(78), 18f, 52f + idx * 16f, paint)
      }
    }
    present()
  }
}
