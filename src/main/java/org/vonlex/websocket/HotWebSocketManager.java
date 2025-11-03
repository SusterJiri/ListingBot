package org.vonlex.websocket;

import org.agrona.concurrent.UnsafeBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.gen.bnc.spotStream.MessageHeaderDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventEncoder;
import org.vonlex.trading.NewListingTrader;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Manages a single persistent WebSocket connection for hot, live subscriptions.
 * Connects to the base SBE stream and uses JSON messages to subscribe/unsubscribe.
 */
public class HotWebSocketManager {

    private static final Logger logger = LoggerFactory.getLogger(HotWebSocketManager.class);
    private static final double TRADE_AMOUNT_USDT = 6.0;

    private final boolean isTestnet;
    private final String apiKey;
    private final String privateKeyValue;
    private BncWebsocketClient wsClient;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final AtomicBoolean isConnected = new AtomicBoolean(false);

    private final Set<String> activeSubscriptions = ConcurrentHashMap.newKeySet();
    private final Map<String, BiConsumer<Double, Long>> priceCallbacks = new ConcurrentHashMap<>();
    private volatile long subscriptionConfirmTime = -1L;

    private NewListingTrader preCreatedTrader;

    public HotWebSocketManager(boolean isTestnet, String apiKey, String privateKeyValue) {
        this.isTestnet = isTestnet;
        this.apiKey = apiKey;
        this.privateKeyValue = privateKeyValue;
        logger.info("HotWebSocketManager initialized for {}", isTestnet ? "TESTNET" : "MAINNET");
    }

    /**
     * This is used to pre-subscribe during scheduling to save 100ms during execution
     */
    public void subscribeImmediately(String streamName) {
        if (!isConnected.get()) {
            logger.error("Cannot subscribe, WebSocket is not connected.");
            return;
        }
        String message = String.format("{\"method\":\"SUBSCRIBE\",\"params\":[\"%s\"],\"id\":%d}", streamName, System.currentTimeMillis());
        wsClient.send(message);
        activeSubscriptions.add(streamName);
    }

    /**
     * Register callback for an already subscribed stream
     */
    public void registerCallback(String streamName, BiConsumer<Double, Long> callback) {
        priceCallbacks.put(streamName, callback);
    }

    /**
     * Starts the manager and establishes the persistent WebSocket connection.
     * It then subscribes to the BTCUSDT stream to keep the connection warm.
     */
    public CompletableFuture<Boolean> start() {
        if (!isRunning.compareAndSet(false, true)) {
            logger.warn("HotWebSocketManager is already running.");
            return CompletableFuture.completedFuture(true);
        }

        return CompletableFuture.supplyAsync(() -> {
            try {
                long traderStartTime = System.nanoTime();
                preCreatedTrader = new NewListingTrader(
                    apiKey,
                    TRADE_AMOUNT_USDT,
                    isTestnet,
                    privateKeyValue
                );
                long traderCreationTime = (System.nanoTime() - traderStartTime) / 1_000_000;
                logger.info("Pre-created trader in {}ms", traderCreationTime);

                long httpStartTime = System.nanoTime();
                preWarmHttpConnections();
                long httpWarmTime = (System.nanoTime() - httpStartTime) / 1_000_000;
                logger.info("Pre-warmed HTTP connections in {}ms", httpWarmTime);

                String baseUrl = isTestnet ?
                    "wss://stream-sbe.testnet.binance.vision/ws/btcusdt@trade" :
                    "wss://stream-sbe.binance.com/ws/btcusdt@trade";
                Map<String, String> headers = Map.of("X-MBX-APIKEY", apiKey);
                CountDownLatch connectionLatch = new CountDownLatch(1);

                logger.info("Attempting to connect to {} SBE stream", isTestnet ? "TESTNET" : "MAINNET");
                logger.info("Using API key: {}...{}", apiKey.substring(0, 8), apiKey.substring(apiKey.length() - 8));

                wsClient = new BncWebsocketClient(new URI(baseUrl), headers) {
                    @Override
                    public void onOpen(org.java_websocket.handshake.ServerHandshake handshake) {
                        super.onOpen(handshake);
                        isConnected.set(true);
                        connectionLatch.countDown();
                        logger.info("Persistent WebSocket connection opened.");
                    }

                    @Override
                    public void onMessage(String message) {
                        super.onMessage(message);
                        logger.info("Received JSON response: {}", message);

                        if (message.contains("\"result\":null") && message.contains("\"id\":")) {
                            // This is a subscription confirmation
                            subscriptionConfirmTime = System.nanoTime();
                        }
                    }

                    @Override
                    public void onMessage(ByteBuffer bytes) {

                        if (priceCallbacks.isEmpty()) {
                            super.onMessage(bytes);
                        } else {
                            handleSbeDataWithCallbacks(bytes);
                        }
                    }

                    @Override
                    public void onClose(int code, String reason, boolean remote) {
                        super.onClose(code, reason, remote);
                        isConnected.set(false);
                        logger.warn("Persistent WebSocket connection closed. Code: {}, Reason: {}", code, reason);
                    }

                    @Override
                    public void onError(Exception ex) {
                        super.onError(ex);
                        logger.error("Persistent WebSocket connection error.", ex);
                    }
                };

                logger.info("Connecting to persistent WebSocket at {}", baseUrl);
                wsClient.connect();

                if (!connectionLatch.await(10, TimeUnit.SECONDS)) {
                    logger.error("Failed to connect within the timeout.");
                    isRunning.set(false);
                    return false;
                }

                logger.info("Connected to SBE stream with BTCUSDT to keep connection warm.");
                activeSubscriptions.add("btcusdt@trade");

                return true;

            } catch (Exception e) {
                logger.error("Failed to start HotWebSocketManager", e);
                isRunning.set(false);
                return false;
            }
        });
    }

