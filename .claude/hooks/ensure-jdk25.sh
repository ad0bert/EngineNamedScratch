#!/bin/bash
# SessionStart hook: in cloud sessions make sure JDK 25 is installed and used by Maven.
# Does nothing on your own machine. Cheap when the cloud environment's setup script already installed it.
[ "$CLAUDE_CODE_REMOTE" = "true" ] || exit 0
JDK=/usr/lib/jvm/java-25-openjdk-amd64
if [ ! -x "$JDK/bin/javac" ]; then
  (apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-25-jdk-headless) >/dev/null 2>&1 \
    || { echo "Could not install JDK 25" >&2; exit 0; }
fi
if [ -n "$CLAUDE_ENV_FILE" ]; then
  echo "export JAVA_HOME=$JDK" >> "$CLAUDE_ENV_FILE"
  echo "export PATH=$JDK/bin:\$PATH" >> "$CLAUDE_ENV_FILE"
fi
exit 0
