package com.example.data

import android.content.Context
import android.net.Uri
import com.example.engine.AnbernicPackageParser
import com.example.engine.BuiltInApps
import com.example.model.AnbernicAppEntry
import com.example.model.AnbernicAppType
import com.example.model.DisplayFilter
import com.example.model.ShellColorway
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

data class HardwarePreferences(
  val shellColorway: ShellColorway = ShellColorway.SILVER,
  val displayFilter: DisplayFilter = DisplayFilter.CRISP_IPS,
  val integerScaling: Boolean = true,
  val hapticsEnabled: Boolean = true,
  val soundEnabled: Boolean = true,
  val showFpsHud: Boolean = true,
  val lastActiveAppId: String = "builtin_hw_tester",
)

class AppLibraryRepository(private val context: Context) {

  private val prefs = context.getSharedPreferences("sp_app_lab_prefs", Context.MODE_PRIVATE)
  private val indexFile = File(context.filesDir, "sp_imported_apps.json")

  fun loadPreferences(): HardwarePreferences {
    val colorwayName = prefs.getString("colorway", ShellColorway.SILVER.name)
    val filterName = prefs.getString("filter", DisplayFilter.CRISP_IPS.name)
    return HardwarePreferences(
      shellColorway =
        runCatching { ShellColorway.valueOf(colorwayName ?: "") }
          .getOrDefault(ShellColorway.SILVER),
      displayFilter =
        runCatching { DisplayFilter.valueOf(filterName ?: "") }
          .getOrDefault(DisplayFilter.CRISP_IPS),
      integerScaling = prefs.getBoolean("integer_scaling", true),
      hapticsEnabled = prefs.getBoolean("haptics", true),
      soundEnabled = prefs.getBoolean("sound", true),
      showFpsHud = prefs.getBoolean("fps_hud", true),
      lastActiveAppId = prefs.getString("last_app_id", "builtin_hw_tester") ?: "builtin_hw_tester",
    )
  }

  fun savePreferences(update: HardwarePreferences) {
    prefs
      .edit()
      .putString("colorway", update.shellColorway.name)
      .putString("filter", update.displayFilter.name)
      .putBoolean("integer_scaling", update.integerScaling)
      .putBoolean("haptics", update.hapticsEnabled)
      .putBoolean("sound", update.soundEnabled)
      .putBoolean("fps_hud", update.showFpsHud)
      .putString("last_app_id", update.lastActiveAppId)
      .apply()
  }

  /**
   * Synchronously records the app currently booting so a native/process crash before stabilization
   * triggers automatic safe-mode fallback on the next cold start.
   */
  fun markAppBooting(appId: String) {
    prefs.edit().putString(KEY_PENDING_BOOT_APP_ID, appId).commit()
  }

  fun getPendingBootAppId(): String? = prefs.getString(KEY_PENDING_BOOT_APP_ID, null)

  fun clearPendingBoot() {
    prefs.edit().remove(KEY_PENDING_BOOT_APP_ID).commit()
  }

  fun saveLastCrashTrace(trace: String) {
    prefs.edit().putString(KEY_LAST_CRASH_TRACE, trace.take(4000)).commit()
  }

  fun consumeLastCrashTrace(): String? {
    val trace = prefs.getString(KEY_LAST_CRASH_TRACE, null)
    if (trace != null) {
      prefs.edit().remove(KEY_LAST_CRASH_TRACE).commit()
    }
    return trace
  }

  companion object {
    private const val KEY_PENDING_BOOT_APP_ID = "pending_boot_app_id"
    private const val KEY_LAST_CRASH_TRACE = "last_crash_trace"
  }

  fun loadAllApps(): List<AnbernicAppEntry> {
    val imported = loadImportedApps()
    return imported + BuiltInApps.entries
  }

  fun importApp(uri: Uri): Result<AnbernicAppEntry> {
    val result = AnbernicPackageParser.importFromUri(context, uri)
    result.onSuccess { entry ->
      val current = loadImportedApps().toMutableList()
      relinkOrReplaceEntries(current, listOf(entry))
      saveImportedApps(current)
    }
    return result
  }

