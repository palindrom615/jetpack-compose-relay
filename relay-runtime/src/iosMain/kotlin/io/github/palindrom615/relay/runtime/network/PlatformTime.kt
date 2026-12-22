package io.github.palindrom615.relay.runtime.network

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

public actual fun currentTimeMillis(): Long =
    (NSDate().timeIntervalSince1970 * 1_000.0).toLong()
