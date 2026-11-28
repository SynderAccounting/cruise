package com.synder.cruise.delivery.service

class StartAlreadyBeingPrepared(
    issueKey: String,
) : StartRefusedForNow("A start is already being prepared for $issueKey.")
