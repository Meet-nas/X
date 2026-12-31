package com.x.ui

import com.x.diagnostics.AdaptationIssue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptationDialogActionTest {
    @Test fun parsingAndFinishingSuppressResultActions() {
        for (restart in listOf(false, true)) {
            for (attention in listOf(false, true)) {
                assertEquals(AdaptationDialogAction.BACKGROUND,
                        adaptationDialogAction(true, false, restart, attention))
                assertEquals(AdaptationDialogAction.FINISHING,
                        adaptationDialogAction(true, true, restart, attention))
            }
        }
    }

    @Test fun restartTakesPriorityOverAttention() {
        for (finishing in listOf(false, true)) {
            for (attention in listOf(false, true)) {
                assertEquals(AdaptationDialogAction.RESTART,
                        adaptationDialogAction(false, finishing, true, attention))
            }
        }
    }

    @Test fun incompleteChecksOfferDiagnosticsWithoutAffectedFeatures() {
        for (id in listOf("initialization", "environment_0")) {
            val issues = listOf(AdaptationIssue(id, "适配未完成", "查询失败"))
            assertTrue(adaptationCheckIncomplete(issues))
            assertEquals(AdaptationDialogAction.DIAGNOSTICS,
                    adaptationDialogAction(false, true, false, adaptationCheckIncomplete(issues)))
            assertFalse(adaptationCheckIncomplete(issues.map { it.copy(expected = true) }))
        }
    }

    @Test fun optionalMissesDoNotBecomeIncompleteChecks() {
        assertFalse(adaptationCheckIncomplete(listOf(
                AdaptationIssue("optional", "可选能力缺失", "未命中", expected = true))))
        assertFalse(adaptationCheckIncomplete(emptyList()))
    }

    @Test fun onlyAttentionWithoutRestartOffersDiagnostics() {
        assertEquals(AdaptationDialogAction.DIAGNOSTICS,
                adaptationDialogAction(false, true, false, true))
        assertEquals(AdaptationDialogAction.DONE,
                adaptationDialogAction(false, true, false, false))
    }
}
