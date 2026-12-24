package com.weathersync.features.activityPlanning.domain

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Group numbers restart in each comparison round. */
data class PlanProgress(val group: Int, val groups: Int)

internal class PlanProgressObserver(val report: suspend (PlanProgress) -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PlanProgressObserver>
}
