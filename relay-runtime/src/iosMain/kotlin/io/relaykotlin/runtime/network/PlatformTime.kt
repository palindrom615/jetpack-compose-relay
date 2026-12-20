package io.relaykotlin.runtime.network

import platform.Foundation.NSDate

public actual fun currentTimeMillis(): Long =
    (NSDate().timeIntervalSince1970 * 1_000.0).toLong()
