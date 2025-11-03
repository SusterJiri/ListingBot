package org.vonlex.strategies;

import org.java_websocket.client.WebSocketClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.websocket.BncWebsocketClient;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.Map;

public class BinanceSbeClient {

    private static final Logger logger = LoggerFactory.getLogger(BinanceSbeClient.class);
    private static final String BINANCE_SBE_URL = "wss://stream-sbe.binance.com/stream?streams=btcusdt@trade";

    public void startSbeStream(String apiKey) throws URISyntaxException {
        logger.info("Starting Binance SBE client...");

        WebSocketClient client = new BncWebsocketClient(new URI(BINANCE_SBE_URL), getHeaders(apiKey));

        logger.info("Attempting to connect to: {}", BINANCE_SBE_URL);
        try {
            client.connectBlocking();
            logger.info("WebSocket connected successfully: {}", client.isOpen());
        } catch (InterruptedException e) {
            logger.error("Connection interrupted!", e);
            Thread.currentThread().interrupt();
        }
    }

    private Map<String, String> getHeaders(String apiKey) {
        logger.debug("Setting up API headers");
        return Collections.singletonMap("X-MBX-APIKEY", apiKey);
    }
}
