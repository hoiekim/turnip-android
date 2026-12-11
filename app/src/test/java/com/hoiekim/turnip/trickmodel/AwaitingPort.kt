package com.hoiekim.turnip.trickmodel

import org.junit.Assume

/**
 * Runs a test body that reaches into another domain's logic which, in the trickmodel worktree, is still a stub
 * (`app/src/stubs`, docs/PORTING.md §7): a stub's `TODO("stub")` skips the test, as an unmet assumption, instead of
 * failing it. Once the parts are merged the stubs are gone, the real ports answer, and the test runs in full.
 */
internal inline fun <T> awaitingPortOf(domains: String, body: () -> T): T = try {
    body()
} catch (e: NotImplementedError) {
    Assume.assumeNoException("needs the $domains port, a stub in this worktree", e)
    throw e
}
