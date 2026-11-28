package com.synder.cruise.shared.process

import java.io.IOException

/** The portal's git refused to run in a repository that is not the directory's own ([PortalGit.requireOwnRepository]). */
class PortalGitRefused(
    message: String,
) : IOException(message)
