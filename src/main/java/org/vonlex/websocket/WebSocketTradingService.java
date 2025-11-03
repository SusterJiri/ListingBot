package org.vonlex.websocket;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public class WebSocketTradingService {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketTradingService.class);

    public enum Implementation {
        BNC_WEBSOCKET,
    }

    private final Implementation implementation;
    private BncWebsocketClient bncClient;
    private volatile boolean connected = false;

    // Callbacks
    private Consumer<byte[]> binaryMessageCallback;
    private Consumer<String> textMessageCallback;
    private Consumer<Boolean> connectionStatusCallback;
    private Consumer<Exception> errorCallback;

    public WebSocketTradingService(Implementation implementation) {
        this.implementation = implementation;
        logger.info("WebSocketTradingService initialized with: {}", implementation);
    }

    /**
     * Connect to WebSocket endpoint
     */
    public CompletableFuture<Boolean> connect(String url, Map<String, String> headers) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                logger.info("Connecting using {} implementation to: {}", implementation, url);

                return switch (implementation) {
                    case BNC_WEBSOCKET -> connectBncWebSocket(url, headers);
                    default -> throw new IllegalStateException("Unknown implementation: " + implementation);
                };
            } catch (Exception e) {
                logger.error("Connection failed with {} implementation", implementation, e);
                if (errorCallback != null) {
                    errorCallback.accept(e);
                }
                return false;
            }
        });
    }

    private boolean connectBncWebSocket(String url, Map<String, String> headers) {
        try {
            bncClient = new BncWebsocketClient(new URI(url), headers) {
                @Override
                public void onOpen(org.java_websocket.handshake.ServerHandshake handshake) {
                    super.onOpen(handshake);
                    connected = true;
                    if (connectionStatusCallback != null) {
                        connectionStatusCallback.accept(true);
                    }
                }

                @Override
                public void onMessage(String message) {
                    super.onMessage(message);
                    if (textMessageCallback != null) {
                        textMessageCallback.accept(message);
                    }
                }

                @Override
                public void onMessage(java.nio.ByteBuffer bytes) {
                    super.onMessage(bytes);
                    if (binaryMessageCallback != null) {
                        byte[] data = new byte[bytes.remaining()];
                        bytes.get(data);
                        binaryMessageCallback.accept(data);
                    }
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    super.onClose(code, reason, remote);
                    connected = false;
                    if (connectionStatusCallback != null) {
                        connectionStatusCallback.accept(false);
                    }
                }

                @Override
                public void onError(Exception ex) {
                    super.onError(ex);
                    connected = false;
                    if (errorCallback != null) {
                        errorCallback.accept(ex);
                    }
                }
            };

            bncClient.connectBlocking();
            return bncClient.isOpen();

        } catch (Exception e) {
            logger.error("BNC WebSocket connection failed", e);
            return false;
        }
    }

    /**
     * Disconnect from WebSocket
     */
    public void disconnect() {
        try {
            connected = false;

            if (bncClient != null && bncClient.isOpen()) {
                bncClient.close();
                logger.info("BNC WebSocket disconnected");
            }

        } catch (Exception e) {
            logger.error("Error during disconnect", e);
        }
    }

    /**
     * Set callback for binary messages (SBE data processing)
     */
    public void onBinaryMessage(Consumer<byte[]> callback) {
        this.binaryMessageCallback = callback;
    }

    /**
     * Set callback for text messages
     */
    public void onTextMessage(Consumer<String> callback) {
        this.textMessageCallback = callback;
    }


    /**
     * Set callback for errors
     */
    public void onError(Consumer<Exception> callback) {
        this.errorCallback = callback;
    }

}
