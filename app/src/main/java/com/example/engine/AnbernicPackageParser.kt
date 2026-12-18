package com.example.engine

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * Parses and safely installs Anbernic apps from single files/archives (.zip, .love, .py, .lua, .html, .sh, .ch8)
 * OR directly from user-selected project / Roms/APPS directories via Android Storage Access Framework
 * (OpenDocument & OpenDocumentTree, zero broad storage permissions required).
 */
object AnbernicPackageParser {

  private const val MAX_IMPORT_FILES = 800

  fun getVirtualSdAppsDir(context: Context): File =
    File(context.filesDir, "virtual_sd/Roms/APPS").apply { mkdirs() }

  fun getAppsRootDir(context: Context): File =
    File(context.filesDir, "anbernic_apps").apply { mkdirs() }

  fun importFromUri(context: Context, uri: Uri): Result<AnbernicAppEntry> = runCatching {
    val fileName = resolveFileName(context, uri) ?: "anbernic_app"
    val lower = fileName.lowercase()
    val appId = "app_" + UUID.randomUUID().toString().replace("-", "").take(10)
    val appsRoot = getAppsRootDir(context)
    val virtualSdApps = getVirtualSdAppsDir(context)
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
          // Mirror .sh launcher onto Virtual SD APPS/ as well
          runCatching { File(virtualSdApps, fileName).writeText(scriptText) }
          buildEntryForShellLauncher(
            appId = appId,
            fileName = fileName,
            appDir = appDir,
            scriptText = scriptText,
            searchRoots = listOf(virtualSdApps, appsRoot),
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

  /**
   * Installs an app folder (e.g. "Equine Studio/") or an entire Anbernic "APPS/" folder
   * into the Virtual Anbernic SD Card (`virtual_sd/Roms/APPS/`), just like copying files onto
   * a real Anbernic SD card, and returns all runnable apps discovered inside.
   */
  fun importFromDirectoryUri(context: Context, treeUri: Uri): Result<List<AnbernicAppEntry>> = runCatching {
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
    val folderName = resolveTreeDisplayName(context, rootDocUri)
      ?: rootDocId.substringAfterLast('/').substringAfterLast(':').ifBlank { "AnbernicApp" }

    val virtualSdApps = getVirtualSdAppsDir(context)
    val normalizedName = folderName.trim()
    val isCollectionFolder =
      normalizedName.equals("APPS", ignoreCase = true) ||
        normalizedName.equals("Roms", ignoreCase = true) ||
        normalizedName.equals("ROMS", ignoreCase = true)

    val installTargetDir =
      if (isCollectionFolder) virtualSdApps
      else File(virtualSdApps, sanitizeFileName(normalizedName)).apply { mkdirs() }

    val fileCounter = IntArray(1)
    copyTreeRecursively(context, treeUri, rootDocId, installTargetDir, fileCounter)
    if (fileCounter[0] == 0) {
      error("Selected folder contains no files.")
    }

    // Check if installed folder itself is directly a single app (e.g. Equine Studio/game.py or main.lua)
    val directEntry =
      if (!isCollectionFolder) {
        val directFiles = listPackageFiles(installTargetDir)
        val hasDirectEntry = directFiles.any {
          it.endsWith(".py", true) || it.endsWith(".lua", true) || it.endsWith(".html", true) || it.endsWith(".ch8", true)
        }
        if (hasDirectEntry) {
          val siblingSh = File(virtualSdApps, "$normalizedName.sh").takeIf { it.exists() }
          val shText = siblingSh?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
          val entry = classifyDirectoryPackage(
            appId = "sd_" + sanitizeId(normalizedName),
            sourceFileName = normalizedName,
            appDir = installTargetDir,
          )
          if (shText.isNotBlank() && entry.launchScript.isBlank()) {
            entry.copy(launchScript = shText.take(6000))
          } else {
            entry
          }
        } else {
          null
        }
      } else {
        null
      }

    if (directEntry != null) {
      return@runCatching listOf(directEntry)
    }

    // Otherwise, discover apps inside sub-directories & .sh launchers (e.g. Roms/APPS/ layout)
    val discovered = mutableListOf<AnbernicAppEntry>()
    val subDirs = installTargetDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name }.orEmpty()
    for (sub in subDirs) {
      val files = listPackageFiles(sub)
      if (files.isEmpty()) continue
      val siblingSh = File(installTargetDir, "${sub.name}.sh").takeIf { it.exists() }
      val shText = siblingSh?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
      val app = classifyDirectoryPackage(
        appId = "sd_" + sanitizeId(sub.name),
        sourceFileName = sub.name,
        appDir = sub,
      )
      discovered += if (shText.isNotBlank() && app.launchScript.isBlank()) app.copy(launchScript = shText.take(6000)) else app
    }

    // Any standalone .py / .lua / .html / .ch8 files at the collection root
    val rootStandaloneFiles =
      installTargetDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    for (f in rootStandaloneFiles) {
      val lower = f.name.lowercase()
      when {
        lower.endsWith(".py") -> {
          discovered += AnbernicAppEntry(
            id = "sd_" + sanitizeId(f.nameWithoutExtension),
            name = f.nameWithoutExtension,
            type = AnbernicAppType.PYTHON_PYGAME,
            sourceFileName = f.name,
            localDirPath = installTargetDir.absolutePath,
            entryFile = f.name,
            description = "Python / Pygame app installed in Virtual SD (${f.name}).",
            detectedBindings = listOf("pygame.display", "pygame.event", "pygame.key"),
            packageFiles = listOf(f.name),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".lua") -> {
          discovered += AnbernicAppEntry(
            id = "sd_" + sanitizeId(f.nameWithoutExtension),
            name = f.nameWithoutExtension,
            type = AnbernicAppType.LOVE2D_LUA,
            sourceFileName = f.name,
            localDirPath = installTargetDir.absolutePath,
            entryFile = f.name,
            description = "LÖVE2D / Lua script installed in Virtual SD (${f.name}).",
            detectedBindings = listOf("love.graphics", "love.keyboard", "love.joystick"),
            packageFiles = listOf(f.name),
            importedAtMillis = System.currentTimeMillis(),
          )
        }
        lower.endsWith(".sh") -> {
          // Only add standalone .sh if we don't already have its paired folder app
          val pairedExists = discovered.any { it.name.equals(f.nameWithoutExtension, ignoreCase = true) }
          if (!pairedExists) {
            val scriptText = runCatching { f.readText() }.getOrDefault("")
            discovered += buildEntryForShellLauncher(
              appId = "sd_" + sanitizeId(f.nameWithoutExtension),
              fileName = f.name,
              appDir = installTargetDir,
              scriptText = scriptText,
              searchRoots = listOf(installTargetDir, virtualSdApps, getAppsRootDir(context)),
            )
          }
        }
      }
    }

    if (discovered.isEmpty()) {
      listOf(classifyDirectoryPackage("sd_" + sanitizeId(normalizedName), normalizedName, installTargetDir))
    } else {
      discovered
    }
  }

  /**
   * Attempts to resolve a standalone .sh launcher script against previously installed
   * Virtual SD folders or imported app directories (e.g., `Equine Studio.sh` -> `Equine Studio/game.py`).
   */
  fun tryResolveShellLauncher(context: Context, existing: AnbernicAppEntry): AnbernicAppEntry? {
    if (existing.type != AnbernicAppType.SHELL_SCRIPT) return null
    val resolved =
      buildEntryForShellLauncher(
        appId = existing.id,
        fileName = existing.sourceFileName,
        appDir = File(existing.localDirPath),
        scriptText = existing.launchScript,
        searchRoots = listOf(getVirtualSdAppsDir(context), getAppsRootDir(context)),
      )
    return if (resolved.type != AnbernicAppType.SHELL_SCRIPT) resolved else null
  }

  private fun buildEntryForShellLauncher(
    appId: String,
    fileName: String,
    appDir: File,
    scriptText: String,
    searchRoots: List<File>,
  ): AnbernicAppEntry {
    val baseName = fileName.substringBeforeLast('.')
    val targetHints = extractTargetPathsFromShell(scriptText, baseName)

    for (hint in targetHints) {
      val matched = findTargetFileInRoots(hint, searchRoots)
      if (matched != null) {
        val (targetRoot, relEntry) = matched
        val matchedFiles = listPackageFiles(targetRoot).take(50)
        val lower = relEntry.lowercase()
        return when {
          lower.endsWith(".py") -> AnbernicAppEntry(
            id = appId,
            name = baseName,
            type = AnbernicAppType.PYTHON_PYGAME,
            sourceFileName = fileName,
            localDirPath = targetRoot.absolutePath,
            entryFile = relEntry,
            launchScript = scriptText.take(6000),
            description = "Launched via $fileName -> $relEntry",
            detectedBindings = listOf("pygame.display", "pygame.event", "pygame.joystick"),
            packageFiles = matchedFiles,
            importedAtMillis = System.currentTimeMillis(),
          )
          lower.endsWith(".lua") -> AnbernicAppEntry(
            id = appId,
            name = baseName,
            type = AnbernicAppType.LOVE2D_LUA,
            sourceFileName = fileName,
            localDirPath = targetRoot.absolutePath,
            entryFile = relEntry,
            launchScript = scriptText.take(6000),
            description = "Launched via $fileName -> $relEntry",
            detectedBindings = listOf("love.graphics", "love.keyboard", "love.joystick"),
            packageFiles = matchedFiles,
            importedAtMillis = System.currentTimeMillis(),
          )
          lower.endsWith(".html") || lower.endsWith(".htm") -> AnbernicAppEntry(
            id = appId,
            name = baseName,
            type = AnbernicAppType.WEB_BUNDLE,
            sourceFileName = fileName,
            localDirPath = targetRoot.absolutePath,
            entryFile = relEntry,
            launchScript = scriptText.take(6000),
            description = "Launched via $fileName -> $relEntry",
            detectedBindings = listOf("KeyboardEvent", "Gamepad API", "window.RG35XXSP"),
            packageFiles = matchedFiles,
            importedAtMillis = System.currentTimeMillis(),
          )
          else -> break
        }
      }
    }

    val expectedHint = targetHints.firstOrNull { it.contains('.') }
    val desc =
      if (expectedHint != null) {
        "Launcher script expects '$expectedHint'. Install the app folder (SD Folder) or .zip package to launch it."
      } else {
        "Shell / Dialog TUI script running in 640x480 terminal."
      }

    return AnbernicAppEntry(
      id = appId,
      name = baseName,
      type = AnbernicAppType.SHELL_SCRIPT,
      sourceFileName = fileName,
      localDirPath = appDir.absolutePath,
      entryFile = fileName,
      launchScript = scriptText.take(8000),
      description = desc,
      detectedBindings = listOf("Bash/TUI", "D-Pad Menu"),
      packageFiles = listOf(fileName),
      importedAtMillis = System.currentTimeMillis(),
    )
  }

  internal fun extractTargetPathsFromShell(scriptText: String, baseName: String = ""): List<String> {
    val candidates = linkedSetOf<String>()
    // Match quoted substrings containing .py / .lua / .html / .ch8 (supports spaces like "Equine Studio/game.py")
    Regex("\"([^\"]+\\.(?:py|lua|html|htm|ch8))\"|'([^']+\\.(?:py|lua|html|htm|ch8))'", RegexOption.IGNORE_CASE)
      .findAll(scriptText)
      .forEach { m ->
        val raw = m.groupValues[1].ifEmpty { m.groupValues[2] }.replace('\\', '/')
        val cleaned = raw.replace(Regex("^\\$\\([^)]+\\)/?"), "").replace(Regex("^\\$\\{?[A-Za-z0-9_]+\\}?/?"), "")
        if (cleaned.isNotBlank()) candidates.add(cleaned.trimStart('/'))
      }
    // Match unquoted paths like Equine_Studio/game.py or game.py
    Regex("([A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*\\.(?:py|lua|html|htm|ch8))", RegexOption.IGNORE_CASE)
      .findAll(scriptText)
      .forEach { m ->
        candidates.add(m.groupValues[1].trimStart('/'))
      }
    if (baseName.isNotBlank()) {
      candidates.add("$baseName/main.py")
      candidates.add("$baseName/game.py")
      candidates.add("$baseName/main.lua")
      candidates.add("$baseName/index.html")
    }
    return candidates.toList()
  }

  private fun findTargetFileInRoots(hint: String, roots: List<File>): Pair<File, String>? {
    val normalizedHint = hint.trimStart('/')
    val fileNameOnly = normalizedHint.substringAfterLast('/')
    val folderHint = normalizedHint.substringBeforeLast('/', "").substringAfterLast('/')

    for (root in roots) {
      if (!root.exists()) continue
      // Direct check in root
      val direct = File(root, normalizedHint)
      if (direct.exists() && direct.isFile) {
        val baseDir = direct.parentFile ?: root
        return baseDir to direct.name
      }
      // Search imported zip/app folders inside root
      val matched =
        root.walkTopDown()
          .maxDepth(4)
          .filter { it.isFile }
          .firstOrNull { f ->
            val rel = f.relativeTo(root).path.replace('\\', '/')
            rel.equals(normalizedHint, ignoreCase = true) ||
              rel.endsWith("/$normalizedHint", ignoreCase = true) ||
              (folderHint.isNotBlank() && f.parentFile?.name.equals(folderHint, true) && f.name.equals(fileNameOnly, true))
          }
      if (matched != null) {
        val appContainer = matched.parentFile ?: root
        return appContainer to matched.name
      }
    }
    return null
  }

  private fun copyTreeRecursively(
    context: Context,
    treeUri: Uri,
    docId: String,
    destDir: File,
    fileCounter: IntArray,
  ) {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    val cursor: Cursor = context.contentResolver.query(childrenUri, projection, null, null, null) ?: return
    cursor.use { c ->
      val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
      while (c.moveToNext()) {
        if (fileCounter[0] >= MAX_IMPORT_FILES) return
        val childId = c.getString(idIdx)
        val rawName = c.getString(nameIdx) ?: continue
        if (rawName.startsWith(".") || rawName == "__pycache__" || rawName == "__MACOSX" || rawName == ".git") {
          continue
        }
        val childName = sanitizeFileName(rawName)
        val mime = c.getString(mimeIdx) ?: ""
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
          val subDir = File(destDir, childName).apply { mkdirs() }
          copyTreeRecursively(context, treeUri, childId, subDir, fileCounter)
        } else {
          val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
          val outFile = File(destDir, childName)
          if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) continue
          outFile.parentFile?.mkdirs()
          context.contentResolver.openInputStream(docUri)?.use { input ->
            FileOutputStream(outFile).use { fos -> input.copyTo(fos) }
          }
          fileCounter[0]++
        }
      }
    }
  }

