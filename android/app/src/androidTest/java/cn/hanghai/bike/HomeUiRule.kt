package cn.hanghai.bike

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.IdlingPolicies
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.StandardTestDispatcher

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
    createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
}
