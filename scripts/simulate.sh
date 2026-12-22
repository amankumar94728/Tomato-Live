#!/bin/sh
# Example: scripts/simulate.sh --url http://localhost:8080 --orders 200 --riders 100
cd "$(dirname "$0")/.." || exit 1
./mvnw -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=com.tomato.live.simulator.Simulator -Dexec.args="$*"
