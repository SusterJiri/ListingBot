package org.vonlex.test;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.trading.BinanceRestTrader;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for core trading components
 */
public class TradingComponentsUnitTest {

    private static final Logger logger = LoggerFactory.getLogger(TradingComponentsUnitTest.class);

    private String testnetApiKey;
    private String privateKeyPath;
    private BinanceRestTrader restTrader;

    @BeforeEach
    void setUp(TestInfo testInfo) {
        logger.info("Setting up unit test: {}", testInfo.getDisplayName());

        // Get configuration from system properties (set via command line args)
        testnetApiKey = System.getProperty("test.apiKey", System.getProperty("key"));
        privateKeyPath = System.getProperty("test.privateKey", System.getProperty("privateKey"));

        if (testnetApiKey == null) {
            fail("API key not provided. Use -Dtest.apiKey=<your_key> or -Dkey=<your_key>");
        }

        if (privateKeyPath == null) {
            fail("Private key path not provided. Use -Dtest.privateKey=<path> or -DprivateKey=<path>");
        }

        // Initialize REST trader for testnet
        restTrader = new BinanceRestTrader(testnetApiKey, true, privateKeyPath);
    }

    @Test
    void testRestTraderInitialization() {
        logger.info("=== Test: REST Trader Initialization ===");

        assertNotNull(restTrader, "REST trader should be initialized");
        logger.info("REST trader initialization test passed");
    }

    @Test
    void testOrderResponseCreation() {
        logger.info("=== Test: Order Response Object Creation ===");

        try {
            // Test OrderResponse object creation and methods
            BinanceRestTrader.OrderResponse response = new BinanceRestTrader.OrderResponse();

            // Test setters
            response.setSymbol("BTCUSDT");
            response.setExecutedQty("0.001");
            response.setCummulativeQuoteQty("6.0");
            response.setSide("BUY");
            response.setStatus("FILLED");
            response.setLatencyMs(50);

            // Test getters
            assertEquals("BTCUSDT", response.getSymbol());
            assertEquals("0.001", response.getExecutedQty());
            assertEquals("6.0", response.getCummulativeQuoteQty());

            // Test toString method
            String responseString = response.toString();
            assertNotNull(responseString);
            assertTrue(responseString.contains("BTCUSDT"));
            assertTrue(responseString.contains("BUY"));
            assertTrue(responseString.contains("FILLED"));

            logger.info("Order response creation test passed: {}", responseString);

        } catch (Exception e) {
            logger.error("Order response creation test failed", e);
            fail("Order response creation failed: " + e.getMessage());
        }
    }

    @Test
    void testConcurrentOperations() {
        logger.info("=== Test: Concurrent Operations Handling ===");

        try {
            // Test that multiple order response objects can be created concurrently
            int numThreads = 10;
            Thread[] threads = new Thread[numThreads];
            boolean[] results = new boolean[numThreads];

            for (int i = 0; i < numThreads; i++) {
                final int threadIndex = i;
                threads[i] = new Thread(() -> {
                    try {
                        BinanceRestTrader.OrderResponse response = new BinanceRestTrader.OrderResponse();
                        response.setSymbol("TEST" + threadIndex);
                        response.setExecutedQty("0.00" + threadIndex);
                        Thread.sleep(10); // Simulate some work
                        results[threadIndex] = response.getSymbol().equals("TEST" + threadIndex);
                    } catch (Exception e) {
                        results[threadIndex] = false;
                    }
                });
            }

            // Start all threads
            for (Thread thread : threads) {
                thread.start();
            }

            // Wait for all threads to complete
            for (Thread thread : threads) {
                thread.join(1000); // 1 second timeout
            }

            // Check all results
            for (int i = 0; i < numThreads; i++) {
                assertTrue(results[i], "Thread " + i + " should complete successfully");
            }

            logger.info("Concurrent operations test passed with {} threads", numThreads);

        } catch (Exception e) {
            logger.error("Concurrent operations test failed", e);
            fail("Concurrent operations test failed: " + e.getMessage());
        }
    }
}