  private fun resolveTreeDisplayName(context: Context, docUri: Uri): String? {
    return runCatching {
      context.contentResolver.query(
        docUri,
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null,
      )?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull()
  }

  private fun sanitizeFileName(name: String): String =
    name.replace('/', '_').replace('\\', '_').replace("..", "_")

  private fun sanitizeId(name: String): String =
    name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "app" }

  private fun extractZipSafely(stream: java.io.InputStream, destDir: File) {
    val canonicalDest = destDir.canonicalPath + File.separator
    ZipInputStream(stream).use { zis ->
      var entry = zis.nextEntry
      var fileCount = 0
      while (entry != null) {
        fileCount++
        if (fileCount > MAX_IMPORT_FILES) error("Archive exceeds $MAX_IMPORT_FILES-file limit.")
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

  private fun listPackageFiles(appDir: File): List<String> =
    appDir
      .walkTopDown()
      .filter { it.isFile }
      .map { it.relativeTo(appDir).path.replace('\\', '/') }
      .filterNot { it.startsWith("__MACOSX/") || it.endsWith(".DS_Store") || it.contains("__pycache__/") }
      .sorted()
      .toList()

  private fun classifyDirectoryPackage(
    appId: String,
    sourceFileName: String,
    appDir: File,
    isLoveArchive: Boolean = false,
  ): AnbernicAppEntry {
    val allFiles = listPackageFiles(appDir)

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

    // 3. Python / Pygame Bundle (launch.sh target, main.py, game.py, app.py, or any .py)
    val pyEntry =
      findScriptTargetInLaunchSh(scriptText, ".py", allFiles)
        ?: allFiles.firstOrNull { it.equals("main.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/main.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.equals("game.py", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/game.py", ignoreCase = true) }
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
        detectedBindings = listOf("pygame.display", "pygame.event", "pygame.joystick"),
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
    val candidates =
      extractTargetPathsFromShell(scriptText)
        .filter { it.endsWith(extension, ignoreCase = true) }
    for (hint in candidates) {
      val exact = allFiles.firstOrNull { it.equals(hint, true) || it.endsWith("/$hint", true) }
      if (exact != null) return exact
      val base = hint.substringAfterLast('/')
      val byFile = allFiles.firstOrNull { it.equals(base, true) || it.endsWith("/$base", true) }
      if (byFile != null) return byFile
    }
    return null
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
