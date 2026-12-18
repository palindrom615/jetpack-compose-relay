# Specification 15: Compose Sample App (`:sample-app`)

## Purpose

Demonstrates end-to-end idiomatic usage of `jetpack-compose-relay` in a Compose Multiplatform / Jetpack Compose UI:
- `RelayEnvironmentProvider` at root
- `useLazyLoadQuery` loading a Feed
- `useFragment` unmasking `PostCard_post` in a child Composable (Data Masking)
- `useMutation` with `optimisticResponse` updating like counts immediately on button click
- Verified with Compose UI tests (`runComposeUiTest`)
