package cn.hanghai.bike

import android.os.Looper
import androidx.compose.ui.test.IdlingResource
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.IdlingPolicies
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

@OptIn(ExperimentalTestApi::class)
internal fun homeUiRule() = run {
    // The software-only emulator can spend over 26 s loading an offline graph or recreating
    // an Activity. Keep the existing UI assertions and their individual waitUntil deadlines.
    if (InstrumentationRegistry.getArguments().getString("softwareEmulator") == "true") {
        IdlingPolicies.setIdlingResourceTimeout(150, TimeUnit.SECONDS)
        IdlingPolicies.setMasterPolicyTimeout(240, TimeUnit.SECONDS)
    }
    // Queue continuations returning from real I/O workers for the Compose test clock; inline
    // recomposition on one of those workers cannot create a Choreographer without a Looper.
    val scheduler = TestCoroutineScheduler()
    createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher(scheduler)).also { rule ->
        // A semantics scroll can enqueue its coroutine before it requests its first frame.
        // Start ready work on the UI thread before Compose checks for frames and pending layout.
        rule.registerIdlingResource(object : IdlingResource {
            override val isIdleNow: Boolean
                get() {
                    if (Looper.myLooper() == Looper.getMainLooper()) scheduler.runCurrent()
                    return true
                }
        })
    }
}
