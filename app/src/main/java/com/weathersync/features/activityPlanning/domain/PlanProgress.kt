package com.weathersync.features.activityPlanning.domain

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Position in a single comparison round, not an estimate of remaining time. */
data class PlanProgress(val group: Int, val groups: Int)

/** Scoped to the request so concurrent screens cannot receive each other's progress. */
internal class PlanProgressObserver(val report: suspend (PlanProgress) -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PlanProgressObserver>
}
