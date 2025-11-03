package org.vonlex.test;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.websocket.HotWebSocketManager;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test pripojeni k WebSocketu
 * Kontrola, ze bot dokaze uspesne navazat spojeni s Binance WebSocket API
 * a prijimat data o transakcich v realnem case.
 */
public class WebSocketConnectivityTest {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketConnectivityTest.class);

    private String testSymbol;
    private String testnetApiKey;
    private String privateKeyPath;
    private HotWebSocketManager webSocketManager;

    @BeforeEach
    void setUp(TestInfo testInfo) {
        logger.info("Setting up WebSocket test: {}", testInfo.getDisplayName());

        // Get configuration from system properties (set via command line args)
        testSymbol = System.getProperty("test.symbol", "BTCUSDT");
        testnetApiKey = System.getProperty("test.apiKey", System.getProperty("key"));
        privateKeyPath = System.getProperty("test.privateKey", System.getProperty("privateKey"));

        if (testnetApiKey == null) {
            fail("API key not provided. Use -Dtest.apiKey=<your_key> or -Dkey=<your_key>");
        }

        if (privateKeyPath == null) {
            fail("Private key path not provided. Use -Dtest.privateKey=<path> or -DprivateKey=<path>");
        }

        // Initialize WebSocket manager for testnet
        webSocketManager = new HotWebSocketManager(true, testnetApiKey, privateKeyPath);

        logger.info("WebSocket manager initialized for symbol: {}", testSymbol);
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void testWebSocketConnection() {
        logger.info("=== Test: WebSocket Connection ===");

        try {
            // Start WebSocket connection
            CompletableFuture<Boolean> connectionFuture = webSocketManager.start();

            // Wait for connection to be established (max 15 seconds)
            Boolean connected = connectionFuture.get(15, TimeUnit.SECONDS);

            assertTrue(connected, "WebSocket should connect successfully");
            logger.info("WebSocket connection test passed");

        } catch (Exception e) {
            logger.error("WebSocket connection test failed", e);
            fail("WebSocket connection failed: " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void testWebSocketDataReception() {
        logger.info("=== Test: WebSocket Data Reception ===");

        try {
            AtomicBoolean dataReceived = new AtomicBoolean(false);
            AtomicReference<Double> lastPrice = new AtomicReference<>();
            CountDownLatch dataLatch = new CountDownLatch(1);

            // Set up data reception callback
            BiConsumer<Double, Long> priceCallback = (price, timestamp) -> {
                logger.info("Received trade data: price={}, timestamp={}", price, timestamp);
                lastPrice.set(price);
                dataReceived.set(true);
                dataLatch.countDown();
            };

            // Start WebSocket connection
            CompletableFuture<Boolean> connectionFuture = webSocketManager.start();
            Boolean connected = connectionFuture.get(10, TimeUnit.SECONDS);
            assertTrue(connected, "WebSocket should connect first");

            // Create stream name and register callback
            String streamName = testSymbol.toLowerCase() + "@trade";
            webSocketManager.registerCallback(streamName, priceCallback);
            webSocketManager.subscribeImmediately(streamName);

            // Wait for trade data to be received (max 15 seconds)
            boolean receivedData = dataLatch.await(15, TimeUnit.SECONDS);

            assertTrue(receivedData, "Trade data should be received within 15 seconds");
            assertTrue(dataReceived.get(), "Data reception flag should be set");
            assertNotNull(lastPrice.get(), "Price data should not be null");
            assertTrue(lastPrice.get() > 0, "Price should be positive");

            logger.info("WebSocket data reception test passed - received price: {}", lastPrice.get());

        } catch (Exception e) {
            logger.error("WebSocket data reception test failed", e);
            fail("WebSocket data reception failed: " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void testWebSocketSubscriptionManagement() {
        logger.info("=== Test: WebSocket Subscription Management ===");

        try {
            AtomicBoolean subscriptionConfirmed = new AtomicBoolean(false);
            CountDownLatch subscriptionLatch = new CountDownLatch(1);

            // Start WebSocket
            CompletableFuture<Boolean> connectionFuture = webSocketManager.start();
            Boolean connected = connectionFuture.get(10, TimeUnit.SECONDS);
            assertTrue(connected, "WebSocket should connect first");

            // Create stream name and callback
            String streamName = testSymbol.toLowerCase() + "@trade";
            BiConsumer<Double, Long> callback = (price, timestamp) -> {
                subscriptionConfirmed.set(true);
                subscriptionLatch.countDown();
            };

            // Register callback and subscribe
            webSocketManager.registerCallback(streamName, callback);
            webSocketManager.subscribeImmediately(streamName);

            // Wait for subscription confirmation
            boolean subscribed = subscriptionLatch.await(10, TimeUnit.SECONDS);

            assertTrue(subscribed, "Subscription should be confirmed within 10 seconds");
            assertTrue(subscriptionConfirmed.get(), "Subscription confirmation should be received");

            logger.info("WebSocket subscription management test passed");

        } catch (Exception e) {
            logger.error("WebSocket subscription management test failed", e);
            fail("WebSocket subscription management failed: " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS)
    void testWebSocketResilience() {
        logger.info("=== Test: WebSocket Connection Resilience ===");

        try {
            // Start WebSocket
            CompletableFuture<Boolean> connectionFuture = webSocketManager.start();
            Boolean connected = connectionFuture.get(10, TimeUnit.SECONDS);
            assertTrue(connected, "Initial connection should succeed");

            // Simulate connection interruption and recovery
            Thread.sleep(2000); // Let it establish connection

            // Stop and restart to test resilience
            webSocketManager.stop();
            Thread.sleep(1000);

            // Create new manager for restart test
            HotWebSocketManager newManager = new HotWebSocketManager(true, testnetApiKey, privateKeyPath);
            CompletableFuture<Boolean> reconnectionFuture = newManager.start();
            Boolean reconnected = reconnectionFuture.get(10, TimeUnit.SECONDS);

            assertTrue(reconnected, "Reconnection should be successful");
            logger.info("WebSocket resilience test passed");

            // Clean up the new manager
            newManager.stop();

        } catch (Exception e) {
            logger.error("WebSocket resilience test failed", e);
            fail("WebSocket resilience test failed: " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    private void cleanup() {
        try {
            if (webSocketManager != null) {
                webSocketManager.stop();
                Thread.sleep(500); // Give time for cleanup
            }
        } catch (Exception e) {
            logger.warn("Cleanup warning: {}", e.getMessage());
        }
    }
}