  fun importDirectory(treeUri: Uri): Result<List<AnbernicAppEntry>> {
    val result = AnbernicPackageParser.importFromDirectoryUri(context, treeUri)
    result.onSuccess { entries ->
      val current = loadImportedApps().toMutableList()
      relinkOrReplaceEntries(current, entries)
      saveImportedApps(current)
    }
    return result
  }

  private fun relinkOrReplaceEntries(
    current: MutableList<AnbernicAppEntry>,
    newEntries: List<AnbernicAppEntry>,
  ) {
    val newIds = newEntries.map { it.id }.toSet()
    current.removeAll { it.id in newIds }
    // If any previously imported standalone .sh now resolves against newly installed SD/zip files, upgrade it
    val upgraded = current.map { existing ->
      AnbernicPackageParser.tryResolveShellLauncher(context, existing) ?: existing
    }
    current.clear()
    current.addAll(newEntries)
    current.addAll(upgraded)
  }

  fun deleteImportedApp(appId: String): List<AnbernicAppEntry> {
    val current = loadImportedApps().toMutableList()
    val target = current.firstOrNull { it.id == appId }
    if (target != null && target.localDirPath.isNotBlank()) {
      val dir = File(target.localDirPath)
      val virtualSdRoot = AnbernicPackageParser.getVirtualSdAppsDir(context)
      if (dir.canonicalPath != virtualSdRoot.canonicalPath) {
        runCatching { dir.deleteRecursively() }
      }
    }
    current.removeAll { it.id == appId }
    saveImportedApps(current)
    return current + BuiltInApps.entries
  }

  private fun loadImportedApps(): List<AnbernicAppEntry> {
    if (!indexFile.exists()) return emptyList()
    return runCatching {
      val arr = JSONArray(indexFile.readText())
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.getJSONObject(i)
          val type =
            runCatching { AnbernicAppType.valueOf(obj.getString("type")) }
              .getOrDefault(AnbernicAppType.ANBERNIC_PACKAGE)
          val dirPath = obj.optString("localDirPath")
          if (dirPath.isNotBlank() && !File(dirPath).exists()) continue
          add(
            AnbernicAppEntry(
              id = obj.getString("id"),
              name = obj.getString("name"),
              version = obj.optString("version", "1.0"),
              author = obj.optString("author", "Developer"),
              type = type,
              sourceFileName = obj.optString("sourceFileName", "app"),
              localDirPath = dirPath,
              entryFile = obj.optString("entryFile", "index.html"),
              launchScript = obj.optString("launchScript", ""),
              description = obj.optString("description", ""),
              detectedBindings = jsonArrayToList(obj.optJSONArray("detectedBindings")),
              packageFiles = jsonArrayToList(obj.optJSONArray("packageFiles")),
              isBuiltIn = false,
              importedAtMillis = obj.optLong("importedAtMillis", 0L),
            )
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun saveImportedApps(apps: List<AnbernicAppEntry>) {
    val arr = JSONArray()
    apps.forEach { app ->
      val obj =
        JSONObject()
          .put("id", app.id)
          .put("name", app.name)
          .put("version", app.version)
          .put("author", app.author)
          .put("type", app.type.name)
          .put("sourceFileName", app.sourceFileName)
          .put("localDirPath", app.localDirPath)
          .put("entryFile", app.entryFile)
          .put("launchScript", app.launchScript)
          .put("description", app.description)
          .put("detectedBindings", JSONArray(app.detectedBindings))
          .put("packageFiles", JSONArray(app.packageFiles))
          .put("importedAtMillis", app.importedAtMillis)
      arr.put(obj)
    }
    indexFile.writeText(arr.toString())
  }

  private fun jsonArrayToList(arr: JSONArray?): List<String> {
    if (arr == null) return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        add(arr.optString(i))
      }
    }
  }
}
