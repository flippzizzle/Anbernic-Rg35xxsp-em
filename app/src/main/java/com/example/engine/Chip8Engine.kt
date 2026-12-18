package com.example.engine

import com.example.model.SpButton
import kotlin.random.Random

/**
 * Pure-Kotlin CHIP-8 / Super-CHIP virtual machine (64x32 & 128x64)
 * mapped to the RG35XXSP hardware controls.
 */
class Chip8Engine {
  private val memory = ByteArray(4096)
  private val v = IntArray(16)
  private var iReg = 0
  private var pc = 0x200
  private val stack = IntArray(16)
  private var sp = 0
  private var delayTimer = 0
  private var soundTimer = 0

  var hiResMode: Boolean = false
    private set

  val width: Int
    get() = if (hiResMode) 128 else 64

  val height: Int
    get() = if (hiResMode) 64 else 32

  private var display = BooleanArray(64 * 32)
  private val keypad = BooleanArray(16)
  private var waitingKeyRegister = -1
  private val rplFlags = IntArray(8)

  var isRunning: Boolean = false
    private set

  var totalCycles: Long = 0L
    private set

  private val fontSet =
    intArrayOf(
      0xF0, 0x90, 0x90, 0x90, 0xF0, // 0
      0x20, 0x60, 0x20, 0x20, 0x70, // 1
      0xF0, 0x10, 0xF0, 0x80, 0xF0, // 2
      0xF0, 0x10, 0xF0, 0x10, 0xF0, // 3
      0x90, 0x90, 0xF0, 0x10, 0x10, // 4
      0xF0, 0x80, 0xF0, 0x10, 0xF0, // 5
      0xF0, 0x80, 0xF0, 0x90, 0xF0, // 6
      0xF0, 0x10, 0x20, 0x40, 0x40, // 7
      0xF0, 0x90, 0xF0, 0x90, 0xF0, // 8
      0xF0, 0x90, 0xF0, 0x10, 0xF0, // 9
      0xF0, 0x90, 0xF0, 0x90, 0x90, // A
      0xE0, 0x90, 0xE0, 0x90, 0xE0, // B
      0xF0, 0x80, 0x80, 0x80, 0xF0, // C
      0xE0, 0x90, 0x90, 0x90, 0xE0, // D
      0xF0, 0x80, 0xF0, 0x80, 0xF0, // E
      0xF0, 0x80, 0xF0, 0x80, 0x80, // F
    )

  fun loadRom(romBytes: ByteArray) {
    memory.fill(0)
    v.fill(0)
    stack.fill(0)
    rplFlags.fill(0)
    iReg = 0
    pc = 0x200
    sp = 0
    delayTimer = 0
    soundTimer = 0
    hiResMode = false
    display = BooleanArray(64 * 32)
    keypad.fill(false)
    waitingKeyRegister = -1
    totalCycles = 0L

    for (idx in fontSet.indices) {
      memory[0x050 + idx] = fontSet[idx].toByte()
    }
    val maxCopy = minOf(romBytes.size, memory.size - 0x200)
    for (idx in 0 until maxCopy) {
      memory[0x200 + idx] = romBytes[idx]
    }
    isRunning = true
  }

  fun updateInputs(pressed: Set<SpButton>) {
    keypad.fill(false)
    if (SpButton.UP in pressed) keypad[0x2] = true
    if (SpButton.DOWN in pressed) keypad[0x8] = true
    if (SpButton.LEFT in pressed) keypad[0x4] = true
    if (SpButton.RIGHT in pressed) keypad[0x6] = true
    if (SpButton.A in pressed) keypad[0x5] = true
    if (SpButton.B in pressed) keypad[0xF] = true
    if (SpButton.X in pressed) keypad[0x1] = true
    if (SpButton.Y in pressed) keypad[0xC] = true
    if (SpButton.L1 in pressed) keypad[0x3] = true
    if (SpButton.R1 in pressed) keypad[0xD] = true
    if (SpButton.START in pressed) keypad[0x0] = true
    if (SpButton.SELECT in pressed) keypad[0xA] = true
    if (SpButton.L2 in pressed) keypad[0x4] = true
    if (SpButton.R2 in pressed) keypad[0x6] = true

    if (waitingKeyRegister >= 0) {
      val pressedKey = keypad.indexOfFirst { it }
      if (pressedKey >= 0) {
        v[waitingKeyRegister] = pressedKey
        waitingKeyRegister = -1
      }
    }
  }

  fun stepFrame(cyclesPerFrame: Int = 12): Boolean {
    if (!isRunning) return false
    repeat(cyclesPerFrame) {
      if (waitingKeyRegister >= 0) return@repeat
      stepCycle()
    }
    if (delayTimer > 0) delayTimer--
    val beep = soundTimer > 0
    if (soundTimer > 0) soundTimer--
    return beep
  }

  fun snapshotPixels(): BooleanArray = display.copyOf()

