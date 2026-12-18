package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import io.relaykotlin.runtime.environment.RelayEnvironment

val LocalRelayEnvironment = staticCompositionLocalOf<RelayEnvironment> {
    error("No RelayEnvironment provided. Wrap your UI in RelayEnvironmentProvider.")
}

@Composable
fun RelayEnvironmentProvider(
    environment: RelayEnvironment,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalRelayEnvironment provides environment) {
        content()
    }
}

@Composable
fun useRelayEnvironment(): RelayEnvironment = LocalRelayEnvironment.current
