package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag

/**
 * What a check does when a person lets Cruise go on past the flag it raised ([NeedsHumanDecisionsService.continueWithCruise]) —
 * the pull request growth guard takes the files the pull request has now as its new baseline, say. Every bean of the type
 * hears every settled flag and acts on its own reason only.
 */
fun interface NeedsHumanContinuation {
    fun onContinue(
        task: DeliveryTask,
        flag: NeedsHumanFlag,
    )
}
