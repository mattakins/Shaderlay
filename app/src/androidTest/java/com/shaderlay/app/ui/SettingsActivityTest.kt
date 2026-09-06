package com.shaderlay.app.ui

import androidx.preference.ListPreference
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shaderlay.app.R
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsActivityTest {

    @Test
    fun opensWithAutomaticListPreferenceSummaries() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.supportFragmentManager.executePendingTransactions()
                val fragment = activity.supportFragmentManager
                    .findFragmentById(R.id.settings_container)
                    as SettingsActivity.SettingsFragment

                val performancePreference = fragment.findPreference<ListPreference>(
                    SettingsActivity.SettingsFragment.KEY_PERFORMANCE_MODE
                )
                val fpsPreference = fragment.findPreference<ListPreference>(
                    SettingsActivity.SettingsFragment.KEY_FPS_LIMIT
                )

                assertNotNull(performancePreference?.summaryProvider)
                assertNotNull(fpsPreference?.summaryProvider)
            }
        }
    }
}
