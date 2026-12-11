#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${A11Y_JAVA:?Set A11Y_JAVA to the bundled JRE bin/java}"
prototype_classpath="target/test-classes:target/classes:$(cat target/a11y-classpath.txt)"
exec "$A11Y_JAVA" -Desupdssclient.language=fr \
    "-Daccesskit.prototype.library=$PWD/target/accesskit-prototype/libfxaccesskit.so" \
    -cp "$prototype_classpath" org.esupportail.esupdssclient.accesskit.AccessKitAssociationsPrototype "$@"
