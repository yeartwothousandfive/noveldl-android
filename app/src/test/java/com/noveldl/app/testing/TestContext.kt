package com.noveldl.app.testing

import android.content.Context
import android.content.ContextWrapper
import java.io.File

/**
 * Minimal JVM-safe [Context] backed by an isolated [filesDirOverride] for unit tests that
 * instantiate Android components like [com.noveldl.app.core.logging.AppLogger] without Robolectric.
 */
class TestContext(
    private val filesDirOverride: File,
    private val packageNameOverride: String = "com.noveldl.app.test",
) : ContextWrapper(null) {
    override fun getFilesDir(): File = filesDirOverride

    override fun getPackageName(): String = packageNameOverride

    override fun getApplicationContext(): Context = this
}
