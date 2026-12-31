package com.enve.engine.eink

import android.view.View
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface EinkFacade {
    val state: StateFlow<EinkState>
    val quietDisplay: Flow<QuietDisplayPreferences>

    fun requestFullRefresh(view: View)

    fun requestPageTurnRefresh(view: View)

    suspend fun setMode(mode: EinkMode)
    suspend fun setRefreshStrength(strength: Int)
    suspend fun setBoldText(enabled: Boolean)
    suspend fun setQuietHighlightsShown(shown: Boolean)
    suspend fun setQuietIdleScreenEnabled(enabled: Boolean)
    suspend fun setQuietIdleContent(content: QuietIdleContent)
    suspend fun setQuietIdleDelayMinutes(minutes: Int)
    suspend fun setQuietPassage(passage: QuietPassage?)
}
