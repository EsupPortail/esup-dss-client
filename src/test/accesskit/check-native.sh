#!/bin/bash
# Compile/package first. This smoke check uses an isolated accessibility bus, without Orca.
set -euo pipefail
cd "$(dirname "$0")/../../.."
export A11Y_JAVA="${A11Y_JAVA:-$PWD/target/a11y-jre/zulu21.50.19-ca-fx-jre21.0.11-linux_x64/bin/java}"
xvfb-run -a dbus-run-session -- bash -eu -c '
    gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
        --method org.freedesktop.DBus.Properties.Set org.a11y.Status IsEnabled "<true>" >/dev/null
    gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
        --method org.freedesktop.DBus.Properties.Set org.a11y.Status ScreenReaderEnabled "<true>" >/dev/null
    exec "$A11Y_JAVA" -Xcheck:jni -cp "target/test-classes:target/classes:$(cat target/a11y-classpath.txt)" \
        org.esupportail.esupdssclient.accessibility.AccessKitNativeSmokeProbe
'
