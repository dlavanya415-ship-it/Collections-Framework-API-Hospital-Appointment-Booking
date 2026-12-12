#!/usr/bin/env bash
set -euo pipefail

JAR_PATH="target/hospital-booking-engine.jar"
CONFIG_PATH="config/booking-config.yml"

if [[ "${1:-}" == "--test" ]]; then
  echo "[run.sh] Running full Maven test suite..."
  mvn -B test
  shift || true
fi

if [[ ! -f "$JAR_PATH" ]] || [[ "${1:-}" == "--rebuild" ]]; then
  if [[ "${1:-}" == "--rebuild" ]]; then
    shift || true
  fi
  echo "[run.sh] Packaging executable JAR..."
  mvn -B -q package -DskipTests
fi

echo "[run.sh] Launching Hospital Appointment Booking Engine..."
exec java -jar "$JAR_PATH" --config "$CONFIG_PATH" "$@"
