#!/bin/sh
# Runs everything on this machine without Docker (embedded Postgres and Redis).
cd "$(dirname "$0")/.." && exec ./mvnw -q spring-boot:test-run -Dspring-boot.run.main-class=com.tomato.live.LocalApp
