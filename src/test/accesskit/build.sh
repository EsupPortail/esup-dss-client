#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
prototype_dir="$PWD/target/accesskit-prototype"
source_dir="$prototype_dir/accesskit-c-0.24.0"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 21 or later (for JNI headers and javac)}"
mkdir -p "$prototype_dir"
if [[ ! -d "$source_dir" ]]; then
    curl -fL https://github.com/AccessKit/accesskit-c/releases/download/0.24.0/accesskit-c-0.24.0.zip -o "$prototype_dir/accesskit.zip"
    echo '648da01c966ad94aef91d15b3af3ffb1f988c137368608b441e3ca4e949cc186  target/accesskit-prototype/accesskit.zip' | sha256sum -c -
    unzip -q "$prototype_dir/accesskit.zip" -d "$prototype_dir"
fi
# Rust >= 1.87 required. A private toolchain may be selected with CARGO_HOME/RUSTUP_HOME.
"${ACCESSKIT_CARGO:-cargo}" build --release --locked --manifest-path "$source_dir/Cargo.toml"
gcc -shared -fPIC -Wall -Wextra -Werror -pthread \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$source_dir/include" \
    src/test/accesskit/bridge.c -L"$source_dir/target/release" -laccesskit \
    -Wl,-rpath,'$ORIGIN/accesskit-c-0.24.0/target/release' -o "$prototype_dir/libfxaccesskit.so"
mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/a11y-classpath.txt
