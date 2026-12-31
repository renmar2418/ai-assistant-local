package com.pocket.app.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessGlossaryTest {
    @Test
    fun `mobile AI harness overview and glossary entries are complete and plain-language`() {
        assertTrue(
            HarnessGlossary.MOBILE_HARNESS_OVERVIEW.contains("AI harness on mobile", ignoreCase = true)
        )
        assertTrue(HarnessGlossary.entries.size >= 8)
        HarnessGlossary.entries.forEach { entry ->
            assertFalse("Plain title should not be blank", entry.plainTitle.isBlank())
            assertFalse("Technical term should not be blank", entry.technicalTerm.isBlank())
            assertFalse("Summary should not be blank", entry.summary.isBlank())
        }
    }
}
