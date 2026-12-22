package io.github.palindrom615.relay.sample

import kotlinx.coroutines.runBlocking

/**
 * Executable sample entry (parity item 21): runs the imperative demo
 * (preloaded query, fetchQuery, optimistic mutation, local update,
 * connection pagination) against the fake-network sample environment and
 * prints the result. Run from the IDE or `java` on the sample classpath;
 * the Compose UI demos are [SampleApp] / [FeedApp] / [FeedAppPreview].
 */
fun main() {
    runBlocking {
        println(runImperativeDemo(scope = this))
    }
}
