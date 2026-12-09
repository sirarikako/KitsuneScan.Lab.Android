package com.kitsunescan.lab

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LabWorkspaceRecreationTest {
    @Test
    fun activityRecreationKeepsViewModelAndConfiguration() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var original: LabViewModel? = null
            scenario.onActivity { activity ->
                original = activity.lab
                activity.lab.updateConfig { it.copy(window = "71", maxEdge = 1600, scaleIndex = 2) }
                activity.lab.navigate(2)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertSame(original, activity.lab)
                assertSame(activity.lab, ViewModelProvider(activity)[LabViewModel::class.java])
                assertEquals("71", activity.lab.config.window)
                assertEquals(1600, activity.lab.config.maxEdge)
                assertEquals(2, activity.lab.config.scaleIndex)
                assertEquals(2, activity.lab.page)
            }
        }
    }
}
