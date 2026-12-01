FROM amazoncorretto:25-alpine AS build

WORKDIR /app
COPY gradle/ gradle/
COPY gradlew .
COPY build.gradle settings.gradle gradle.properties ./

RUN chmod +x gradlew && ./gradlew dependencies --no-daemon || true

COPY . .
RUN ./gradlew bootJar --no-daemon

FROM amazoncorretto:25-alpine

# fontconfig + ttf-dejavu are required for Apache POI autoSizeColumn (AWT font metrics).
# Without them, XLSX export endpoints return 500 on Alpine.
# github-cli belongs in the IMAGE: every phase, bug-fix and rework prompt tells the agent to use
# `gh pr create` / `gh pr checks` / `gh api`, so the whole pipeline depends on it. It used to be
# installed by hand into the container's HOME — which is the bind-mounted repos volume, so a volume
# wipe silently broke PR creation everywhere, and a `gh auth login` done there left a stored
# credential competing with the per-task GH_TOKEN the portal exports (see TaskGitHubIdentityService).
# The Claude CLI floats: the build that deploys passes the newest version on npm. It has to come in as a build arg — with a
# fixed line the build cache keeps this layer, and with it the first CLI it installed, for good; a new release changes the
# arg and rebuilds the layer. The portal builds every session from the CLI's flags, so the check below fails the build —
# the running image stays — when the new version no longer takes a flag the portal passes. Codex and Gemini are installed
# at their newest release with it, and the same check holds for the flags of theirs the portal passes.
# bubblewrap is the session sandbox (delivery.session-sandbox): bwrap runs every agent CLI in namespaces of its own
# when the setting is on. It ships off; the container also needs the security options the sandbox's spike found before it
# can run (docker/session-sandbox.md), and the portal logs at its start whether it can.
ARG CLAUDE_CODE_VERSION=latest
RUN apk add --no-cache curl git bash coreutils ripgrep libgcc libstdc++ nodejs npm github-cli fontconfig ttf-dejavu bubblewrap \
 && npm install -g @anthropic-ai/claude-code@${CLAUDE_CODE_VERSION} @openai/codex @google/gemini-cli
# Claude Code bundles a glibc-built ripgrep that fails on musl/Alpine — use the system one.
ENV USE_BUILTIN_RIPGREP=0
# Claude Code's Bash tool needs a real bash + reads $SHELL; Alpine ships only busybox sh/ash, so the
# agent can't run shell commands (git/gh/build) without these. Install bash (above) and point $SHELL at it.
ENV SHELL=/bin/bash
COPY scripts/check-agent-cli-flags.sh /tmp/check-agent-cli-flags.sh
RUN sh /tmp/check-agent-cli-flags.sh && rm /tmp/check-agent-cli-flags.sh

WORKDIR /app
# Does the session sandbox hold in this container? docker exec cruise-service sh /app/check-session-sandbox.sh
COPY scripts/check-session-sandbox.sh /app/check-session-sandbox.sh
COPY --from=build /app/build/libs/*.jar app.jar

EXPOSE 8080

# The portal shares its memory cgroup with every build its agents run (gradle, npm), so its own heap
# has to be a fixed number rather than a share of the limit: with no -Xmx the JVM takes 25% of
# whatever the container is given, so raising the container's memory to make room for a build would
# silently hand a quarter of the increase to the portal instead. Overridable from compose for a
# bigger box — the rule is portal + agent CLIs + gradle daemon + one forked JVM at its limit
# (delivery.agent-gradle-fork-max-heap) + margin <= the container limit.
# Out of heap, the JVM exits and the container restarts, rather than serving on with some of its threads dead.
ENV JAVA_OPTS="-Xmx768m -XX:MaxMetaspaceSize=384m -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
