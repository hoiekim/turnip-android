package com.hoiekim.turnip.pose

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Skips, rather than fails, a test that reaches a stub another part of the port has not delivered yet (a
 * `TODO("stub")` body under `app/src/stubs`): the test is ported in full and runs for real once the parts are merged
 * and the stubs deleted. Any other failure, `TODO()`s outside the stubs included, still fails the test.
 */
class PendingStubRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } catch (error: NotImplementedError) {
                if (error.message?.contains("stub") != true) throw error
                throw AssumptionViolatedException("Waits for a stubbed dependency: ${error.message}", error)
            }
        }
    }
}