    private void preWarmHttpConnections() {
        try {
            String baseUrl = isTestnet ?
                "https://testnet.binance.vision" :
                "https://api.binance.com";

            // Create a temporary HTTP client with same config as BinanceRestTrader
            HttpClient tempClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(Duration.ofMillis(1500))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v3/ping"))
                .GET()
                .timeout(Duration.ofMillis(2000))
                .build();

            HttpResponse<String> response = tempClient.send(request, HttpResponse.BodyHandlers.ofString());
            logger.info("HTTP connection pre-warmed successfully - Status: {}", response.statusCode());

        } catch (Exception e) {
            logger.warn("HTTP pre-warming failed (non-critical): {}", e.getMessage());
        }
    }

    /**
     * Get the pre-created trader instance for hot execution
     */
    public NewListingTrader getPreCreatedTrader() {
        return preCreatedTrader;
    }

    /**
     * Get the WebSocket client to set up data collection
     */
    public BncWebsocketClient getWebSocketClient() {
        return wsClient;
    }

    /**
     * Stops the manager and closes the WebSocket connection.
     */
    public void stop() {
        if (isRunning.compareAndSet(true, false)) {
            if (wsClient != null && wsClient.isOpen()) {
                logger.info("Closing persistent WebSocket connection.");
                wsClient.close();
            }
            isConnected.set(false);
        }
    }

    private void handleSbeDataWithCallbacks(ByteBuffer data) {
        logger.trace("Processing binary data for callbacks: {} bytes", data.remaining());

        try {
            UnsafeBuffer directBuffer = new UnsafeBuffer(data);
            MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
            TradesStreamEventDecoder tradesDecoder = new TradesStreamEventDecoder();

            headerDecoder.wrap(directBuffer, 0);

            if (headerDecoder.schemaId() != TradesStreamEventDecoder.SCHEMA_ID) {
                logger.error("Schema ID mismatch. Expected: {}, Actual: {}",
                            TradesStreamEventDecoder.SCHEMA_ID, headerDecoder.schemaId());
                return;
            }

            if (headerDecoder.templateId() != TradesStreamEventEncoder.TEMPLATE_ID) {
                logger.error("Template ID mismatch. Expected: {}, Actual: {}",
                            TradesStreamEventEncoder.TEMPLATE_ID, headerDecoder.templateId());
                return;
            }

            tradesDecoder.wrapAndApplyHeader(directBuffer, 0, headerDecoder);

            int priceExponent = tradesDecoder.priceExponent();

            TradesStreamEventDecoder.TradesDecoder trades = tradesDecoder.trades();
            Double firstPrice = null;

            for (TradesStreamEventDecoder.TradesDecoder trade : trades) {
                long rawPrice = trade.price();
                firstPrice = rawPrice * Math.pow(10, priceExponent);
                break;
            }

            String symbol = tradesDecoder.symbol();

            if (firstPrice != null) {
                String streamName = symbol.toLowerCase() + "@trade";
                BiConsumer<Double, Long> callback = priceCallbacks.get(streamName);
                if (callback != null) {
                    logger.info("PUB/SUB: Triggering callback for {} with price {}", streamName, firstPrice);
                    long confirmTime = subscriptionConfirmTime > 0 ? subscriptionConfirmTime : System.nanoTime();
                    callback.accept(firstPrice, confirmTime);
                    priceCallbacks.remove(streamName);
                    subscriptionConfirmTime = -1L;
                }
            }

        } catch (Exception e) {
            logger.error("Error processing SBE data for callbacks: {}", e.getMessage());
        }
    }
}
