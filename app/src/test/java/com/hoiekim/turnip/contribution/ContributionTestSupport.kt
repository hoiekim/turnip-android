package com.hoiekim.turnip.contribution

import kotlinx.coroutines.delay
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import java.time.Instant

/** `XCTUnwrap`: the value, failing the test when it is null. */
internal fun <T : Any> unwrap(value: T?, message: String? = null): T {
    assertNotNull(message, value)
    return value!!
}

/** Foundation's `Date(timeIntervalSinceReferenceDate:)`: seconds after 2001-01-01 00:00:00 UTC. */
internal fun referenceDate(seconds: Double): Instant =
    Instant.parse("2001-01-01T00:00:00Z").plusNanos((seconds * 1_000_000_000).toLong())

/** Polls [condition] every 2 ms for up to 5 seconds, failing with [what] if it never holds. */
internal suspend fun eventually(what: String, condition: () -> Boolean) {
    repeat(2500) {
        if (condition()) return
        delay(2)
    }
    fail("never happened: $what")
}

/** What [block] threw, failing the test when it returned instead, as an XCTest `do`/`catch` with `XCTFail`. */
internal suspend fun caught(message: String, block: suspend () -> Unit): Throwable {
    try {
        block()
    } catch (e: Throwable) {
        return e
    }
    fail(message)
    throw AssertionError(message)
}
