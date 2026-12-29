package com.davidhayesbc.cocktails.android

import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.util.UUID

/** Choose an isolated debug database before Activity creation rather than
 * replacing its Compose content after onStart. That avoids consuming the
 * saved-state registry twice during recreation, and tests real MainActivity. */
internal class CatalogDatabaseFixture : TestRule {
    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            if (description.methodName !in setOf(
                    "bundledCatalogLoadsOfflineAndStaysInstalledAfterActivityRecreation",
                    "combinedStarterCollectionInstallsWithNoticesAndPersistsOffline",
                    "canCreateRecipeOfflineAndFindItAfterActivityRecreation",
                )) { base.evaluate(); return }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext.applicationContext
            check((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            val name = "instrumentation-catalog-${UUID.randomUUID()}.db"
            instrumentation.runOnMainSync {
                check(MainActivity.instrumentationDatabaseName == null)
                MainActivity.instrumentationDatabaseName = name
            }
            try { base.evaluate() } finally {
                instrumentation.runOnMainSync { MainActivity.instrumentationDatabaseName = null }
                check(app.deleteDatabase(name)) { "Could not remove the isolated catalog test database" }
            }
        }
    }
}
