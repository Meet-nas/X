package com.x.feature.wechat

/** 合并发送自动勾选策略：仅在可合并状态跨入门槛且尚未勾选时触发一次。 */
internal object MergeAutoCheckPolicy {
    data class State(val belowThreshold: Boolean = true)

    /** 不满足可合并条件时重置门槛状态；未开启开关或已勾选时只更新门槛状态不触发点击。 */
    fun update(
            state: State,
            eligible: Boolean,
            switchOn: Boolean,
            alreadyChecked: Boolean
    ): Pair<State, Boolean> {
        if (!eligible) return State(belowThreshold = true) to false
        val shouldClick = state.belowThreshold && switchOn && !alreadyChecked
        return State(belowThreshold = false) to shouldClick
    }
}
