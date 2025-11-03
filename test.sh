#!/usr/bin/env bash

# -----------------------------
# Run script for Integration Tests (property-based)
# -----------------------------

# Default test arguments
DEFAULT_SYMBOL="BNBUSDC"
DEFAULT_TESTNET="true"
DEFAULT_KEY="insert-your-api-key-here"
DEFAULT_PRIVATE_KEY="path/to/your/ed25519_private_key.pem"

# Use passed positional args OR defaults
SYMBOL=${1:-$DEFAULT_SYMBOL}
TESTNET=${2:-$DEFAULT_TESTNET}
KEY=${3:-$DEFAULT_KEY}
PRIVATE_KEY=${4:-$DEFAULT_PRIVATE_KEY}

# Env var fallbacks if positional args (or defaults) are intentionally blank
if [[ -z "$KEY" && -n "$BINANCE_TEST_API_KEY" ]]; then KEY="$BINANCE_TEST_API_KEY"; fi
if [[ -z "$PRIVATE_KEY" && -n "$BINANCE_TEST_PRIVATE_KEY" ]]; then PRIVATE_KEY="$BINANCE_TEST_PRIVATE_KEY"; fi

echo "Running Integration Tests with (Gradle -P props):"
echo "  Symbol:      $SYMBOL"
echo "  Testnet:     $TESTNET"
echo "  API Key:     ${KEY:0:8}...${KEY: -8} (len=${#KEY})"
echo "  PrivateKey:  ${PRIVATE_KEY:0:8}... (exists: $( [ -f "$PRIVATE_KEY" ] && echo yes || echo no ))"

# Fail fast if critical inputs missing
if [[ -z "$KEY" ]]; then echo "ERROR: API key missing. Pass as 3rd arg or export BINANCE_TEST_API_KEY"; exit 1; fi
if [[ -z "$PRIVATE_KEY" ]]; then echo "ERROR: Private key path missing. Pass as 4th arg or export BINANCE_TEST_PRIVATE_KEY"; exit 1; fi

# All remaining args (from 5th onward) forwarded to Gradle (e.g. --info --stacktrace)
EXTRA_ARGS=("${@:5}")

# Invoke Gradle with project properties (picked up in build.gradle.kts bridge logic)
exec ./gradlew \
  test \
  -PenableTests \
  -Psymbol="$SYMBOL" \
  -Ptestnet="$TESTNET" \
  -PapiKey="$KEY" \
  -PprivateKey="$PRIVATE_KEY" \
  "${EXTRA_ARGS[@]}"
