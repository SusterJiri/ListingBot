package org.vonlex.trading;

import org.agrona.concurrent.UnsafeBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.gen.bnc.spotStream.MessageHeaderDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventDecoder;
import org.vonlex.gen.bnc.spotStream.TradesStreamEventEncoder;
import org.vonlex.websocket.WebSocketTradingService;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class NewListingTrader {

    private static final Logger logger = LoggerFactory.getLogger(NewListingTrader.class);
    private static final int PRICE_WAIT_TIMEOUT_SECONDS = 10;
    private static final String MAINNET_SBE_STREAM_URL = "wss://stream-sbe.binance.com/stream?streams=";
    private static final String TESTNET_SBE_STREAM_URL = "wss://stream-sbe.testnet.binance.vision/stream?streams=";

    private final BinanceRestTrader trader;
    private final String apiKey;
    private final double tradeAmount;
    private final boolean isTestnet;
    private final WebSocketTradingService.Implementation webSocketImpl;
    private volatile boolean isTrading = false;


    public NewListingTrader(String apiKey, double tradeAmountUsd, boolean useTestnet, String privateKeyValue) {
        this(apiKey, tradeAmountUsd, useTestnet, WebSocketTradingService.Implementation.BNC_WEBSOCKET, privateKeyValue);
    }

    public NewListingTrader(String apiKey, double tradeAmountUsd, boolean useTestnet,
                            WebSocketTradingService.Implementation webSocketImpl, String privateKeyValue) {
        this.apiKey = apiKey;
        this.trader = new BinanceRestTrader(apiKey, useTestnet, privateKeyValue);
        this.tradeAmount = tradeAmountUsd;
        this.isTestnet = useTestnet;
        this.webSocketImpl = webSocketImpl;

        logger.info("NewListingTrader initialized for {} with ${} trades using {} WebSocket",
            useTestnet ? "TESTNET" : "MAINNET", tradeAmountUsd, webSocketImpl);
    }

    public CompletableFuture<TradingResult> executeNewListingStrategy(String symbol) {
        if (isTrading) {
            throw new IllegalStateException("Already trading another symbol");
        }

        long strategyStartTime = System.nanoTime();
        isTrading = true;

        logger.info("Starting new listing strategy for {}", symbol);

        return CompletableFuture.supplyAsync(() -> {
            try {
                TradingResult result = new TradingResult(symbol, strategyStartTime);

                BinanceRestTrader.OrderResponse buyOrder = executeBuyOrder(symbol, result);
                BinanceRestTrader.OrderResponse sellOrder = executeSellOrder(symbol, buyOrder, result);

                result.complete(buyOrder, sellOrder);
                logger.info("Strategy completed for {}: {}", symbol, result);
                return result;

            } catch (Exception e) {
                logger.error("Strategy failed for {}", symbol, e);
                throw new RuntimeException("Strategy execution failed", e);
            } finally {
                isTrading = false;
            }
        });
    }

    private double getFirstTradePrice(String symbol, TradingResult result) throws Exception {
        long streamStartTime = System.nanoTime();
        logger.info("Connecting to SBE stream for {} to get first price...", symbol);

        String streamUrl = buildStreamUrl(symbol);
        return captureFirstPriceFromSBE(symbol, result, streamUrl, streamStartTime);
    }

    private String buildStreamUrl(String symbol) {
        String streamName = symbol.toLowerCase() + "@trade";

        if (isTestnet) {
            return TESTNET_SBE_STREAM_URL + streamName;
        } else {
            return MAINNET_SBE_STREAM_URL + streamName;
        }
    }

    private double captureFirstPriceFromSBE(String symbol, TradingResult result,
                                          String streamUrl, long streamStartTime) throws Exception {
        Map<String, String> headers = Collections.singletonMap("X-MBX-APIKEY", apiKey);
        CompletableFuture<Double> priceCapture = new CompletableFuture<>();

        WebSocketTradingService wsService = getWebSocketTradingService(symbol, priceCapture);

        try {
            boolean connected = wsService.connect(streamUrl, headers).get(10, TimeUnit.SECONDS);
            long streamConnectedTime = System.nanoTime();
            if (!connected) {
                throw new RuntimeException("Failed to connect to WebSocket stream");
            }

            result.streamConnectedTime = streamConnectedTime;
            long streamConnectionLatency = (streamConnectedTime - streamStartTime) / 1_000_000;
            logger.info("Connected to SBE stream using {}, waiting for first trade data... (stream connection latency: {}ms)",
                webSocketImpl, streamConnectionLatency);
            result.streamConnectionLatency = streamConnectionLatency;

            double firstPrice = priceCapture.get(PRICE_WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            long firstPriceLatency = (System.nanoTime() - streamConnectedTime) / 1_000_000;
            result.firstPriceLatency = firstPriceLatency;

            logger.info("First trade price for {}: {} (first price latency: {}ms) via {}",
                symbol, firstPrice, firstPriceLatency, webSocketImpl);

            return firstPrice;
        } finally {
            wsService.disconnect();
        }
    }

    private WebSocketTradingService getWebSocketTradingService(String symbol, CompletableFuture<Double> priceCapture) {
        WebSocketTradingService wsService = getSocketTradingService(symbol, priceCapture);

        // Set up text message handler for JSON fallback
        wsService.onTextMessage(message -> {
            if (priceCapture.isDone()) return;

            try {
                double price = extractPriceFromJson(message);
                if (price > 0) {
                    logger.info("Captured price from JSON: {} for {} using {}", price, symbol, webSocketImpl);
                    priceCapture.complete(price);
                }
            } catch (Exception e) {
                logger.debug("Could not parse price from JSON: {}", e.getMessage());
            }
        });

        // Set up error handler
        wsService.onError(ex -> {
            logger.error("WebSocket error with {} implementation: {}", webSocketImpl, ex.getMessage());
            if (!priceCapture.isDone()) {
                priceCapture.completeExceptionally(ex);
            }
        });
        return wsService;
    }

    private WebSocketTradingService getSocketTradingService(String symbol, CompletableFuture<Double> priceCapture) {
        WebSocketTradingService wsService = new WebSocketTradingService(webSocketImpl);

        // Set up binary message handler for SBE data
        wsService.onBinaryMessage(data -> {
            if (priceCapture.isDone()) return;

            try {
                double price = extractPriceFromSBE(ByteBuffer.wrap(data));
                if (price > 0) {
                    logger.info("Captured trade price: {} for {} using {}", price, symbol, webSocketImpl);
                    priceCapture.complete(price);
                }
            } catch (Exception e) {
                logger.error("Error processing SBE data for {}: {}", symbol, e.getMessage());
                priceCapture.completeExceptionally(e);
            }
        });
        return wsService;
    }

    private double extractPriceFromSBE(ByteBuffer data) {
        UnsafeBuffer directBuffer = new UnsafeBuffer(data);
        MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
        TradesStreamEventDecoder tradesDecoder = new TradesStreamEventDecoder();

        headerDecoder.wrap(directBuffer, 0);

        if (headerDecoder.schemaId() != TradesStreamEventDecoder.SCHEMA_ID ||
            headerDecoder.templateId() != TradesStreamEventEncoder.TEMPLATE_ID) {
            return -1;
        }

        tradesDecoder.wrapAndApplyHeader(directBuffer, 0, headerDecoder);
        int priceExponent = tradesDecoder.priceExponent();

        TradesStreamEventDecoder.TradesDecoder trades = tradesDecoder.trades();
        for (TradesStreamEventDecoder.TradesDecoder trade : trades) {
            long rawPrice = trade.price();
            return rawPrice * Math.pow(10, priceExponent);
        }
        return -1;
    }

    private double extractPriceFromJson(String message) {
        if (!message.contains("\"p\":")) return -1;

        String priceStr = message.substring(message.indexOf("\"p\":\"") + 5);
        priceStr = priceStr.substring(0, priceStr.indexOf("\""));
        return Double.parseDouble(priceStr);
    }

    public BinanceRestTrader.OrderResponse executeBuyOrder(String symbol, TradingResult result) {
        long buyStartTime = System.nanoTime();
        logger.info("Placing buy order for {}", symbol);

        try {
            BinanceRestTrader.OrderResponse buyOrder = trader.marketBuy(symbol, tradeAmount);
            result.buyOrderTime = System.nanoTime();
            result.buyLatency = (result.buyOrderTime - buyStartTime) / 1_000_000;

            logger.info("Buy order executed for {}: {}", symbol, buyOrder);
            return buyOrder;
        } catch (Exception e) {
            logger.error("Buy order failed for {}", symbol, e);
            throw new RuntimeException("Buy order failed", e);
        }
    }

    public BinanceRestTrader.OrderResponse executeSellOrder(String symbol, BinanceRestTrader.OrderResponse buyOrder, TradingResult result) {
        long sellStartTime = System.nanoTime();

        try {
            // Use the exact quantity we received from the buy order
            String executedQty = buyOrder.getExecutedQty();
            double quantity = Double.parseDouble(executedQty);

            logger.info("Selling exact quantity received from buy order: {}", executedQty);

            BinanceRestTrader.OrderResponse sellOrder = trader.marketSell(symbol, quantity);

            result.sellOrderTime = System.nanoTime();
            result.sellLatency = (result.sellOrderTime - sellStartTime) / 1_000_000;


            logger.info("Sell order executed for {}: {}", symbol, sellOrder);
            return sellOrder;
        } catch (Exception e) {
            logger.error("Sell order failed for {}", symbol, e);
            throw new RuntimeException("Sell order failed", e);
        }
    }

    public static class TradingResult {
        public final String symbol;
        public final long strategyStartTime;
        public long streamConnectedTime;
        public long buyOrderTime;
        public long sellOrderTime;
        public long streamConnectionLatency;
        public long firstPriceLatency;
        public long buyLatency;
        public long sellLatency;
        public double buyPrice;
        public double sellPrice;
        public double profit;
        public double profitPercentage;

        public TradingResult(String symbol, long startTime) {
            this.symbol = symbol;
            this.strategyStartTime = startTime;
        }

        public void complete(BinanceRestTrader.OrderResponse buyOrder, BinanceRestTrader.OrderResponse sellOrder) {
            this.buyPrice = Double.parseDouble(buyOrder.getCummulativeQuoteQty()) / Double.parseDouble(buyOrder.getExecutedQty());
            this.sellPrice = Double.parseDouble(sellOrder.getCummulativeQuoteQty()) / Double.parseDouble(sellOrder.getExecutedQty());
            this.profit = Double.parseDouble(sellOrder.getCummulativeQuoteQty()) - Double.parseDouble(buyOrder.getCummulativeQuoteQty());
            this.profitPercentage = (profit / Double.parseDouble(buyOrder.getCummulativeQuoteQty())) * 100;
        }

        public long getTotalStrategyTime() {
            return (sellOrderTime - strategyStartTime) / 1_000_000;
        }

        @Override
        public String toString() {
            return String.format("TradingResult[%s: buy=%.4f, sell=%.4f, profit=%.2f%% ($%.2f), total_time=%dms]",
                symbol, buyPrice, sellPrice, profitPercentage, profit, getTotalStrategyTime());
        }
    }
}
