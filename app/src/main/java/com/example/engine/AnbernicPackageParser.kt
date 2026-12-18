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
 * Parses and safely installs user-selected Anbernic app files (.zip, .html, .ch8, .sh, .lua, .py, .json)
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
          classifyDirectoryPackage(appId, fileName, appDir)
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
            description = "HTML5 / Canvas app loaded at 640x480 with RG35XXSP input bridge.",
            detectedBindings = listOf("KeyboardEvent", "Gamepad API", "window.RG35XXSP"),
            packageFiles = listOf("index.html"),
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
          val scriptText = runCatching { dest.readText() }.getOrDefault("")
          buildAnbernicPackageEntry(
            appId = appId,
            sourceFileName = fileName,
            appDir = appDir,
            scriptFile = fileName,
            scriptText = scriptText,
            files = listOf(fileName),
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
        if (fileCount > 500) error("Archive exceeds 500-file limit.")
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
  ): AnbernicAppEntry {
    val allFiles =
      appDir
        .walkTopDown()
        .filter { it.isFile }
        .map { it.relativeTo(appDir).path.replace('\\', '/') }
        .sorted()
        .toList()

    val htmlFile =
      allFiles.firstOrNull { it.equals("index.html", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith("/index.html", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".html", ignoreCase = true) }

    val ch8File = allFiles.firstOrNull {
      it.endsWith(".ch8", ignoreCase = true) || it.endsWith(".sc8", ignoreCase = true)
    }

    val shFile =
      allFiles.firstOrNull { it.endsWith("launch.sh", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".sh", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".lua", ignoreCase = true) }
        ?: allFiles.firstOrNull { it.endsWith(".py", ignoreCase = true) }

    val manifestFile =
      allFiles.firstOrNull {
        it.equals("anbernic.json", ignoreCase = true) ||
          it.equals("port.json", ignoreCase = true) ||
          it.equals("config.json", ignoreCase = true)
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
        launchScript = shFile?.let { runCatching { File(appDir, it).readText() }.getOrDefault("") }
          ?: "",
        description =
          parsedDesc ?: "Extracted HTML5/Canvas bundle (${allFiles.size} files) at 640x480.",
        detectedBindings = listOf("KeyboardEvent", "Gamepad API", "window.RG35XXSP"),
        packageFiles = allFiles.take(40),
        importedAtMillis = System.currentTimeMillis(),
      )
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
        packageFiles = allFiles.take(40),
        importedAtMillis = System.currentTimeMillis(),
      )
    }

    val scriptText =
      shFile?.let { runCatching { File(appDir, it).readText() }.getOrDefault("") } ?: ""

    return buildAnbernicPackageEntry(
      appId = appId,
      sourceFileName = sourceFileName,
      appDir = appDir,
      scriptFile = shFile ?: allFiles.firstOrNull().orEmpty(),
      scriptText = scriptText,
      files = allFiles.take(40),
      overrideName = parsedName,
      overrideDesc = parsedDesc,
      overrideAuthor = parsedAuthor,
      overrideVersion = parsedVersion,
    )
  }

  private fun buildAnbernicPackageEntry(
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
  ): AnbernicAppEntry {
    val bindings = mutableListOf<String>()
    if (scriptText.contains("gptokeyb", ignoreCase = true)) bindings += "gptokeyb"
    if (scriptText.contains("SDL", ignoreCase = true)) bindings += "SDL2"
    if (scriptText.contains("pygame", ignoreCase = true)) bindings += "PyGame"
    if (scriptText.contains("love", ignoreCase = true) || sourceFileName.endsWith(".love", true)) {
      bindings += "LOVE2D"
    }
    if (scriptText.contains("640") || scriptText.contains("480")) bindings += "640x480"
    if (bindings.isEmpty()) bindings += "Anbernic CFW Script"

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
          ?: "Anbernic OS package inspector & interactive RG35XXSP button/SDL test harness.",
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
