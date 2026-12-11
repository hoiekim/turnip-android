package com.hoiekim.turnip.clipeditor

import org.junit.Assert.assertNotNull

/** XCTest's `XCTUnwrap`: `value`, failing the test with `message` when it is `null`. */
internal fun <T : Any> unwrap(value: T?, message: String = "unexpectedly null"): T {
    assertNotNull(message, value)
    return value!!
}
