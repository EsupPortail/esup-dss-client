#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../../.."
: "${JAVA_HOME:?Set JAVA_HOME to the JDK used to build the application}"
case "$(uname -m)" in
    x86_64|aarch64) native_arch="$(uname -m)" ;;
    *) echo 'Unsupported AccessKit build architecture' >&2; exit 1 ;;
esac
native_output="$PWD/target/classes/native/linux-$native_arch"
if [[ "${ACCESSKIT_SKIP:-false}" == true ]]; then
    rm -f "$native_output/libesupaccesskit.so"
    exit 0
fi
source_dir="$PWD/target/accesskit/accesskit-c-0.24.0"
if [[ -n "${ACCESSKIT_SOURCE_DIR:-}" ]]; then source_dir="$ACCESSKIT_SOURCE_DIR"; fi
# IntelliJ started from the desktop may not inherit rustup's PATH entry.
if [[ -z "${ACCESSKIT_CARGO:-}" ]] && ! command -v cargo >/dev/null && [[ -x "$HOME/.cargo/bin/cargo" ]]; then
    export PATH="$HOME/.cargo/bin:$PATH"
fi
cargo_bin="${ACCESSKIT_CARGO:-cargo}"
if ! command -v "$cargo_bin" >/dev/null; then
    echo 'AccessKit Linux build requires Rust/Cargo >= 1.87. Set ACCESSKIT_CARGO, or use -Daccesskit.skip=true for a build without Orca support.' >&2
    exit 1
fi
if [[ ! -d "$source_dir" ]]; then
    mkdir -p target/accesskit
    curl -fL https://github.com/AccessKit/accesskit-c/releases/download/0.24.0/accesskit-c-0.24.0.zip -o target/accesskit/accesskit.zip
    echo '648da01c966ad94aef91d15b3af3ffb1f988c137368608b441e3ca4e949cc186  target/accesskit/accesskit.zip' | sha256sum -c -
    unzip -q target/accesskit/accesskit.zip -d target/accesskit
fi
"$cargo_bin" build --release --locked --manifest-path "$source_dir/Cargo.toml"
mkdir -p "$native_output"
gcc -O2 -shared -fPIC -Wall -Wextra -Werror -pthread \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$source_dir/include" \
    src/main/native/accesskit/bridge.c "$source_dir/target/release/libaccesskit.a" \
    -Wl,--exclude-libs,ALL -ldl -lm -o "$native_output/libesupaccesskit.so"
strip --strip-unneeded "$native_output/libesupaccesskit.so"
cp "$source_dir/LICENSE-APACHE" "$source_dir/LICENSE-MIT" "$source_dir/LICENSE.chromium" "$native_output/"