  private fun stepCycle() {
    if (pc < 0 || pc + 1 >= memory.size) {
      isRunning = false
      return
    }
    val hi = memory[pc].toInt() and 0xFF
    val lo = memory[pc + 1].toInt() and 0xFF
    val opcode = (hi shl 8) or lo
    pc += 2
    totalCycles++

    val nnn = opcode and 0x0FFF
    val n = opcode and 0x000F
    val x = (opcode ushr 8) and 0x0F
    val y = (opcode ushr 4) and 0x0F
    val kk = opcode and 0x00FF

    when (opcode and 0xF000) {
      0x0000 -> {
        when {
          opcode == 0x00E0 -> display.fill(false)
          opcode == 0x00EE -> {
            if (sp > 0) {
              sp--
              pc = stack[sp]
            }
          }
          (opcode and 0xFFF0) == 0x00C0 -> {
            val w = width
            val h = height
            for (row in (h - 1) downTo n) {
              for (col in 0 until w) {
                display[row * w + col] = display[(row - n) * w + col]
              }
            }
            for (row in 0 until minOf(n, h)) {
              for (col in 0 until w) display[row * w + col] = false
            }
          }
          opcode == 0x00FB -> scrollRight(4)
          opcode == 0x00FC -> scrollLeft(4)
          opcode == 0x00FD -> isRunning = false
          opcode == 0x00FE -> {
            hiResMode = false
            display = BooleanArray(64 * 32)
          }
          opcode == 0x00FF -> {
            hiResMode = true
            display = BooleanArray(128 * 64)
          }
        }
      }
      0x1000 -> pc = nnn
      0x2000 -> {
        if (sp < stack.size) {
          stack[sp] = pc
          sp++
        }
        pc = nnn
      }
      0x3000 -> if (v[x] == kk) pc += 2
      0x4000 -> if (v[x] != kk) pc += 2
      0x5000 -> if ((opcode and 0x000F) == 0 && v[x] == v[y]) pc += 2
      0x6000 -> v[x] = kk
      0x7000 -> v[x] = (v[x] + kk) and 0xFF
      0x8000 -> {
        when (n) {
          0x0 -> v[x] = v[y]
          0x1 -> v[x] = v[x] or v[y]
          0x2 -> v[x] = v[x] and v[y]
          0x3 -> v[x] = v[x] xor v[y]
          0x4 -> {
            val sum = v[x] + v[y]
            v[0xF] = if (sum > 0xFF) 1 else 0
            v[x] = sum and 0xFF
          }
          0x5 -> {
            val notBorrow = if (v[x] >= v[y]) 1 else 0
            v[x] = (v[x] - v[y]) and 0xFF
            v[0xF] = notBorrow
          }
          0x6 -> {
            val lsb = v[x] and 0x1
            v[x] = (v[x] ushr 1) and 0xFF
            v[0xF] = lsb
          }
          0x7 -> {
            val notBorrow = if (v[y] >= v[x]) 1 else 0
            v[x] = (v[y] - v[x]) and 0xFF
            v[0xF] = notBorrow
          }
          0xE -> {
            val msb = (v[x] ushr 7) and 0x1
            v[x] = (v[x] shl 1) and 0xFF
            v[0xF] = msb
          }
        }
      }
      0x9000 -> if ((opcode and 0x000F) == 0 && v[x] != v[y]) pc += 2
      0xA000 -> iReg = nnn
      0xB000 -> pc = (nnn + v[0]) and 0xFFF
      0xC000 -> v[x] = Random.nextInt(256) and kk
      0xD000 -> drawSprite(v[x], v[y], n)
      0xE000 -> {
        val key = v[x] and 0x0F
        when (kk) {
          0x9E -> if (keypad[key]) pc += 2
          0xA1 -> if (!keypad[key]) pc += 2
        }
      }
      0xF000 -> {
        when (kk) {
          0x07 -> v[x] = delayTimer
          0x0A -> waitingKeyRegister = x
          0x15 -> delayTimer = v[x]
          0x18 -> soundTimer = v[x]
          0x1E -> iReg = (iReg + v[x]) and 0xFFF
          0x29 -> iReg = 0x050 + ((v[x] and 0x0F) * 5)
          0x33 -> {
            val value = v[x]
            if (iReg + 2 < memory.size) {
              memory[iReg] = (value / 100).toByte()
              memory[iReg + 1] = ((value / 10) % 10).toByte()
              memory[iReg + 2] = (value % 10).toByte()
            }
          }
          0x55 -> {
            for (idx in 0..x) {
              if (iReg + idx < memory.size) memory[iReg + idx] = v[idx].toByte()
            }
          }
          0x65 -> {
            for (idx in 0..x) {
              if (iReg + idx < memory.size) v[idx] = memory[iReg + idx].toInt() and 0xFF
            }
          }
          0x75 -> {
            for (idx in 0..minOf(x, 7)) rplFlags[idx] = v[idx]
          }
          0x85 -> {
            for (idx in 0..minOf(x, 7)) v[idx] = rplFlags[idx]
          }
        }
      }
    }
  }

