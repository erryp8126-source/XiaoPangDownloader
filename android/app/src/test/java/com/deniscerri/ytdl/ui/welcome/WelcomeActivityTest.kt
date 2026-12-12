package com.deniscerri.ytdl.ui.welcome

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeActivityTest {
    @Test
    fun cleanProfileNeedsSetup() {
        assertTrue(WelcomeActivity.isNeeded(preferences()))
    }

    @Test
    fun previousHostWelcomeOrUpdateSetupSkipsTheCombinedFlow() {
        assertFalse(WelcomeActivity.isNeeded(preferences(WelcomeActivity.PREF_COMPLETED)))
        assertFalse(WelcomeActivity.isNeeded(preferences("asked_auto_update_preferences")))
    }

    @Test
    fun previousYunxOnboardingSkipsTheCombinedFlowWithoutAHostMark() {
        assertFalse(WelcomeActivity.isNeeded(preferences(), yunxCompleted = true))
    }

    private fun preferences(vararg enabledKeys: String): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            check(method.name == "getBoolean")
            if (args[0] in enabledKeys) true else args[1]
        } as SharedPreferences
}
