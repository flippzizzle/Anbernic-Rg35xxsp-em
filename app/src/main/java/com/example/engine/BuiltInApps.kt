package com.example.engine

import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType

/**
 * Built-in starter and diagnostic apps so developers can immediately test
 * RG35XXSP controls, 640x480 layout, audio, and CFW app grids on launch.
 */
object BuiltInApps {

  val entries: List<AnbernicAppEntry> =
    listOf(
      AnbernicAppEntry(
        id = "builtin_hw_tester",
        name = "RG35XXSP HW Tester",
        version = "1.2",
        author = "SP App Lab",
        type = AnbernicAppType.WEB_BUNDLE,
        sourceFileName = "hw_tester.html",
        description =
          "Interactive 640x480 hardware diagnostic: tests every button, D-pad diagonal, 4:3 safe grid, color bars, and WebAudio.",
        detectedBindings = listOf("window.RG35XXSP", "Gamepad API", "KeyboardEvent"),
        isBuiltIn = true,
      ),
      AnbernicAppEntry(
        id = "builtin_brickout",
        name = "Neon Breakout 480",
        version = "1.0",
        author = "SP App Lab",
        type = AnbernicAppType.WEB_BUNDLE,
        sourceFileName = "neon_breakout.html",
        description =
          "60fps 640x480 Canvas arcade demo controlled by D-Pad, A/B launch, Start pause, and Select speed boost.",
        detectedBindings = listOf("D-Pad", "A/B", "Start", "Select"),
        isBuiltIn = true,
      ),
      AnbernicAppEntry(
        id = "builtin_cfw_grid",
        name = "CFW App Grid Sim",
        version = "1.0",
        author = "SP App Lab",
        type = AnbernicAppType.WEB_BUNDLE,
        sourceFileName = "cfw_launcher.html",
        description =
          "Previews StockOS / MuOS 640x480 app launcher navigation, icon sizing, and launch.sh conventions.",
        detectedBindings = listOf("D-Pad", "A/B", "L1/R1", "Menu"),
        isBuiltIn = true,
      ),
      AnbernicAppEntry(
        id = "builtin_chip8_paddle",
        name = "CHIP-8 Paddle Test",
        version = "1.0",
        author = "Native VM",
        type = AnbernicAppType.CHIP8_ROM,
        sourceFileName = "paddle.ch8",
        description =
          "Pure-Kotlin CHIP-8 virtual machine executing binary opcodes. Use D-Pad Left/Right to bounce the ball.",
        detectedBindings = listOf("LEFT (0x4)", "RIGHT (0x6)"),
        isBuiltIn = true,
      ),
    )

  fun getBuiltInHtml(appId: String): String? =
    when (appId) {
      "builtin_hw_tester" -> HARDWARE_TESTER_HTML
      "builtin_brickout" -> NEON_BREAKOUT_HTML
      "builtin_cfw_grid" -> CFW_LAUNCHER_HTML
      else -> null
    }

