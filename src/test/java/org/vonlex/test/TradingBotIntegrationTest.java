package org.vonlex.test;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.trading.BinanceRestTrader;
import org.vonlex.trading.NewListingTrader;

import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for trading bot functionality
 * Tests BUY/SELL sequence on TESTNET environment
 */
public class TradingBotIntegrationTest {

    private static final Logger logger = LoggerFactory.getLogger(TradingBotIntegrationTest.class);
    private static final double DEFAULT_TRADE_AMOUNT = 6.0;

    private String testSymbol;
    private String testnetApiKey;
    private String privateKeyPath;
    private NewListingTrader trader;
    private double configuredTradeAmount;

    @BeforeEach
    void setUp(TestInfo testInfo) {
        logger.info("Setting up test: {}", testInfo.getDisplayName());

        // Get configuration from system properties (set via command line args)
        testSymbol = System.getProperty("test.symbol", "BTCUSDT");
        testnetApiKey = System.getProperty("test.apiKey", System.getProperty("key"));
        privateKeyPath = System.getProperty("test.privateKey", System.getProperty("privateKey"));

        // Debug logging of raw values
        logger.info("Debug sysprop test.symbol='{}'", System.getProperty("test.symbol"));
        logger.info("Debug sysprop test.apiKey length={} null? {}",
            testnetApiKey == null ? 0 : testnetApiKey.length(), testnetApiKey == null);
        logger.info("Debug sysprop test.privateKey='{}' exists? {}",
            privateKeyPath, (privateKeyPath != null && Files.exists(Paths.get(privateKeyPath))));

        if (testnetApiKey == null || testnetApiKey.isBlank()) {
            fail("API key not provided or blank. Pass -Dtest.apiKey=<your_key> (before 'test' task) or update test.sh");
        }

        if (privateKeyPath == null || privateKeyPath.isBlank()) {
            fail("Private key path not provided or blank. Pass -Dtest.privateKey=<path> before 'test' task.");
        }

        // Verify private key exists
        if (!Files.exists(Paths.get(privateKeyPath))) {
            fail("Private key not found at: " + privateKeyPath);
        }

        // Configure trade amount
        String tradeAmtProp = System.getProperty("test.tradeAmount", "6.0");
        try {
            configuredTradeAmount = Double.parseDouble(tradeAmtProp);
        } catch (NumberFormatException nfe) {
            configuredTradeAmount = DEFAULT_TRADE_AMOUNT;
            logger.warn("Invalid test.tradeAmount '{}', falling back to {}", tradeAmtProp, configuredTradeAmount);
        }
        logger.info("Using configured test trade amount: ${}", configuredTradeAmount);

        // Initialize trader for testnet
        trader = new NewListingTrader(
            testnetApiKey,
            configuredTradeAmount,
            true, // useTestnet = true
            privateKeyPath
        );

        logger.info("Test trader initialized with API key first8='{}' totalLength={}",
            testnetApiKey.substring(0, Math.min(8, testnetApiKey.length())), testnetApiKey.length());
    }

    @Test
    void testBuyOrderExecution() {
        logger.info("=== Test 1a: BUY Order Execution ===");

        try {
            NewListingTrader.TradingResult result = new NewListingTrader.TradingResult(testSymbol, System.nanoTime());

            BinanceRestTrader.OrderResponse buyOrder = trader.executeBuyOrder(testSymbol, result);

            assertNotNull(buyOrder, "Buy order response should not be null");
            assertNotNull(buyOrder.getExecutedQty(), "Executed quantity should not be null");
            assertNotNull(buyOrder.getCummulativeQuoteQty(), "Cumulative quote quantity should not be null");

            double executedQty = Double.parseDouble(buyOrder.getExecutedQty());
            double quoteQty = Double.parseDouble(buyOrder.getCummulativeQuoteQty());

            assertTrue(executedQty > 0, "Executed quantity should be positive");
            assertTrue(quoteQty > 0, "Quote quantity should be positive");
            assertTrue(result.buyLatency >= 0, "Buy latency should be non-negative");

            logger.info("BUY order test passed: {} {} executed, latency: {}ms",
                buyOrder.getExecutedQty(), testSymbol, result.buyLatency);

        } catch (Exception e) {
            logger.error("BUY order test failed", e);
            fail("BUY order execution failed: " + e.getMessage());
        }
    }

