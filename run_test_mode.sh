#!/usr/bin/env bash

# -----------------------------
# Run script for TradingBot
# -----------------------------

# Fat JAR location (adjust if different)
JAR_FILE="./build/libs/trading-bot.jar"

# Default JVM options (from your Gradle config + extras)
JVM_OPTS=(
  "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED"
  "--add-opens=java.base/java.nio=ALL-UNNAMED"
  "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"
  "--add-opens=java.base/java.lang=ALL-UNNAMED"
  "--add-opens=java.base/java.util=ALL-UNNAMED"
  "--add-opens=java.base/java.io=ALL-UNNAMED"
  "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED"
  "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED"
  "--enable-native-access=ALL-UNNAMED"
  "-Djava.security.egd=file:/dev/./urandom"
  "-XX:+AlwaysPreTouch"
  "-Xverify:none"
)

# Default arguments
DEFAULT_MODE="PARALLEL"
#DEFAULT_MODE="TEST"
DEFAULT_SYMBOL="ETHUSDC"

# Date in format "YYYY-MM-DD HH:MM" + 1 minute
# Handle both macOS (BSD date) and Linux (GNU date)
if [[ "$OSTYPE" == "darwin"* ]]; then
    # macOS
    DEFAULT_DATE=$(TZ="Europe/Prague" date -v+1M "+%Y-%m-%d %H:%M")
else
    # Linux
    DEFAULT_DATE=$(TZ="Europe/Prague" date -d "+1 min" "+%Y-%m-%d %H:%M")
fi

DEFAULT_TESTNET="true"
DEFAULT_KEY="insert-your-testnet-api-key-here"
DEFAULT_PRIVATE_KEY="path/to/your/testnet/private_key.pem"

# Use passed arguments if any, otherwise defaults
MODE=${1:-$DEFAULT_MODE}
SYMBOL=${2:-$DEFAULT_SYMBOL}
DATE=${3:-$DEFAULT_DATE}
TESTNET=${4:-$DEFAULT_TESTNET}
KEY=${5:-$DEFAULT_KEY}
PRIVATE_KEY=${6:-$DEFAULT_PRIVATE_KEY}

echo "Running TradingBot with:"
echo "  Mode:       $MODE"
echo "  Symbol:     $SYMBOL"
echo "  Date:       $DATE"
echo "  Testnet:    $TESTNET"
echo "  Key:        ${KEY:0:8}...${KEY: -8}"
echo "  PrivateKey: ${PRIVATE_KEY:0:8}...${PRIVATE_KEY: -8}"
echo "  JVM opts:   ${JVM_OPTS[*]}"

java "${JVM_OPTS[@]}" -jar "$JAR_FILE" \
  mode="$MODE" \
  symbol="$SYMBOL" \
  date="$DATE" \
  testnet="$TESTNET" \
  key="$KEY" \
  privateKey="$PRIVATE_KEY" \
  "${@:7}"
