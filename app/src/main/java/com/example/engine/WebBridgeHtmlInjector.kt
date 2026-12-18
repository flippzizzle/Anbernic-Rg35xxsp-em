package com.example.engine

/**
 * Generates the JavaScript hardware bridge injected into HTML5 / Canvas Anbernic apps.
 * Provides:
 *  - window.Anbernic & window.RG35XXSP hardware API
 *  - Standard RetroArch / PortMaster KeyboardEvent dispatch
 *  - Standard HTML5 navigator.getGamepads() polyfill (17 buttons)
 *  - Console stdout/stderr forwarding to AndroidLogBridge
 */
object WebBridgeHtmlInjector {

  const val VIRTUAL_ORIGIN = "https://appassets.spapplab.local/"

  val bridgeScript: String =
    """
    (function() {
      if (window.__RG35XXSP_BRIDGE__) return;
      window.__RG35XXSP_BRIDGE__ = true;

      const pressedMap = Object.create(null);
      const listeners = [];

      const gpButtons = new Array(17).fill(null).map(() => ({
        pressed: false,
        touched: false,
        value: 0.0
      }));

      const virtualGamepad = {
        id: "Anbernic RG35XXSP Controller (STANDARD GAMEPAD)",
        index: 0,
        connected: true,
        timestamp: performance.now(),
        mapping: "standard",
        axes: [0.0, 0.0, 0.0, 0.0],
        buttons: gpButtons
      };

      try {
        navigator.getGamepads = function() {
          virtualGamepad.timestamp = performance.now();
          return [virtualGamepad, null, null, null];
        };
      } catch (e) {}

      function updateAxes() {
        const lx = (pressedMap["RIGHT"] ? 1 : 0) - (pressedMap["LEFT"] ? 1 : 0);
        const ly = (pressedMap["DOWN"] ? 1 : 0) - (pressedMap["UP"] ? 1 : 0);
        virtualGamepad.axes[0] = lx;
        virtualGamepad.axes[1] = ly;
      }

      window.RG35XXSP = {
        specs: {
          model: "RG35XXSP",
          width: 640,
          height: 480,
          aspect: "4:3",
          osTarget: "MuOS / StockOS / Knulli"
        },
        isPressed: function(name) {
          return !!pressedMap[String(name).toUpperCase()];
        },
        getState: function() {
          return Object.assign({}, pressedMap);
        },
        onButton: function(cb) {
          if (typeof cb === "function") listeners.push(cb);
        },
        log: function(msg) {
          if (window.AndroidLogBridge) window.AndroidLogBridge.log("INFO", String(msg));
        }
      };
      window.Anbernic = window.RG35XXSP;

      window.__spDispatchButton = function(btnName, isDown, key, code, keyCode, gpIdx) {
        const upper = String(btnName).toUpperCase();
        pressedMap[upper] = !!isDown;
        if (gpIdx >= 0 && gpIdx < gpButtons.length) {
          gpButtons[gpIdx].pressed = !!isDown;
          gpButtons[gpIdx].touched = !!isDown;
          gpButtons[gpIdx].value = isDown ? 1.0 : 0.0;
        }
        updateAxes();

        const evtType = isDown ? "keydown" : "keyup";
        try {
          const ev = new KeyboardEvent(evtType, {
            key: key,
            code: code,
            keyCode: keyCode,
            which: keyCode,
            bubbles: true,
            cancelable: true
          });
          window.dispatchEvent(ev);
          document.dispatchEvent(ev);
        } catch (e) {}

        for (let i = 0; i < listeners.length; i++) {
          try { listeners[i](upper, !!isDown, pressedMap); } catch (e) {}
        }
      };

      // Forward console output to SP App Lab Dev Inspector
      function forwardConsole(level, args) {
        if (!window.AndroidLogBridge) return;
        try {
          const text = Array.prototype.slice.call(args).map(function(a) {
            if (typeof a === "object") {
              try { return JSON.stringify(a); } catch (e) { return String(a); }
            }
            return String(a);
          }).join(" ");
          window.AndroidLogBridge.log(level, text);
        } catch (e) {}
      }

      const origLog = console.log;
      const origWarn = console.warn;
      const origErr = console.error;
      console.log = function() { forwardConsole("INFO", arguments); origLog.apply(console, arguments); };
      console.warn = function() { forwardConsole("WARN", arguments); origWarn.apply(console, arguments); };
      console.error = function() { forwardConsole("ERROR", arguments); origErr.apply(console, arguments); };

      window.addEventListener("error", function(ev) {
        if (window.AndroidLogBridge) {
          window.AndroidLogBridge.log("ERROR", ev.message + " (line " + ev.lineno + ")");
        }
      });
    })();
    """.trimIndent()

  fun injectIntoHtml(rawHtml: String): String {
    val bridgeTag =
      """
      <meta name="viewport" content="width=640, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
      <style>
        html, body {
          margin: 0;
          padding: 0;
          width: 100%;
          height: 100%;
          overflow: hidden;
          background: #000;
          user-select: none;
          -webkit-user-select: none;
        }
      </style>
      <script>$bridgeScript</script>
      """.trimIndent()

    val headIdx = rawHtml.indexOf("<head>", ignoreCase = true)
    if (headIdx >= 0) {
      val insertAt = headIdx + "<head>".length
      return rawHtml.substring(0, insertAt) + "\n" + bridgeTag + "\n" + rawHtml.substring(insertAt)
    }
    val htmlIdx = rawHtml.indexOf("<html", ignoreCase = true)
    if (htmlIdx >= 0) {
      val closeBracket = rawHtml.indexOf(">", htmlIdx)
      if (closeBracket >= 0) {
        return rawHtml.substring(0, closeBracket + 1) +
          "\n<head>$bridgeTag</head>\n" +
          rawHtml.substring(closeBracket + 1)
      }
    }
    return "<!DOCTYPE html><html><head>$bridgeTag</head><body>$rawHtml</body></html>"
  }
}
