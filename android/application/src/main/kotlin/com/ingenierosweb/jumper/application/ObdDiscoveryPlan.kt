package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.ObdProtocol

/** Rotate after an interrupted probe so a bounded retry reaches the remaining buses. */
object ObdDiscoveryPlan {
    fun candidates(preferred: ObdProtocol? = null, startAfter: ObdProtocol? = null): List<ObdProtocol> {
        val order = (listOfNotNull(preferred?.takeIf { it != ObdProtocol.AUTO }) +
            listOf(ObdProtocol.AUTO, ObdProtocol.CAN11_500, ObdProtocol.CAN29_500,
                ObdProtocol.CAN11_250, ObdProtocol.CAN29_250, ObdProtocol.ISO9141,
                ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW)).distinct()
        val next = startAfter?.let(order::indexOf)?.takeIf { it >= 0 }?.plus(1) ?: return order
        return order.drop(next) + order.take(next)
    }
}