  private val HARDWARE_TESTER_HTML =
    """
    <!DOCTYPE html>
    <html>
    <head><meta charset="utf-8"><title>RG35XXSP HW Tester</title></head>
    <body>
    <canvas id="c" width="640" height="480" style="width:100vw;height:100vh;display:block;"></canvas>
    <script>
      const canvas = document.getElementById('c');
      const ctx = canvas.getContext('2d');
      let mode = 0; // 0: Input Map, 1: 640x480 Safe Grid, 2: SMPTE Bars
      let lastBtn = 'NONE';
      let pressCount = 0;
      let audioCtx = null;

      function playBeep(freq) {
        try {
          if (!audioCtx) audioCtx = new (window.AudioContext || window.webkitAudioContext)();
          const osc = audioCtx.createOscillator();
          const gain = audioCtx.createGain();
          osc.type = 'square';
          osc.frequency.value = freq;
          gain.gain.value = 0.08;
          osc.connect(gain);
          gain.connect(audioCtx.destination);
          osc.start();
          osc.stop(audioCtx.currentTime + 0.07);
        } catch (e) {}
      }

      RG35XXSP.onButton((btn, down) => {
        if (down) {
          lastBtn = btn;
          pressCount++;
          console.log('BTN_DOWN: ' + btn);
          if (btn === 'X') mode = (mode + 1) % 3;
          if (btn === 'Y') mode = 0;
          if (btn === 'A') playBeep(523.25);
          if (btn === 'B') playBeep(392.00);
        }
      });

      function drawBtn(x, y, w, h, label, active, round) {
        ctx.save();
        ctx.fillStyle = active ? '#38bdf8' : '#1e293b';
        ctx.strokeStyle = active ? '#bae6fd' : '#475569';
        ctx.lineWidth = 2;
        ctx.beginPath();
        if (round) {
          ctx.arc(x + w/2, y + h/2, w/2, 0, Math.PI * 2);
        } else {
          ctx.roundRect(x, y, w, h, 6);
        }
        ctx.fill();
        ctx.stroke();
        ctx.fillStyle = active ? '#0f172a' : '#e2e8f0';
        ctx.font = 'bold 13px monospace';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText(label, x + w/2, y + h/2);
        ctx.restore();
      }

      let frames = 0, fps = 60, lastFpsTime = performance.now();
      function render(now) {
        frames++;
        if (now - lastFpsTime >= 1000) {
          fps = frames;
          frames = 0;
          lastFpsTime = now;
        }
        const st = RG35XXSP.getState();

        if (mode === 1) {
          ctx.fillStyle = '#090d16';
          ctx.fillRect(0, 0, 640, 480);
          ctx.strokeStyle = '#1e293b';
          ctx.lineWidth = 1;
          for (let x = 0; x <= 640; x += 32) {
            ctx.beginPath(); ctx.moveTo(x, 0); ctx.lineTo(x, 480); ctx.stroke();
          }
          for (let y = 0; y <= 480; y += 32) {
            ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(640, y); ctx.stroke();
          }
          ctx.strokeStyle = '#10b981';
          ctx.lineWidth = 2;
          ctx.strokeRect(16, 16, 608, 448);
          ctx.strokeStyle = '#f59e0b';
          ctx.strokeRect(32, 32, 576, 416);
          ctx.fillStyle = '#f8fafc';
          ctx.font = 'bold 18px monospace';
          ctx.textAlign = 'center';
          ctx.fillText('640 x 480 OVERSCAN & PIXEL GRID', 320, 220);
          ctx.fillStyle = '#94a3b8';
          ctx.font = '13px monospace';
          ctx.fillText('Green: 608x448 Safe | Amber: 576x416 Title | Press [X] Mode', 320, 250);
        } else if (mode === 2) {
          const cols = ['#e2e8f0','#facc15','#22d3ee','#4ade80','#e879f9','#f43f5e','#3b82f6'];
          const bw = 640 / cols.length;
          cols.forEach((c, i) => { ctx.fillStyle = c; ctx.fillRect(i*bw, 0, bw+1, 360); });
          ctx.fillStyle = '#0f172a'; ctx.fillRect(0, 360, 640, 120);
          ctx.fillStyle = '#fff'; ctx.font = 'bold 16px monospace'; ctx.textAlign = 'center';
          ctx.fillText('IPS COLOR CALIBRATION (640x480) — PRESS [X] NEXT', 320, 420);
        } else {
          ctx.fillStyle = '#0b101b';
          ctx.fillRect(0, 0, 640, 480);

          // Top header
          ctx.fillStyle = '#161f30';
          ctx.fillRect(0, 0, 640, 56);
          ctx.fillStyle = '#38bdf8';
          ctx.font = 'bold 18px monospace';
          ctx.textAlign = 'left';
          ctx.fillText('RG35XXSP HARDWARE INPUT TESTER', 20, 34);
          ctx.fillStyle = '#10b981';
          ctx.font = 'bold 14px monospace';
          ctx.textAlign = 'right';
          ctx.fillText('640x480 @ ' + fps + ' FPS', 620, 34);

          // Shoulder row
          drawBtn(24, 76, 86, 36, 'L2', st.L2, false);
          drawBtn(122, 76, 86, 36, 'L1', st.L1, false);
          drawBtn(432, 76, 86, 36, 'R1', st.R1, false);
          drawBtn(530, 76, 86, 36, 'R2', st.R2, false);
          drawBtn(276, 76, 88, 36, 'MENU', st.MENU, false);

          // D-Pad cross
          drawBtn(114, 154, 48, 48, 'UP', st.UP, false);
          drawBtn(114, 250, 48, 48, 'DN', st.DOWN, false);
          drawBtn(66, 202, 48, 48, 'LT', st.LEFT, false);
          drawBtn(162, 202, 48, 48, 'RT', st.RIGHT, false);
          ctx.fillStyle = '#334155';
          ctx.fillRect(114, 202, 48, 48);

          // Diamond ABXY
          drawBtn(474, 154, 48, 48, 'X', st.X, true);
          drawBtn(426, 202, 48, 48, 'Y', st.Y, true);
          drawBtn(522, 202, 48, 48, 'A', st.A, true);
          drawBtn(474, 250, 48, 48, 'B', st.B, true);

          // Select / Start / Vol
          drawBtn(222, 318, 86, 32, 'SELECT', st.SELECT, false);
          drawBtn(332, 318, 86, 32, 'START', st.START, false);
          drawBtn(24, 318, 66, 32, 'VOL-', st.VOL_DOWN, false);
          drawBtn(550, 318, 66, 32, 'VOL+', st.VOL_UP, false);

          // Telemetry box
          ctx.fillStyle = '#111827';
          ctx.strokeStyle = '#334155';
          ctx.lineWidth = 1.5;
          ctx.fillRect(24, 376, 592, 84);
          ctx.strokeRect(24, 376, 592, 84);

          const gp = navigator.getGamepads()[0];
          const activeList = Object.keys(st).filter(k => st[k]);
          ctx.fillStyle = '#e2e8f0';
          ctx.font = 'bold 14px monospace';
          ctx.textAlign = 'left';
          ctx.fillText('LAST: ' + lastBtn + '   EVENTS: ' + pressCount + '   GAMEPAD AXES: [' + gp.axes[0] + ',' + gp.axes[1] + ']', 40, 406);
          ctx.fillStyle = '#94a3b8';
          ctx.font = '13px monospace';
          ctx.fillText('ACTIVE: ' + (activeList.length ? activeList.join(' + ') : 'IDLE (Tap D-Pad, A/B/X/Y, L/R)'), 40, 430);
          ctx.fillStyle = '#38bdf8';
          ctx.fillText('[A/B] Audio Tone   [X] Cycle Grid/Color Bars', 40, 450);
        }
        requestAnimationFrame(render);
      }
      requestAnimationFrame(render);
    </script>
    </body>
    </html>
    """.trimIndent()

