package dev.javiyt.blockgridrivals.app.harness

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * T25 (implementation point 3): a best-effort screenshot of the device
 * screen when a journey fails, so the failure has a visual artifact
 * next to the HTML/XML reports of the instrumented run.
 *
 * Mechanism: the [android.app.UiAutomation] of the instrumentation
 * captures the screen ([Bitmap]) and the rule writes it as a PNG under
 * the app-specific external directory
 * (`/sdcard/Android/data/<applicationId>/files/t25-screenshots/`),
 * which needs no runtime permission. The CI workflow
 * (`.github/workflows/android-instrumented.yml`) pulls that directory
 * into the uploaded artifacts; locally, `adb pull` retrieves it.
 *
 * The rule is strictly best-effort: every failure of the capture (no
 * external storage, screen off, UiAutomation busy) is swallowed so a
 * broken screenshot can never mask the real test failure — the
 * HTML/XML reports remain the primary failure artifacts (plan section
 * 7). Test-only: this file lives under `app/src/androidTest` and is
 * never packaged in the app (T25 AC-3).
 */
class ScreenshotOnFailureRule : TestRule {

    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } catch (failure: Throwable) {
                    // Never let a capture problem replace the failure.
                    runCatching { captureScreenshot(description) }
                    throw failure
                }
            }
        }

    private fun captureScreenshot(description: Description) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        val filesDir = instrumentation.targetContext.getExternalFilesDir(null) ?: return
        val shotsDir = File(filesDir, SCREENSHOT_DIR).apply { mkdirs() }
        val file = File(shotsDir, "${sanitizedName(description)}.png")
        FileOutputStream(file).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    /** `Class.method` reduced to file-system-safe characters. */
    private fun sanitizedName(description: Description): String {
        val raw = "${description.className}.${description.methodName}"
        return raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private companion object {
        /** Sub-directory of the app external files pulled by the CI job. */
        const val SCREENSHOT_DIR = "t25-screenshots"
    }
}