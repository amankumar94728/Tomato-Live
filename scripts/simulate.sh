#!/bin/sh
cd "$(dirname "$0")/.." || exit 1
./mvnw -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=com.tomato.live.simulator.Simulator -Dexec.args="$*"
