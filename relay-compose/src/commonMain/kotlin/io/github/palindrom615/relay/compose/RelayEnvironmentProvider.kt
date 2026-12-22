package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment

public val LocalRelayEnvironment: ProvidableCompositionLocal<RelayEnvironment> = staticCompositionLocalOf<RelayEnvironment> {
    error("No RelayEnvironment provided. Wrap your UI in RelayEnvironmentProvider.")
}

@Composable
public fun RelayEnvironmentProvider(
    environment: RelayEnvironment,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalRelayEnvironment provides environment) {
        content()
    }
}

@Composable
public fun useRelayEnvironment(): RelayEnvironment = LocalRelayEnvironment.current
