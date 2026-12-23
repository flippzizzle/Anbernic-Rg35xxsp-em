package com.example

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppLibraryRepository
import com.example.data.HardwarePreferences
import com.example.viewmodel.EmulatorViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainActivityStartupTest {

  @Test
  fun mainActivityLaunchesCleanlyWithoutCrashing() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        assertNotNull(activity)
      }
    }
  }

  @Test
  fun viewModelInitializesWithDefaultBuiltInApp() {
    val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    val repo = AppLibraryRepository(app)
    repo.clearPendingBoot()
    repo.consumeLastCrashTrace()
    repo.savePreferences(HardwarePreferences(lastActiveAppId = "builtin_hw_tester"))
    val vm = EmulatorViewModel(app)
    assertNotNull(vm.uiState.value.activeApp)
    assertEquals("builtin_hw_tester", vm.uiState.value.activeApp?.id)
    assertTrue(vm.uiState.value.logs.isNotEmpty())
  }

  @Test
  fun crashLoopGuardFallsBackToHardwareTesterAndLogsSavedTrace() {
    val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    val repo = AppLibraryRepository(app)
    val fakeDir = kotlin.io.path.createTempDirectory("crash_guard_app").toFile()
    try {
      val indexFile = java.io.File(app.filesDir, "sp_imported_apps.json")
      val prevIndex = if (indexFile.exists()) indexFile.readText() else null
      try {
        indexFile.writeText(
          """[{"id":"app_bad_boot","name":"Crashy Game","type":"PYTHON_PYGAME","sourceFileName":"crash.zip","localDirPath":"${fakeDir.absolutePath.replace("\\", "\\\\")}","entryFile":"main.py"}]"""
        )
        repo.savePreferences(HardwarePreferences(lastActiveAppId = "app_bad_boot"))
        repo.markAppBooting("app_bad_boot")
        repo.saveLastCrashTrace("IllegalStateException: synthetic crash")

        val vm = EmulatorViewModel(app)
        assertEquals("builtin_hw_tester", vm.uiState.value.activeApp?.id)
        assertEquals(null, repo.getPendingBootAppId())
        assertEquals(null, repo.consumeLastCrashTrace())
        assertTrue(vm.uiState.value.logs.any { it.message.contains("synthetic crash") })
        assertTrue(vm.uiState.value.logs.any { it.message.contains("Safe mode") })
      } finally {
        if (prevIndex != null) indexFile.writeText(prevIndex) else indexFile.delete()
      }
    } finally {
      fakeDir.deleteRecursively()
    }
  }
}