  private fun drawSprite(startX: Int, startY: Int, heightRows: Int) {
    val w = width
    val h = height
    val rows = if (heightRows == 0 && hiResMode) 16 else heightRows
    val pxStart = startX % w
    val pyStart = startY % h
    v[0xF] = 0

    for (row in 0 until rows) {
      val py = (pyStart + row) % h
      if (heightRows == 0 && hiResMode) {
        val addr = iReg + row * 2
        if (addr + 1 >= memory.size) break
        val sprite16 = ((memory[addr].toInt() and 0xFF) shl 8) or (memory[addr + 1].toInt() and 0xFF)
        for (col in 0 until 16) {
          if ((sprite16 and (0x8000 ushr col)) != 0) {
            val px = (pxStart + col) % w
            val idx = py * w + px
            if (display[idx]) v[0xF] = 1
            display[idx] = !display[idx]
          }
        }
      } else {
        val addr = iReg + row
        if (addr >= memory.size) break
        val spriteByte = memory[addr].toInt() and 0xFF
        for (col in 0 until 8) {
          if ((spriteByte and (0x80 ushr col)) != 0) {
            val px = (pxStart + col) % w
            val idx = py * w + px
            if (display[idx]) v[0xF] = 1
            display[idx] = !display[idx]
          }
        }
      }
    }
  }

  private fun scrollRight(pixels: Int) {
    val w = width
    val h = height
    for (row in 0 until h) {
      for (col in (w - 1) downTo pixels) {
        display[row * w + col] = display[row * w + col - pixels]
      }
      for (col in 0 until pixels) display[row * w + col] = false
    }
  }

  private fun scrollLeft(pixels: Int) {
    val w = width
    val h = height
    for (row in 0 until h) {
      for (col in 0 until (w - pixels)) {
        display[row * w + col] = display[row * w + col + pixels]
      }
      for (col in (w - pixels) until w) display[row * w + col] = false
    }
  }

  companion object {
    val BUILT_IN_PADDLE_ROM: ByteArray =
      intArrayOf(
        // 0x200: Init paddle & ball
        0x60, 0x1C, // 0x200: V0 = 28 (paddle X)
        0x61, 0x1D, // 0x202: V1 = 29 (paddle Y)
        0x62, 0x1E, // 0x204: V2 = 30 (ball X)
        0x63, 0x08, // 0x206: V3 = 8  (ball Y)
        0x64, 0x01, // 0x208: V4 = 1  (ball dX)
        0x65, 0x01, // 0x20A: V5 = 1  (ball dY)
        // 0x20C: Main loop
        0x00, 0xE0, // 0x20C: CLS
        0xA2, 0x60, // 0x20E: I = 0x260 (paddle sprite)
        0xD0, 0x11, // 0x210: DRW V0, V1, 1
        0xA2, 0x62, // 0x212: I = 0x262 (ball sprite)
        0xD2, 0x31, // 0x214: DRW V2, V3, 1
        0x66, 0x02, // 0x216: V6 = 2
        0xF6, 0x15, // 0x218: DT = V6
        // 0x21A: Wait for DT == 0
        0xF6, 0x07, // 0x21A: V6 = DT
        0x36, 0x00, // 0x21C: SE V6, 0
        0x12, 0x1A, // 0x21E: JP 0x21A
        // Input checks
        0x67, 0x04, // 0x220: V7 = key 4 (LEFT)
        0xE7, 0xA1, // 0x222: SKNP V7
        0x70, 0xFE, // 0x224: V0 -= 2
        0x67, 0x06, // 0x226: V7 = key 6 (RIGHT)
        0xE7, 0xA1, // 0x228: SKNP V7
        0x70, 0x02, // 0x22A: V0 += 2
        0x68, 0x3F, // 0x22C: V8 = 0x3F
        0x80, 0x82, // 0x22E: V0 &= V8 (wrap 0..63)
        // Ball movement & bounce
        0x82, 0x44, // 0x230: V2 += V4
        0x42, 0x3E, // 0x232: SNE V2, 62
        0x64, 0xFF, // 0x234: V4 = -1
        0x42, 0x00, // 0x236: SNE V2, 0
        0x64, 0x01, // 0x238: V4 = +1
        0x83, 0x54, // 0x23A: V3 += V5
        0x43, 0x00, // 0x23C: SNE V3, 0
        0x65, 0x01, // 0x23E: V5 = +1
        0x43, 0x1C, // 0x240: SNE V3, 28
        0x65, 0xFF, // 0x242: V5 = -1
        0x43, 0x1C, // 0x244: SNE V3, 28
        0xF6, 0x18, // 0x246: ST = V6
        0x43, 0x1F, // 0x248: SNE V3, 31
        0x63, 0x04, // 0x24A: V3 = 4
        0x12, 0x0C, // 0x24C: JP 0x20C
        // 0x24E..0x25F: 18 bytes padding to align sprite at 0x260
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        // 0x260: Paddle sprite (8x1)
        0xFF, 0x00,
        // 0x262: Ball sprite (2x1)
        0xC0, 0x00,
      ).map { it.toByte() }.toByteArray()
  }
}
