package com.x.ui

import com.x.diagnostics.AdaptationIssue

internal fun adaptationCheckIncomplete(issues: List<AdaptationIssue>): Boolean = issues.any {
    !it.expected && (it.id == "initialization" || it.id.startsWith("environment_"))
}

/** 适配弹窗的当前动作。 */
internal enum class AdaptationDialogAction { BACKGROUND, FINISHING, RESTART, DIAGNOSTICS, DONE }

internal fun adaptationDialogAction(
        parsing: Boolean,
        finishing: Boolean,
        needsRestart: Boolean,
        requiresAttention: Boolean
): AdaptationDialogAction = when {
    parsing && finishing -> AdaptationDialogAction.FINISHING
    parsing -> AdaptationDialogAction.BACKGROUND
    needsRestart -> AdaptationDialogAction.RESTART
    requiresAttention -> AdaptationDialogAction.DIAGNOSTICS
    else -> AdaptationDialogAction.DONE
}
