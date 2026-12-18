package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * Parses and safely installs user-selected Anbernic app files (.zip, .love, .html, .lua, .py, .sh, .ch8, .json)
 * via Android Storage Access Framework URIs (zero storage permissions needed).
 */
object AnbernicPackageParser {

  fun importFromUri(context: Context, uri: Uri): Result<AnbernicAppEntry> = runCatching {
    val fileName = resolveFileName(context, uri) ?: "anbernic_app"
    val lower = fileName.lowercase()
    val appId = "app_" + UUID.randomUUID().toString().replace("-", "").take(10)
    val appsRoot = File(context.filesDir, "anbernic_apps").apply { mkdirs() }
    val appDir = File(appsRoot, appId).apply { mkdirs() }

    val input =
      context.contentResolver.openInputStream(uri)
        ?: error("Unable to open selected file stream.")

    input.use { stream ->
      when {
        lower.endsWith(".zip") || lower.endsWith(".love") || lower.endsWith(".anbernic") -> {
          extractZipSafely(stream, appDir)
          classifyDirectoryPackage(appId, fileName, appDir, isLoveArchive = lower.endsWith(".love"))
        }
        lower.endsWith(".html") || lower.endsWith(".htm") -> {
          val dest = File(appDir, "index.html")
          dest.outputStream().use { out -> stream.copyTo(out) }
          val title = extractHtmlTitle(dest.readText()) ?: fileName.substringBeforeLast('.')
          AnbernicAppEntry(
            id = appId,
            name = title,
            type = AnbernicAppType.WEB_BUNDLE,
            sourceFileName = fileName,
            localDirPath = appDir.absolutePath,
            entryFile = "index.html",
            description = "HTML5 / Canvas app running at 640x480 with RG35XXSP input bridge.",
            detectedBindings = listOf("KeyboardEvent", "Gamepad API", "window.RG35XXSP"),
            packageFiles = listOf("index.html"),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".lua") -> {
          val dest = File(appDir, fileName)
          dest.outputStream().use { out -> stream.copyTo(out) }
          AnbernicAppEntry(
            id = appId,
            name = fileName.substringBeforeLast('.'),
            type = AnbernicAppType.LOVE2D_LUA,
            sourceFileName = fileName,
            localDirPath = appDir.absolutePath,
            entryFile = fileName,
            description = "Lua / LÖVE2D script running at 640x480 on built-in LuaJ VM.",
            detectedBindings = listOf("love.graphics", "love.keyboard", "love.joystick"),
            packageFiles = listOf(fileName),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".py") -> {
          val dest = File(appDir, fileName)
          dest.outputStream().use { out -> stream.copyTo(out) }
          AnbernicAppEntry(
            id = appId,
            name = fileName.substringBeforeLast('.'),
            type = AnbernicAppType.PYTHON_PYGAME,
            sourceFileName = fileName,
            localDirPath = appDir.absolutePath,
            entryFile = fileName,
            description = "Python / Pygame app running at 640x480 on built-in Python runtime.",
            detectedBindings = listOf("pygame.display", "pygame.event", "pygame.key"),
            packageFiles = listOf(fileName),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".sh") -> {
          val dest = File(appDir, fileName)
          dest.outputStream().use { out -> stream.copyTo(out) }
          val scriptText = runCatching { dest.readText() }.getOrDefault("")
          AnbernicAppEntry(
            id = appId,
            name = fileName.substringBeforeLast('.'),
            type = AnbernicAppType.SHELL_SCRIPT,
            sourceFileName = fileName,
            localDirPath = appDir.absolutePath,
            entryFile = fileName,
            launchScript = scriptText.take(8000),
            description = "Shell / Dialog TUI script running in 640x480 terminal.",
            detectedBindings = listOf("Bash/TUI", "D-Pad Menu"),
            packageFiles = listOf(fileName),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".ch8") || lower.endsWith(".sc8") -> {
          val dest = File(appDir, fileName)
          dest.outputStream().use { out -> stream.copyTo(out) }
          AnbernicAppEntry(
            id = appId,
            name = fileName.substringBeforeLast('.'),
            type = AnbernicAppType.CHIP8_ROM,
            sourceFileName = fileName,
            localDirPath = appDir.absolutePath,
            entryFile = fileName,
            description = "CHIP-8 / Super-CHIP binary ROM running on native Kotlin VM.",
            detectedBindings = listOf("D-Pad (2/4/6/8)", "A (5)", "B (F)", "L1/R1"),
            packageFiles = listOf(fileName),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        else -> {
          val dest = File(appDir, fileName)
          dest.outputStream().use { out -> stream.copyTo(out) }
          val isElf = isElfBinary(dest)
          val scriptText = if (isElf) "" else runCatching { dest.readText() }.getOrDefault("")
          buildFallbackPackageEntry(
            appId = appId,
            sourceFileName = fileName,
            appDir = appDir,
            scriptFile = fileName,
            scriptText = scriptText,
            files = listOf(fileName),
            hasElfBinary = isElf,
          )
        }
      }
    }
  }

  private fun extractZipSafely(stream: java.io.InputStream, destDir: File) {
    val canonicalDest = destDir.canonicalPath + File.separator
    ZipInputStream(stream).use { zis ->
      var entry = zis.nextEntry
      var fileCount = 0
      while (entry != null) {
        fileCount++
        if (fileCount > 800) error("Archive exceeds 800-file limit.")
        val outFile = File(destDir, entry.name)
        val canonicalOut = outFile.canonicalPath
        if (!canonicalOut.startsWith(canonicalDest) && canonicalOut != destDir.canonicalPath) {
          throw SecurityException("Blocked unsafe zip path: ${entry.name}")
        }
        if (entry.isDirectory) {
          outFile.mkdirs()
        } else {
          outFile.parentFile?.mkdirs()
          FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
        }
        zis.closeEntry()
        entry = zis.nextEntry
      }
    }
  }

  private fun classifyDirectoryPackage(
    appId: String,
    sourceFileName: String,
    appDir: File,
    isLoveArchive: Boolean = false,
  ): AnbernicAppEntry {
    val allFiles =
      appDir
        .walkTopDown()
        .filter { it.isFile }
        .map { it.relativeTo(appDir).path.replace('\\', '/') }
        .filterNot { it.startsWith("__MACOSX/") || it.endsWith(".DS_Store") }
        .sorted()
        .toList()

    val manifestFile =
      allFiles.firstOrNull {
        it.equals("anbernic.json", ignoreCase = true) ||
          it.equals("port.json", ignoreCase = true) ||
          it.equals("config.json", ignoreCase = true) ||
          it.endsWith("/port.json", ignoreCase = true) ||
          it.endsWith("/config.json", ignoreCase = true)
      }

    var parsedName: String? = null
    var parsedDesc: String? = null
    var parsedAuthor: String? = null
    var parsedVersion: String? = null

    if (manifestFile != null) {
      runCatching {
        val obj = JSONObject(File(appDir, manifestFile).readText())
        parsedName = obj.optString("title").ifBlank { obj.optString("name") }.ifBlank { null }
        parsedDesc = obj.optString("description").ifBlank { null }
        parsedAuthor = obj.optString("author").ifBlank { null }
        parsedVersion = obj.optString("version").ifBlank { null }
      }
    }

    val shFile =
      allFiles.firstOrNull { it.endsWith("launch.sh", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".sh", ignoreCase = true) }
    val scriptText =
      shFile?.let { runCatching { File(appDir, it).readText() }.getOrDefault("") } ?: ""

    // 1. HTML5 / Web Bundle
    val htmlFile =
      allFiles.firstOrNull { it.equals("index.html", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/index.html", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true) }

    if (htmlFile != null) {
      val htmlTitle = extractHtmlTitle(File(appDir, htmlFile).readText())
      return AnbernicAppEntry(
        id = appId,
        name = parsedName ?: htmlTitle ?: sourceFileName.substringBeforeLast('.'),
        version = parsedVersion ?: "1.0",
        author = parsedAuthor ?: "Developer",
        type = AnbernicAppType.WEB_BUNDLE,
        sourceFileName = sourceFileName,
        localDirPath = appDir.absolutePath,
        entryFile = htmlFile,
        launchScript = scriptText.take(6000),
        description =
          parsedDesc ?: "Running HTML5/Canvas bundle ($htmlFile) at 640x480.",
        detectedBindings = listOf("KeyboardEvent", "Gamepad API", "window.RG35XXSP"),
        packageFiles = allFiles.take(50),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    // 2. LÖVE2D / Lua Bundle (main.lua or .lua or .love)
    val luaEntry =
      allFiles.firstOrNull { it.equals("main.lua", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/main.lua", ignoreCase = true) }
        ?: findScriptTargetInLaunchSh(scriptText, ".lua", allFiles)
        ?: allFiles.firstOrNull { it.endsWith(".lua", ignoreCase = true) }

    if (luaEntry != null || isLoveArchive) {
      val entry = luaEntry ?: allFiles.firstOrNull { it.endsWith(".lua", ignoreCase = true) } ?: "main.lua"
      return AnbernicAppEntry(
        id = appId,
        name = parsedName ?: sourceFileName.substringBeforeLast('.'),
        version = parsedVersion ?: "1.0",
        author = parsedAuthor ?: "Developer",
        type = AnbernicAppType.LOVE2D_LUA,
        sourceFileName = sourceFileName,
        localDirPath = appDir.absolutePath,
        entryFile = entry,
        launchScript = scriptText.take(6000),
        description = parsedDesc ?: "Running LÖVE2D/Lua app ($entry) at 640x480.",
        detectedBindings = listOf("love.graphics", "love.keyboard", "love.joystick"),
        packageFiles = allFiles.take(50),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    // 3. Python / Pygame Bundle (launch.sh target, main.py, app.py, or any .py)
    val pyEntry =
      findScriptTargetInLaunchSh(scriptText, ".py", allFiles)
        ?: allFiles.firstOrNull { it.equals("main.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/main.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("app.py", ignoreCase = true) || it.endsWith("run.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".py", ignoreCase = true) && !it.endsWith("__init__.py", true) }

    if (pyEntry != null) {
      return AnbernicAppEntry(
        id = appId,
        name = parsedName ?: sourceFileName.substringBeforeLast('.'),
        version = parsedVersion ?: "1.0",
        author = parsedAuthor ?: "Developer",
        type = AnbernicAppType.PYTHON_PYGAME,
        sourceFileName = sourceFileName,
        localDirPath = appDir.absolutePath,
        entryFile = pyEntry,
        launchScript = scriptText.take(6000),
        description = parsedDesc ?: "Running Python/Pygame app ($pyEntry) at 640x480.",
        detectedBindings = listOf("pygame.display", "pygame.event", "pygame.key"),
        packageFiles = allFiles.take(50),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    // 4. CHIP-8 ROM inside zip
    val ch8File = allFiles.firstOrNull {
      it.endsWith(".ch8", ignoreCase = true) || it.endsWith(".sc8", ignoreCase = true)
    }
    if (ch8File != null) {
      return AnbernicAppEntry(
        id = appId,
        name = parsedName ?: ch8File.substringAfterLast('/').substringBeforeLast('.'),
        version = parsedVersion ?: "1.0",
        author = parsedAuthor ?: "Developer",
        type = AnbernicAppType.CHIP8_ROM,
        sourceFileName = sourceFileName,
        localDirPath = appDir.absolutePath,
        entryFile = ch8File,
        description = parsedDesc ?: "CHIP-8 ROM extracted from $sourceFileName.",
        detectedBindings = listOf("D-Pad (2/4/6/8)", "A (5)", "B (F)"),
        packageFiles = allFiles.take(50),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    // 5. Check for compiled Linux ELF binary inside the zip
    val hasElfBinary =
      allFiles.any { rel ->
        val f = File(appDir, rel)
        f.length() > 16 && isElfBinary(f)
      }

    if (shFile != null && !hasElfBinary) {
      return AnbernicAppEntry(
        id = appId,
        name = parsedName ?: sourceFileName.substringBeforeLast('.'),
        version = parsedVersion ?: "1.0",
        author = parsedAuthor ?: "Developer",
        type = AnbernicAppType.SHELL_SCRIPT,
        sourceFileName = sourceFileName,
        localDirPath = appDir.absolutePath,
        entryFile = shFile,
        launchScript = scriptText.take(8000),
        description = parsedDesc ?: "Running shell script ($shFile) in 640x480 TUI.",
        detectedBindings = listOf("Bash/TUI", "D-Pad Menu"),
        packageFiles = allFiles.take(50),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    return buildFallbackPackageEntry(
      appId = appId,
      sourceFileName = sourceFileName,
      appDir = appDir,
      scriptFile = shFile ?: allFiles.firstOrNull().orEmpty(),
      scriptText = scriptText,
      files = allFiles.take(50),
      overrideName = parsedName,
      overrideDesc = parsedDesc,
      overrideAuthor = parsedAuthor,
      overrideVersion = parsedVersion,
      hasElfBinary = hasElfBinary,
    )
  }

  private fun findScriptTargetInLaunchSh(
    scriptText: String,
    extension: String,
    allFiles: List<String>,
  ): String? {
    if (scriptText.isBlank()) return null
    val match = Regex("([A-Za-z0-9_./-]+\\$extension)", RegexOption.IGNORE_CASE).find(scriptText)
    val rawName = match?.groupValues?.getOrNull(1)?.substringAfterLast('/') ?: return null
    return allFiles.firstOrNull { it.endsWith("/$rawName", true) || it.equals(rawName, true) }
  }

  private fun isElfBinary(file: File): Boolean {
    return runCatching {
      file.inputStream().use { s ->
        val header = ByteArray(4)
        if (s.read(header) < 4) return@use false
        header[0] == 0x7F.toByte() && header[1] == 'E'.code.toByte() && header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
      }
    }.getOrDefault(false)
  }

  private fun buildFallbackPackageEntry(
    appId: String,
    sourceFileName: String,
    appDir: File,
    scriptFile: String,
    scriptText: String,
    files: List<String>,
    overrideName: String? = null,
    overrideDesc: String? = null,
    overrideAuthor: String? = null,
    overrideVersion: String? = null,
    hasElfBinary: Boolean = false,
  ): AnbernicAppEntry {
    val bindings = mutableListOf<String>()
    if (hasElfBinary) bindings += "ARM64 Linux ELF"
    if (scriptText.contains("gptokeyb", ignoreCase = true)) bindings += "gptokeyb"
    if (scriptText.contains("SDL", ignoreCase = true)) bindings += "SDL2"
    if (bindings.isEmpty()) bindings += "Anbernic Package"

    return AnbernicAppEntry(
      id = appId,
      name = overrideName ?: sourceFileName.substringBeforeLast('.'),
      version = overrideVersion ?: "1.0",
      author = overrideAuthor ?: "Developer",
      type = AnbernicAppType.ANBERNIC_PACKAGE,
      sourceFileName = sourceFileName,
      localDirPath = appDir.absolutePath,
      entryFile = scriptFile,
      launchScript = scriptText.take(6000),
      description =
        overrideDesc
          ?: if (hasElfBinary) {
            "Contains compiled Linux ELF binary. Use HTML5, LÖVE2D (.lua/.love), Python/Pygame (.py), or Shell (.sh) to run directly on phone."
          } else {
            "Package inspector & RG35XXSP button/SDL harness."
          },
      detectedBindings = bindings,
      packageFiles = files,
      importedAtMillis = System.currentTimeMillis(),
    )
  }

  private fun extractHtmlTitle(html: String): String? {
    val match = Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE).find(html)
    return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
  }

  private fun resolveFileName(context: Context, uri: Uri): String? {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
      val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
      if (nameIndex >= 0 && cursor.moveToFirst()) {
        return cursor.getString(nameIndex)
      }
    }
    return uri.lastPathSegment?.substringAfterLast('/')
  }
}
