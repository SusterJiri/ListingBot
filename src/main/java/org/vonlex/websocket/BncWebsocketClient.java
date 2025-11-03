package org.vonlex.websocket;

import org.agrona.concurrent.UnsafeBuffer;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.gen.bnc.spotStream.MessageHeaderDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventEncoder;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.function.Consumer;

public class BncWebsocketClient extends WebSocketClient {

    private static final Logger logger = LoggerFactory.getLogger(BncWebsocketClient.class);
    private Consumer<String> tradeDataConsumer = null;
    private String targetSymbol = null;

    public BncWebsocketClient(URI serverUri, Map<String, String> httpHeaders) {
        super(serverUri, httpHeaders);
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
        logger.info("Connected to Binance SBE WebSocket. Status: {}, Message: {}",
                   handshake.getHttpStatus(), handshake.getHttpStatusMessage());
    }

    @Override
    public void onMessage(String message) {
    }

    @Override
    public void onMessage(ByteBuffer bytes) {
        handleBinaryData(bytes);
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        logger.info("Connection closed. Code: {}, Reason: {}, Remote: {}", code, reason, remote);
    }

    @Override
    public void onError(Exception ex) {
        logger.error("WebSocket Error: {}", ex.getMessage(), ex);
    }

    protected void handleBinaryData(ByteBuffer data) {
        logger.trace("Processing binary data: {} bytes", data.remaining());

        try {
            UnsafeBuffer directBuffer = new UnsafeBuffer(data);
            MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
            TradesStreamEventDecoder tradesDecoder = new TradesStreamEventDecoder();

            headerDecoder.wrap(directBuffer, 0);

            validateMessage(headerDecoder, tradesDecoder);

            tradesDecoder.wrapAndApplyHeader(directBuffer, 0, headerDecoder);
            processTrades(tradesDecoder);

        } catch (Exception e) {
            logger.error("Error processing SBE data: {}", e.getMessage());
        }
    }

    private void validateMessage(MessageHeaderDecoder headerDecoder, TradesStreamEventDecoder tradesDecoder) {
        if (headerDecoder.schemaId() != TradesStreamEventDecoder.SCHEMA_ID) {
            logger.error("Schema ID mismatch. Expected: {}, Actual: {}",
                        TradesStreamEventDecoder.SCHEMA_ID, headerDecoder.schemaId());
            throw new IllegalStateException("Schema IDs do not match");
        }

        if (headerDecoder.templateId() != TradesStreamEventEncoder.TEMPLATE_ID) {
            logger.error("Template ID mismatch. Expected: {}, Actual: {}",
                        TradesStreamEventEncoder.TEMPLATE_ID, headerDecoder.templateId());
            throw new IllegalStateException("Template IDs do not match");
        }
    }

    private void processTrades(TradesStreamEventDecoder tradesDecoder) {
        int priceExponent = tradesDecoder.priceExponent();
        int qtyExponent = tradesDecoder.qtyExponent();

        java.util.List<String> tempTradeData = new java.util.ArrayList<>();

        TradesStreamEventDecoder.TradesDecoder trades = tradesDecoder.trades();
        int tradeCount = 0;

        for (TradesStreamEventDecoder.TradesDecoder trade : trades) {
            tradeCount++;
            long rawPrice = trade.price();
            long rawQty = trade.qty();

            double price = rawPrice * Math.pow(10, priceExponent);
            double qty = rawQty * Math.pow(10, qtyExponent);

            logger.info("Trade {}: Price: {}, Qty: {}, ID: {}, BuyerMaker: {}",
                       tradeCount, price, qty, trade.id(), trade.isBuyerMaker());

            if (tradeDataConsumer != null) {
                String tradeData = String.format(java.util.Locale.US, "%d,%.8f,%.8f",
                    System.currentTimeMillis(), price, qty);
                tempTradeData.add(tradeData);
            }
        }

        String symbol = tradesDecoder.symbol();

        if (tradeDataConsumer != null && !tempTradeData.isEmpty()) {
            if (targetSymbol == null || symbol.equalsIgnoreCase(targetSymbol)) {
                for (String tradeData : tempTradeData) {
                    tradeDataConsumer.accept(tradeData);
                }
            }
        }
    }

    public void setTradeDataConsumer(Consumer<String> consumer) {
        this.tradeDataConsumer = consumer;
    }

    public void setTargetSymbol(String symbol) {
        this.targetSymbol = symbol;
    }
}
