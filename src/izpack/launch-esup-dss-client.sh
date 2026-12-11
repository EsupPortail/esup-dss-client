#!/bin/bash

client_dir='%{INSTALL_PATH}'
"$client_dir/java/linux/zulu$jdk.zulu.version-linux_x64/bin/java" \
    --add-exports javafx.graphics/com.sun.javafx.application=ALL-UNNAMED \
    --add-exports javafx.graphics/com.sun.javafx.tk=ALL-UNNAMED \
    -jar "$client_dir/esup-dss-client.jar" "$@" &