  private val NEON_BREAKOUT_HTML =
    """
    <!DOCTYPE html>
    <html>
    <head><meta charset="utf-8"><title>Neon Breakout 480</title></head>
    <body>
    <canvas id="game" width="640" height="480" style="width:100vw;height:100vh;display:block;"></canvas>
    <script>
      const canvas = document.getElementById('game');
      const ctx = canvas.getContext('2d');
      let paddleX = 270, paddleW = 100, ballX = 320, ballY = 400, dx = 4, dy = -4;
      let launched = false, paused = false, score = 0, lives = 3;
      const rows = 5, cols = 9, bw = 62, bh = 20, pad = 6, offX = 18, offY = 58;
      const colors = ['#f43f5e','#f59e0b','#10b981','#38bdf8','#a855f7'];
      let bricks = [];

      function resetBricks() {
        bricks = [];
        for (let r = 0; r < rows; r++) {
          for (let c = 0; c < cols; c++) {
            bricks.push({ x: offX + c*(bw+pad), y: offY + r*(bh+pad), alive: true, color: colors[r] });
          }
        }
      }
      resetBricks();

      RG35XXSP.onButton((btn, down) => {
        if (!down) return;
        if (btn === 'START') paused = !paused;
        if (btn === 'A' || btn === 'B') launched = true;
        if (btn === 'SELECT') { dx *= 1.15; dy *= 1.15; }
      });

      function tick() {
        const st = RG35XXSP.getState();
        if (!paused) {
          const speed = st.B ? 9 : 6;
          if (st.LEFT) paddleX = Math.max(8, paddleX - speed);
          if (st.RIGHT) paddleX = Math.min(632 - paddleW, paddleX + speed);

          if (!launched) {
            ballX = paddleX + paddleW / 2;
            ballY = 434;
          } else {
            ballX += dx;
            ballY += dy;
            if (ballX < 8 || ballX > 632) dx = -dx;
            if (ballY < 42) dy = -dy;
            if (ballY > 436 && ballY < 454 && ballX >= paddleX && ballX <= paddleX + paddleW && dy > 0) {
              const hit = (ballX - (paddleX + paddleW / 2)) / (paddleW / 2);
              dx = hit * 6;
              dy = -Math.abs(dy);
            }
            if (ballY > 480) {
              lives--;
              launched = false;
              if (lives <= 0) { lives = 3; score = 0; resetBricks(); }
            }
            bricks.forEach(b => {
              if (b.alive && ballX > b.x && ballX < b.x + bw && ballY > b.y && ballY < b.y + bh) {
                b.alive = false;
                dy = -dy;
                score += 100;
              }
            });
            if (bricks.every(b => !b.alive)) {
              resetBricks();
              launched = false;
            }
          }
        }

        ctx.fillStyle = '#070b14';
        ctx.fillRect(0, 0, 640, 480);

        ctx.fillStyle = '#111827';
        ctx.fillRect(0, 0, 640, 38);
        ctx.fillStyle = '#38bdf8';
        ctx.font = 'bold 16px monospace';
        ctx.fillText('NEON BREAKOUT 640x480', 16, 25);
        ctx.fillStyle = '#f8fafc';
        ctx.fillText('SCORE ' + score + '   LIVES ' + lives, 420, 25);

        bricks.forEach(b => {
          if (!b.alive) return;
          ctx.fillStyle = b.color;
          ctx.fillRect(b.x, b.y, bw, bh);
        });

        ctx.fillStyle = '#f8fafc';
        ctx.fillRect(paddleX, 444, paddleW, 12);

        ctx.beginPath();
        ctx.arc(ballX, ballY, 7, 0, Math.PI * 2);
        ctx.fillStyle = '#38bdf8';
        ctx.fill();

        if (!launched) {
          ctx.fillStyle = '#f59e0b';
          ctx.font = 'bold 16px monospace';
          ctx.textAlign = 'center';
          ctx.fillText('D-PAD MOVE  |  PRESS [A] TO LAUNCH', 320, 320);
          ctx.textAlign = 'left';
        }
        if (paused) {
          ctx.fillStyle = 'rgba(0,0,0,0.65)';
          ctx.fillRect(0, 0, 640, 480);
          ctx.fillStyle = '#f8fafc';
          ctx.font = 'bold 28px monospace';
          ctx.textAlign = 'center';
          ctx.fillText('PAUSED', 320, 240);
          ctx.textAlign = 'left';
        }
        requestAnimationFrame(tick);
      }
      requestAnimationFrame(tick);
    </script>
    </body>
    </html>
    """.trimIndent()

