package org.vonlex.trading;

/**
 * Immutable configuration record for trading bot parameters
 */
public record TradingConfig(
    String mode,
    String symbol,
    String scheduledTime,
    Boolean isTestnet,
    String apiKey,
    String privateKeyValue
) {

    /**
     * Builder pattern for creating TradingConfig instances
     */
    public static class Builder {
        private String mode;
        private String symbol;
        private String scheduledTime;
        private Boolean isTestnet;
        private String apiKey;
        private String privateKeyValue;

        public Builder mode(String mode) {
            this.mode = mode;
            return this;
        }

        public Builder symbol(String symbol) {
            this.symbol = symbol;
            return this;
        }

        public Builder scheduledTime(String scheduledTime) {
            this.scheduledTime = scheduledTime;
            return this;
        }

        public Builder isTestnet(Boolean isTestnet) {
            this.isTestnet = isTestnet;
            return this;
        }

        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        public Builder privateKeyValue(String privateKeyValue) {
            this.privateKeyValue = privateKeyValue;
            return this;
        }

        public TradingConfig build() {
            return new TradingConfig(mode, symbol, scheduledTime, isTestnet, apiKey, privateKeyValue);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Create config with defaults applied
     */
    public TradingConfig withDefaults() {
        return new TradingConfig(
            mode != null ? mode : "TEST",
            symbol,
            scheduledTime,
            isTestnet != null ? isTestnet : true,
            apiKey,
            privateKeyValue
        );
    }
}
