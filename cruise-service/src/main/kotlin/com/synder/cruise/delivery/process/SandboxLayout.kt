package com.synder.cruise.delivery.process

import java.io.File

/**
 * Everything one sandboxed run sees besides an empty root, turned into bwrap's mounts by [SessionSandbox.arguments].
 * Paths are absolute and each is mounted at its own path, so a path named in a prompt or log means the same inside.
 */
data class SandboxLayout(
    val system: List<SystemPath>,
    /** Tools that live elsewhere, read-only: the JDK, npm's global prefix, the agent CLIs ([SandboxSelfCheck]). */
    val tools: List<File>,
    val reposBase: File,
    /** The open project's directory: the base for the root project, `{base}/.projects/{storage key}` otherwise. */
    val projectRoot: File,
    /** Whether this is the root project, whose directory is the base with every other project's masked. */
    val rootProject: Boolean,
    val temp: File,
    /**
     * What a project's `.claude-cli` links to, read-only: the server's Claude skills, agents and commands, and the collections
     * of its organization's library of skills its phases use (for the root project the server's seed files instead).
     */
    val shared: List<File> = emptyList(),
    /**
     * For a project's run, the revision of each collection of its organization's library its phases use, read-only at the
     * collection's link: the revision the run resolved when it opened, whatever the link points at later.
     */
    val skills: List<ReadOnlyMount> = emptyList(),
    val workDir: File,
    /** Directories it reads besides its working one, each inside the project's directory. */
    val readDirs: List<File> = emptyList(),
    /** Where the portal makes a directory for a run that works in no repository. */
    val scratch: List<File> = listOf(File(System.getProperty("java.io.tmpdir"))),
    val writable: List<File> = emptyList(),
    /** Whether to forbid a user namespace of its own (`--disable-userns`, bubblewrap 0.8+). */
    val noNestedUserns: Boolean = false,
    /**
     * Whether the project's directory is shown read-only, so the kernel refuses every write there whatever the CLI is
     * allowed to do; only [keptWritable] and the run's `/tmp` are writable. For a chat turn on an engine whose CLI has
     * no read-only mode of its own.
     */
    val readOnlyProject: Boolean = false,
    /** With [readOnlyProject], directories still writable at their own paths over it (the CLI's files under HOME, the temp directory); each exists already. */
    val keptWritable: List<File> = emptyList(),
)
