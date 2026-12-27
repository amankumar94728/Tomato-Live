#!/bin/sh
cd "$(dirname "$0")/.." && exec ./mvnw -q spring-boot:test-run -Dspring-boot.run.main-class=com.tomato.live.LocalApp
