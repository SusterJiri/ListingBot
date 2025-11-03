package org.vonlex.strategies;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.trading.TradingConfig;
import org.vonlex.trading.NewListingTrader;
import org.vonlex.trading.BinanceRestTrader;
import org.vonlex.websocket.HotWebSocketManager;

import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public class TradingOrchestrator {

    private static final Logger logger = LoggerFactory.getLogger(TradingOrchestrator.class);

    private static final double TRADE_AMOUNT_USDT = 6.0;
    private static final String TEST_SYMBOL = "BTCUSDT";
    private static final ZoneId EUROPE_CENTRAL = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter DATETIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter TIME_ONLY_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final ExecutorService parallelExecutor = Executors.newVirtualThreadPerTaskExecutor();

    /**
     * Main entry point for testnet trading - called by TradingBot
     */
    public void executeTrading(TradingConfig config) {
        String symbol = config.symbol() != null ? config.symbol() : TEST_SYMBOL;

        if (config.apiKey() == null || config.privateKeyValue() == null) {
            logger.error("API key and private key are required for testnet trading");
            return;
        }

        if (config.scheduledTime() != null) {
            logger.info("Starting scheduled execution with symbol={} date={}", symbol, config.scheduledTime());
            scheduleExecution(config, symbol);
        } else {
            logger.info("Starting immediate execution with symbol={}", symbol);
            executeTradingLogic(config, symbol);
        }
    }

    private void scheduleExecution(TradingConfig config, String symbol) {
        try {
            ZonedDateTime scheduledTime;
            ZonedDateTime currentTime = ZonedDateTime.now(EUROPE_CENTRAL);

            if (config.scheduledTime().contains("-")) {
                LocalDateTime localDateTime = LocalDateTime.parse(config.scheduledTime(), DATETIME_FORMAT);
                scheduledTime = localDateTime.atZone(EUROPE_CENTRAL);
            } else {
                LocalDateTime timeOnly = LocalDateTime.parse(config.scheduledTime(), TIME_ONLY_FORMAT);
                LocalDateTime todayWithTime = currentTime.toLocalDate().atTime(timeOnly.toLocalTime());
                scheduledTime = todayWithTime.atZone(EUROPE_CENTRAL);

                if (scheduledTime.isBefore(currentTime)) {
                    scheduledTime = scheduledTime.plusDays(1);
                    logger.info("Scheduled time is in the past for today, scheduling for tomorrow");
                }
            }

            long delayMillis = scheduledTime.toInstant().toEpochMilli() - currentTime.toInstant().toEpochMilli();

            if (delayMillis <= 0) {
                logger.error("Scheduled time {} is in the past! Current time: {}",
                    scheduledTime.format(DATETIME_FORMAT), currentTime.format(DATETIME_FORMAT));
                return;
            }

            logger.info("SCHEDULER: Trading bot ready for symbol: {}", symbol);
            logger.info("SCHEDULER: Current time: {} CET", currentTime.format(DATETIME_FORMAT));
            logger.info("SCHEDULER: Scheduled execution: {} CET", scheduledTime.format(DATETIME_FORMAT));
            logger.info("SCHEDULER: Waiting {} minutes and {} seconds until execution...",
                delayMillis / 60000, (delayMillis % 60000) / 1000);

            if (delayMillis > 600000) {
                long countdownStart = delayMillis - 600000;
                ZonedDateTime finalScheduledTime = scheduledTime;
                scheduler.schedule(() -> startCountdown(symbol, finalScheduledTime), countdownStart, TimeUnit.MILLISECONDS);
            } else {
                startCountdown(symbol, scheduledTime);
            }

            scheduler.schedule(() -> {
                logger.info("EXECUTION TIME REACHED! Starting trading strategy for {}", symbol);
                executeTradingLogic(config, symbol);
                scheduler.shutdown();
            }, delayMillis, TimeUnit.MILLISECONDS);

        } catch (DateTimeParseException e) {
            logger.error("Invalid time format! Supported formats:");
            logger.error("  Full date: YYYY-MM-DD HH:MM (example: 2025-09-23 17:00)");
            logger.error("  Time only: HH:MM (example: 17:00 - schedules for today or tomorrow)");
            logger.error("Error: {}", e.getMessage());
        }
    }

    private void startCountdown(String symbol, ZonedDateTime scheduledTime) {
        ScheduledExecutorService countdownScheduler = Executors.newScheduledThreadPool(1);

        countdownScheduler.scheduleAtFixedRate(() -> {
            ZonedDateTime now = ZonedDateTime.now(EUROPE_CENTRAL);
            long remainingMillis = scheduledTime.toInstant().toEpochMilli() - now.toInstant().toEpochMilli();

            if (remainingMillis <= 0) {
                countdownScheduler.shutdown();
                return;
            }

            long minutes = remainingMillis / 60000;
            long seconds = (remainingMillis % 60000) / 1000;

            if (minutes < 10) {
                logger.info("COUNTDOWN: {} minutes {} seconds until {} execution", minutes, seconds, symbol);
            }

            if (remainingMillis <= 60000) {
                countdownScheduler.shutdown();
                finalCountdown(symbol, scheduledTime);
            }
        }, 0, 1, TimeUnit.MINUTES);
    }

    private void finalCountdown(String symbol, ZonedDateTime scheduledTime) {
        ScheduledExecutorService finalScheduler = Executors.newScheduledThreadPool(1);

        finalScheduler.scheduleAtFixedRate(() -> {
            ZonedDateTime now = ZonedDateTime.now(EUROPE_CENTRAL);
            long remainingMillis = scheduledTime.toInstant().toEpochMilli() - now.toInstant().toEpochMilli();

            if (remainingMillis <= 0) {
                finalScheduler.shutdown();
                return;
            }

            long seconds = remainingMillis / 1000;

            if (seconds <= 60) {
                logger.info("FINAL COUNTDOWN: {} seconds until {} execution!", seconds, symbol);
            }
        }, 0, 10, TimeUnit.SECONDS);
    }

    private void executeTradingLogic(TradingConfig config, String symbol) {
        NewListingTrader trader = new NewListingTrader(
            config.apiKey(),
            TRADE_AMOUNT_USDT,
            config.isTestnet(),
            config.privateKeyValue()
        );

        logger.info("Trader initiated. Using ${} USDT per trade", TRADE_AMOUNT_USDT);

        try {
            NewListingTrader.TradingResult result = trader.executeNewListingStrategy(symbol).get();

            logTradingResults(result);
            analyzePerformance(result);

        } catch (Exception e) {
            logger.error("Strategy failed for {}: {}", symbol, e.getMessage(), e);
        }
    }

    /**
     * Execute hot trading using pre-warmed WebSocket connections
     * This provides the fastest possible execution for new listings
     */
    public void executeHotTrading(TradingConfig config, HotWebSocketManager hotManager) {
        logger.info("Setting up hot trading for {} with pre-warmed connections", config.symbol());

        if (config.scheduledTime() != null) {
            scheduleHotExecution(config, hotManager);
        } else {
            executeHotImmediate(config, hotManager);
        }
    }

    private void scheduleHotExecution(TradingConfig config, HotWebSocketManager hotManager) {
        try {
            ZonedDateTime scheduledTime = parseScheduledTime(config.scheduledTime());
            ZonedDateTime now = ZonedDateTime.now(EUROPE_CENTRAL);

            long delayMillis = java.time.Duration.between(now, scheduledTime).toMillis();

            if (delayMillis <= 0) {
                logger.warn("Scheduled time {} is in the past, executing immediately", config.scheduledTime());
                executeHotImmediate(config, hotManager);
                return;
            }

            logger.info("HOT TRADING scheduled for {} (in {}ms)", scheduledTime, delayMillis);
            logger.info("Hot connections are READY and WAITING...");
            logger.info("Will subscribe to {} stream at scheduled time", config.symbol());

            scheduler.schedule(() -> {
                logger.info("EXECUTING HOT TRADING NOW for {}", config.symbol());
                executeHotImmediate(config, hotManager);
            }, delayMillis, TimeUnit.MILLISECONDS);

        } catch (Exception e) {
            logger.error("Failed to schedule hot execution: {}", e.getMessage(), e);
            executeHotImmediate(config, hotManager);
        }
    }

    private void executeHotImmediate(TradingConfig config, HotWebSocketManager hotManager) {
        logger.info("EXECUTING HOT TRADING for {} with pre-warmed connections", config.symbol());

        try {
            NewListingTrader trader = hotManager.getPreCreatedTrader();
            logger.info("Using pre-created trader");

            String streamName = config.symbol().toLowerCase() + "@trade";
            logger.info("Subscribing to {} stream NOW", streamName);
            long subscribeStartTime = System.nanoTime();
            hotManager.subscribeImmediately(streamName);

            logger.info("Registering callback for {} stream", streamName);

            hotManager.registerCallback(streamName, (price, confirmationTime) -> {
                long firstPriceTime = System.nanoTime();
                logger.info("PUB/SUB TRIGGERED: First {} price received: ${}", config.symbol(), price);
                logger.info("Immediately executing buy/sell orders...");

                NewListingTrader.TradingResult result = new NewListingTrader.TradingResult(config.symbol(), subscribeStartTime);
                result.streamConnectedTime = confirmationTime;
                result.streamConnectionLatency = (confirmationTime - subscribeStartTime) / 1_000_000;
                result.firstPriceLatency = (firstPriceTime - confirmationTime) / 1_000_000;

                executeHotTradingWithPreCreatedTrader(config.symbol(), trader, result);

                logger.info("HOT TRADING COMPLETED - Shutting down connections and exiting...");
                hotManager.stop();
                System.exit(0);
            });

            logger.info("Callback registered - waiting for first {} trade data...", config.symbol());

        } catch (Exception e) {
            logger.error("Hot trading failed for {}: {}", config.symbol(), e.getMessage(), e);
            if (hotManager != null) {
                hotManager.stop();
            }
            System.exit(1);
        }
    }

    /**
     * Execute trading with pre-created trader (saves object creation time)
     * OPTIMIZED: Uses parallel execution and pre-calculated parameters
     */
    public void executeHotTradingWithPreCreatedTrader(String symbol, NewListingTrader trader, NewListingTrader.TradingResult result) {
        try {
            BinanceRestTrader.OrderResponse buyOrder = trader.executeBuyOrder(symbol, result);

            if (buyOrder != null && buyOrder.getExecutedQty() != null) {
                double executedQty = Double.parseDouble(buyOrder.getExecutedQty());
                logger.info("BUY completed in {}ms, qty: {}, immediately executing SELL...",
                    result.buyLatency, executedQty);

                BinanceRestTrader.OrderResponse sellOrder = trader.executeSellOrder(symbol, buyOrder, result);

                result.complete(buyOrder, sellOrder);

                logger.info("SELL completed in {}ms, total execution: {}ms",
                    result.sellLatency, result.getTotalStrategyTime());
            } else {
                logger.error("BUY order failed or returned null executed quantity");
            }

            logTradingResults(result);
            analyzePerformance(result);

        } catch (Exception e) {
            logger.error("Hot trading execution failed for {}: {}", symbol, e.getMessage());
        }
    }

    public void executeParallelTradingWithPreCreatedTrader(String symbol, NewListingTrader trader,
                                                           NewListingTrader.TradingResult result, long scheduledTime) {
        try {
            logger.info("PARALLEL: WS independent, REST sequential (buy→sell)");

            long now = System.nanoTime();
            long delayNs = scheduledTime - now;
            if (delayNs < 0) delayNs = 0;

            if (delayNs > 0) {
                try {
                    long sleepMs = delayNs / 1_000_000;
                    long sleepNs = delayNs % 1_000_000;
                    if (sleepMs > 0 || sleepNs > 0) {
                        Thread.sleep(sleepMs, (int) sleepNs);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            BinanceRestTrader.OrderResponse buyOrder = trader.executeBuyOrder(symbol, result);

            if (buyOrder != null && buyOrder.getExecutedQty() != null) {
                logger.info("BUY completed in {}ms, qty: {}, immediately executing SELL...",
                    result.buyLatency, buyOrder.getExecutedQty());

                BinanceRestTrader.OrderResponse sellOrder = trader.executeSellOrder(symbol, buyOrder, result);
                result.complete(buyOrder, sellOrder);

                logger.info("PARALLEL DONE: Buy={}ms, Sell={}ms, Total={}ms",
                    result.buyLatency, result.sellLatency, result.getTotalStrategyTime());
            } else {
                logger.error("BUY order failed or returned null executed quantity");
            }

            logTradingResults(result);
            analyzePerformance(result);

        } catch (Exception e) {
            logger.error("Parallel failed {}: {}", symbol, e.getMessage(), e);
        }
    }

    /**
     * Execute PARALLEL trading using pre-warmed WebSocket connections
     * WebSocket subscribes at scheduled time
     */
    public void executeParallelTrading(TradingConfig config, HotWebSocketManager hotManager) {

        if (config.scheduledTime() != null) {
            scheduleParallelExecution(config, hotManager);
        } else {
            executeParallelImmediate(config, hotManager);
        }
    }

    private void scheduleParallelExecution(TradingConfig config, HotWebSocketManager hotManager) {
        try {
            ZonedDateTime scheduledTime = parseScheduledTime(config.scheduledTime());
            ZonedDateTime now = ZonedDateTime.now(EUROPE_CENTRAL);

            long delayMillis = java.time.Duration.between(now, scheduledTime).toMillis();

            if (delayMillis <= 0) {
                logger.warn("Scheduled time {} is in the past, executing immediately", config.scheduledTime());
                executeParallelImmediate(config, hotManager);
                return;
            }

            logger.info("PARALLEL TRADING scheduled for {} (in {}ms)", scheduledTime, delayMillis);

            scheduler.schedule(() -> {
                logger.info("EXECUTING PARALLEL TRADING NOW for {}", config.symbol());
                executeParallelImmediate(config, hotManager);
            }, delayMillis, TimeUnit.MILLISECONDS);

        } catch (Exception e) {
            logger.error("Failed to schedule parallel execution: {}", e.getMessage(), e);
            executeParallelImmediate(config, hotManager);
        }
    }

    private void executeParallelImmediate(TradingConfig config, HotWebSocketManager hotManager) {
        try {
            NewListingTrader trader = hotManager.getPreCreatedTrader();

            long tradingStartTime = System.nanoTime();
            NewListingTrader.TradingResult result = new NewListingTrader.TradingResult(config.symbol(), tradingStartTime);

            CompletableFuture<Void> tradingTask = CompletableFuture.runAsync(() -> {
                executeParallelTradingWithPreCreatedTrader(config.symbol(), trader, result, System.nanoTime());
            }, parallelExecutor);

            List<String> tradeDataLog = new ArrayList<>();
            tradeDataLog.add("timestamp_ms,price,quantity");
            long subscribeTime = System.nanoTime();

            hotManager.getWebSocketClient().setTargetSymbol(config.symbol().toUpperCase());
            hotManager.getWebSocketClient().setTradeDataConsumer(tradeData -> {
                long elapsed = (System.nanoTime() - subscribeTime) / 1_000_000;
                if (elapsed <= 2000) {
                    synchronized (tradeDataLog) {
                        tradeDataLog.add(tradeData);
                    }
                }
            });

            String streamName = config.symbol().toLowerCase() + "@trade";
            CompletableFuture.runAsync(() -> {
                try {
                    logger.info("WebSocket MONITORING: Subscribing to {} stream independently", streamName);
                    hotManager.subscribeImmediately(streamName);

                    scheduler.schedule(() -> {
                        writeTradeDataToFile(config.symbol(), tradeDataLog);
                    }, 2100, TimeUnit.MILLISECONDS);

                    logger.info("WebSocket MONITORING: Collecting {} trade data for 2 seconds...", config.symbol());
                } catch (Exception e) {
                    logger.error("WebSocket MONITORING: Failed to subscribe: {}", e.getMessage());
                }
            }, parallelExecutor);

            // Wait for trading to complete
            tradingTask.get();
            Thread.sleep(2500);

            logger.info("PARALLEL TRADING COMPLETED - Shutting down connections and exiting...");
            hotManager.stop();
            System.exit(0);

        } catch (Exception e) {
            logger.error("Parallel trading failed for {}: {}", config.symbol(), e.getMessage(), e);
            if (hotManager != null) {
                hotManager.stop();
            }
            System.exit(1);
        }
    }

    private void writeTradeDataToFile(String symbol, List<String> tradeDataLog) {
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        String filename = String.format("logs/trades_%s_%s.csv", symbol, timestamp);

        try {
            logger.info("Writing {} trade records to file: {}", tradeDataLog.size() - 1, filename);

            try (FileWriter writer = new FileWriter(filename)) {
                for (String line : tradeDataLog) {
                    writer.write(line + "\n");
                }
            }

            logger.info("Trade data written to {}", filename);

        } catch (IOException e) {
            logger.error("Failed to write trade data to file {}: {}", filename, e.getMessage());
        }
    }

    private void logTradingResults(NewListingTrader.TradingResult result) {
        logger.info("TESTNET STRATEGY RESULTS FOR {}", result.symbol);

        if (result.streamConnectionLatency > 0) {
            logger.info("Stream connection latency: {}ms", result.streamConnectionLatency);
        }

        if (result.firstPriceLatency > 0) {
            logger.info("First price latency: {}ms", result.firstPriceLatency);
        }

        if (result.buyOrderTime > 0) {
            logger.info("Buy order latency: {}ms", result.buyLatency);
        } else {
            logger.warn("Buy order was not executed");
        }

        if (result.sellOrderTime > 0) {
            logger.info("Sell order latency: {}ms", result.sellLatency);
        } else {
            logger.warn("Sell order was not executed");
        }

        logger.info("Total strategy time: {}ms", result.getTotalStrategyTime());

        if (result.buyPrice > 0) {
            logger.info("Buy price: {}", result.buyPrice);
        }

        if (result.sellPrice > 0) {
            logger.info("Sell price: {}", result.sellPrice);
            logger.info("Profit: {} ({}%)", result.profit, result.profitPercentage);
        }
    }

    private void analyzePerformance(NewListingTrader.TradingResult result) {
        if (result.getTotalStrategyTime() <= 1000) {
            logger.info("Strategy completed within 1 second");
        } else {
            logger.warn("Strategy took longer than 1 second");
        }

        if (result.firstPriceLatency <= 100) {
            logger.info("Stream latency under 100ms");
        } else {
            logger.warn("Stream latency higher than expected");
        }

        if (result.buyLatency + result.sellLatency <= 100) {
            logger.info("Combined order latency under 100ms");
        } else {
            logger.warn("Order latency higher than expected");
        }
    }

    private ZonedDateTime parseScheduledTime(String scheduledTimeStr) {
        try {
            ZonedDateTime currentTime = ZonedDateTime.now(EUROPE_CENTRAL);

            if (scheduledTimeStr.contains("-")) {
                // Full date format: "2025-09-23 17:00"
                LocalDateTime localDateTime = LocalDateTime.parse(scheduledTimeStr, DATETIME_FORMAT);
                return localDateTime.atZone(EUROPE_CENTRAL);
            } else {
                // Time only format: "17:00" - assume today's date
                LocalDateTime timeOnly = LocalDateTime.parse(scheduledTimeStr, TIME_ONLY_FORMAT);
                LocalDateTime todayWithTime = currentTime.toLocalDate().atTime(timeOnly.toLocalTime());
                ZonedDateTime scheduledTime = todayWithTime.atZone(EUROPE_CENTRAL);

                // If the time is in the past today, schedule for tomorrow
                if (scheduledTime.isBefore(currentTime)) {
                    scheduledTime = scheduledTime.plusDays(1);
                }
                return scheduledTime;
            }
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid time format: " + scheduledTimeStr, e);
        }
    }
}