  private val CFW_LAUNCHER_HTML =
    """
    <!DOCTYPE html>
    <html>
    <head><meta charset="utf-8"><title>CFW App Grid Sim</title></head>
    <body>
    <canvas id="ui" width="640" height="480" style="width:100vw;height:100vh;display:block;"></canvas>
    <script>
      const c = document.getElementById('ui');
      const ctx = c.getContext('2d');
      const items = [
        { name: 'PortMaster App', path: '/mnt/mmc/Roms/PORTS/myapp.sh', tag: 'SDL2 640x480' },
        { name: 'MuOS Tool', path: '/mnt/sdcard/MUOS/application/tool.sh', tag: 'Python/PyGame' },
        { name: 'Web Canvas App', path: '/mnt/mmc/APPS/webapp/index.html', tag: 'HTML5 Bridge' },
        { name: 'LOVE2D Game', path: '/mnt/mmc/Roms/LOVE/game.love', tag: 'Lua 640x480' },
        { name: 'System Monitor', path: '/mnt/mmc/APPS/sysmon.sh', tag: 'Shell Script' },
        { name: 'Audio Player', path: '/mnt/mmc/APPS/music.sh', tag: 'SDL_Mixer' }
      ];
      let sel = 0, osIdx = 0;
      const osNames = ['MuOS Beans/Banana', 'StockOS Mod', 'Knulli / ES'];

      RG35XXSP.onButton((btn, down) => {
        if (!down) return;
        if (btn === 'RIGHT') sel = (sel + 1) % items.length;
        if (btn === 'LEFT') sel = (sel - 1 + items.length) % items.length;
        if (btn === 'DOWN') sel = (sel + 3) % items.length;
        if (btn === 'UP') sel = (sel - 3 + items.length) % items.length;
        if (btn === 'L1' || btn === 'R1') osIdx = (osIdx + 1) % osNames.length;
        if (btn === 'A') console.log('LAUNCH_SIM: ' + items[sel].path);
      });

      function draw() {
        ctx.fillStyle = '#0e131f';
        ctx.fillRect(0, 0, 640, 480);

        ctx.fillStyle = '#182235';
        ctx.fillRect(0, 0, 640, 50);
        ctx.fillStyle = '#f8fafc';
        ctx.font = 'bold 16px monospace';
        ctx.fillText('CFW PREVIEW: ' + osNames[osIdx], 20, 31);
        ctx.fillStyle = '#38bdf8';
        ctx.fillText('[L1/R1] Switch OS', 450, 31);

        items.forEach((it, idx) => {
          const col = idx % 3, row = Math.floor(idx / 3);
          const x = 24 + col * 202, y = 76 + row * 150;
          const active = idx === sel;
          ctx.fillStyle = active ? '#1e3a5f' : '#151d2e';
          ctx.strokeStyle = active ? '#38bdf8' : '#2a364f';
          ctx.lineWidth = active ? 3 : 1;
          ctx.fillRect(x, y, 186, 132);
          ctx.strokeRect(x, y, 186, 132);
          ctx.fillStyle = active ? '#38bdf8' : '#64748b';
          ctx.fillRect(x + 68, y + 18, 50, 50);
          ctx.fillStyle = '#f8fafc';
          ctx.font = 'bold 13px monospace';
          ctx.textAlign = 'center';
          ctx.fillText(it.name, x + 93, y + 92);
          ctx.fillStyle = '#94a3b8';
          ctx.font = '11px monospace';
          ctx.fillText(it.tag, x + 93, y + 114);
          ctx.textAlign = 'left';
        });

        ctx.fillStyle = '#131a29';
        ctx.fillRect(24, 390, 592, 68);
        ctx.fillStyle = '#10b981';
        ctx.font = 'bold 13px monospace';
        ctx.fillText('EXEC: ' + items[sel].path, 38, 418);
        ctx.fillStyle = '#94a3b8';
        ctx.fillText('Target: RG35XXSP 640x480 | Press [A] to log launch simulation', 38, 442);
        requestAnimationFrame(draw);
      }
      requestAnimationFrame(draw);
    </script>
    </body>
    </html>
    """.trimIndent()
}