    @Test
    void testBuyAndSellSequence() {
        logger.info("=== Test 1: Complete BUY/SELL Sequence ===");

        try {
            NewListingTrader.TradingResult result = new NewListingTrader.TradingResult(testSymbol, System.nanoTime());
            BinanceRestTrader.OrderResponse buyOrder = null;
            try {
                logger.info("Attempting initial BUY with tradeAmount=${}", configuredTradeAmount);
                buyOrder = trader.executeBuyOrder(testSymbol, result);
            } catch (RuntimeException ex) {
                String msg = ex.getMessage();
                logger.error("Initial BUY failed: {}", msg);
                if (msg != null && msg.contains("MIN_NOTIONAL")) {
                    double retryAmount = Math.max(configuredTradeAmount * 2, 12.0);
                    logger.info("Retrying BUY due to MIN_NOTIONAL with increased tradeAmount=${}", retryAmount);
                    trader = new NewListingTrader(testnetApiKey, retryAmount, true, privateKeyPath); // recreate with new amount
                    configuredTradeAmount = retryAmount;
                    result = new NewListingTrader.TradingResult(testSymbol, System.nanoTime());
                    buyOrder = trader.executeBuyOrder(testSymbol, result); // let exception propagate if second attempt fails
                } else {
                    throw ex; // propagate other failures to JUnit for full stack trace
                }
            }

            assertNotNull(buyOrder, "Buy order response should not be null after attempts");
            assertFalse(isBlankNumeric(buyOrder.getExecutedQty()), "ExecutedQty should be a non-empty numeric string");
            assertFalse(isBlankNumeric(buyOrder.getCummulativeQuoteQty()), "CummulativeQuoteQty should be a non-empty numeric string");

            double buyQuantity = parsePositive("executedQty", buyOrder.getExecutedQty());
            assertTrue(buyQuantity > 0, "Buy quantity should be positive");

            logger.info("BUY completed: qty={} {} latency={}ms", buyOrder.getExecutedQty(), testSymbol, result.buyLatency);

            // SELL phase
            BinanceRestTrader.OrderResponse sellOrder = trader.executeSellOrder(testSymbol, buyOrder, result);
            assertNotNull(sellOrder, "Sell order response should not be null");
            assertFalse(isBlankNumeric(sellOrder.getExecutedQty()), "Sell executedQty should be numeric");
            double sellQuantity = parsePositive("sell.executedQty", sellOrder.getExecutedQty());
            assertTrue(sellQuantity > 0, "Sell quantity should be positive");

            logger.info("SELL completed: qty={} {} latency={}ms", sellOrder.getExecutedQty(), testSymbol, result.sellLatency);

            result.complete(buyOrder, sellOrder);
            assertTrue(result.buyLatency >= 0, "Buy latency >= 0ms");
            assertTrue(result.sellLatency >= 0, "Sell latency >= 0ms");
            assertTrue(result.getTotalStrategyTime() >= 0, "Total strategy time >= 0ms");
            assertTrue(result.buyPrice > 0, "Buy price must be > 0");
            assertTrue(result.sellPrice > 0, "Sell price must be > 0");

            logger.info("=== SEQUENCE RESULTS ===");
            logger.info("Buy latency: {}ms", result.buyLatency);
            logger.info("Sell latency: {}ms", result.sellLatency);
            logger.info("Total time: {}ms", result.getTotalStrategyTime());
            logger.info("Buy price: ${}", result.buyPrice);
            logger.info("Sell price: ${}", result.sellPrice);
            logger.info("Profit: ${} ({}%)", result.profit, result.profitPercentage);
            logger.info("BUY/SELL sequence test PASSED");

        } catch (Exception e) {
            logger.error("BUY/SELL sequence test FAILED", e);
            fail("BUY/SELL sequence failed: " + e.getMessage());
        }
    }

    @Test
    void testOrderResponseParsing() {
        logger.info("=== Test: Order Response Parsing ===");

        try {
            NewListingTrader.TradingResult result = new NewListingTrader.TradingResult(testSymbol, System.nanoTime());

            // Execute a simple buy order to test response parsing
            BinanceRestTrader.OrderResponse order = trader.executeBuyOrder(testSymbol, result);

            // Verify all essential fields are populated
            assertNotNull(order.getSymbol(), "Symbol should be populated");
            assertNotNull(order.getExecutedQty(), "ExecutedQty should be populated");
            assertNotNull(order.getCummulativeQuoteQty(), "CummulativeQuoteQty should be populated");

            // Verify the toString method works
            String orderString = order.toString();
            assertNotNull(orderString, "Order toString should not be null");
            assertTrue(orderString.contains(testSymbol), "Order string should contain symbol");

            logger.info("Order response parsing test passed: {}", orderString);

        } catch (Exception e) {
            logger.error("Order response parsing test failed", e);
            fail("Order response parsing failed: " + e.getMessage());
        }
    }

    private boolean isBlankNumeric(String s) {
        return s == null || s.isBlank();
    }
    private double parsePositive(String field, String value) {
        try {
            double d = Double.parseDouble(value);
            if (d <= 0) fail(field + " must be > 0 but was " + value);
            return d;
        } catch (NumberFormatException nfe) {
            fail("Field " + field + " not numeric: '" + value + "'");
            return -1; // unreachable
        }
    }
}
