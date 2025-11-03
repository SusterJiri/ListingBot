package org.vonlex;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vonlex.strategies.BinanceSbeClient;
import org.vonlex.strategies.TradingOrchestrator;
import org.vonlex.trading.TradingConfig;
import org.vonlex.websocket.HotWebSocketManager;

import java.util.concurrent.CompletableFuture;

public class TradingBot {

    private static final Logger logger = LoggerFactory.getLogger(TradingBot.class);
    private HotWebSocketManager hotManager;

    static void main(String[] args) {
        TradingBot bot = new TradingBot();
        bot.run(args);
    }

    public void run(String[] args) {
        TradingConfig config = getTradingConfig(args);

        logger.info("Starting Trading Bot in {} mode", config.mode());

        // Add shutdown hook to cleanup hot connections
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (hotManager != null) {
                logger.info("Shutting down hot WebSocket connections...");
                hotManager.stop();
            }
        }));

        try {
            switch (config.mode()) {
                case "TEST" -> runTestMode(config);
                case "HOT" -> runHotMode(config);
                case "PARALLEL" -> runParallelMode(config);
                case "SBE" -> runSbeMode(config);
                default -> {
                    logger.error("Invalid mode: {}. Valid modes are: TEST, HOT, PARALLEL, SBE", config.mode());
                    showUsage();
                    System.exit(1);
                }
            }
        } catch (Exception e) {
            logger.error("Trading Bot failed in {} mode: {}", config.mode(), e.getMessage(), e);
            System.exit(1);
        }
    }

    private TradingConfig getTradingConfig(String[] args) {
        TradingConfig.Builder configBuilder = TradingConfig.builder();

        // Parse named parameters
        for (String arg : args) {
            if (arg.startsWith("mode=")) {
                configBuilder.mode(arg.substring(5).toUpperCase());
            } else if (arg.startsWith("symbol=")) {
                configBuilder.symbol(arg.substring(7));
            } else if (arg.startsWith("date=")) {
                configBuilder.scheduledTime(arg.substring(5));
            } else if (arg.startsWith("testnet=")) {
                configBuilder.isTestnet(Boolean.parseBoolean(arg.substring(8)));
            } else if (arg.startsWith("key=")) {
                configBuilder.apiKey(arg.substring(4));
            } else if (arg.startsWith("privateKey=")) {
                configBuilder.privateKeyValue(arg.substring(11));
            }
        }

        return configBuilder.build().withDefaults();
    }

    private void runTestMode(TradingConfig config) {
        logger.info("=== TESTNET MODE ===");
        logger.info("Safe testing environment - no real money at risk");

        TradingOrchestrator trader = new TradingOrchestrator();
        trader.executeTrading(config);
    }

    private void runHotMode(TradingConfig config) {
        logger.info("=== HOT WEBSOCKET MODE ===");
        logger.info("Starting hot WebSocket connections with BTCUSDT warmup...");

        if ((config.symbol() == null) || config.scheduledTime() == null) {
            logger.error("Symbol and scheduledTime are required for HOT mode");
            showUsage();
            System.exit(1);
        }
        if (config.apiKey() == null || config.privateKeyValue() == null) {
            logger.error("API key and private key are required for HOT mode");
            showUsage();
            System.exit(1);
        }
        try {
            hotManager = new HotWebSocketManager(
                config.isTestnet(),
                config.apiKey(),
                config.privateKeyValue()
            );
            CompletableFuture<Boolean> startFuture = hotManager.start();
            boolean started = startFuture.get();
            if (!started) {
                logger.error("Failed to start hot WebSocket manager");
                System.exit(1);
            }
            logger.info("Adding trading pair {} for scheduled execution at {}", config.symbol(), config.scheduledTime());
            runHotTradingWithSchedule(config);
        } catch (Exception e) {
            logger.error("Hot mode failed: {}", e.getMessage(), e);
            if (hotManager != null) {
                hotManager.stop();
            }
            throw new RuntimeException(e);
        }
    }

    private void runHotTradingWithSchedule(TradingConfig config) {
        logger.info("Scheduling hot trading for {} at {}", config.symbol(), config.scheduledTime());
        try {
            TradingOrchestrator trader = new TradingOrchestrator();
            trader.executeHotTrading(config, hotManager);
        } catch (Exception e) {
            logger.error("Failed to setup hot trading for {}", config.symbol(), e);
        }
    }

    private void runSbeMode(TradingConfig config) {
        logger.info("=== SBE STREAM MONITORING MODE ===");
        logger.info("Starting Binance SBE stream monitoring...");
        try {
            BinanceSbeClient sbeClient = new BinanceSbeClient();
            sbeClient.startSbeStream(config.apiKey());
        } catch (Exception e) {
            logger.error("SBE stream failed: {}", e.getMessage(), e);
            throw new RuntimeException(e);
        }
    }

    private void runParallelMode(TradingConfig config) {
        logger.info("=== PARALLEL TRADING MODE ===");

        if ((config.symbol() == null) || config.scheduledTime() == null) {
            logger.error("Symbol and scheduledTime are required for PARALLEL mode");
            showUsage();
            System.exit(1);
        }
        if (config.apiKey() == null || config.privateKeyValue() == null) {
            logger.error("API key and private key are required for PARALLEL mode");
            showUsage();
            System.exit(1);
        }

        try {
            hotManager = new HotWebSocketManager(
                config.isTestnet(),
                config.apiKey(),
                config.privateKeyValue()
            );
            CompletableFuture<Boolean> startFuture = hotManager.start();
            boolean started = startFuture.get();
            if (!started) {
                logger.error("Failed to start hot WebSocket manager");
                System.exit(1);
            }
            logger.info("Hot connections ready - launching parallel trading for {} at {}",
                config.symbol(), config.scheduledTime());
            runParallelTradingWithSchedule(config);
        } catch (Exception e) {
            logger.error("Parallel mode failed: {}", e.getMessage(), e);
            if (hotManager != null) {
                hotManager.stop();
            }
            throw new RuntimeException(e);
        }
    }

    private void runParallelTradingWithSchedule(TradingConfig config) {
        logger.info("Scheduling parallel trading for {} at {}", config.symbol(), config.scheduledTime());
        try {
            TradingOrchestrator trader = new TradingOrchestrator();
            trader.executeParallelTrading(config, hotManager);
        } catch (Exception e) {
            logger.error("Failed to setup parallel trading for {}", config.symbol(), e);
        }
    }

    private void showUsage() {
        logger.info("TRADING BOT USAGE:");
        logger.info("  mode=TEST symbol=BTCUSDT date=\"2025-09-23 17:00\" testnet=true key=YOUR_API_KEY privateKey=YOUR_PRIVATE_KEY    # Safe testnet trading");
        logger.info("  mode=HOT symbol=NEWCOIN date=\"2025-09-23 17:00\" testnet=true key=YOUR_API_KEY privateKey=YOUR_PRIVATE_KEY    # Hot WebSocket connections + trading");
        logger.info("  mode=PARALLEL symbol=NEWCOIN date=\"2025-09-23 17:00\" testnet=true key=YOUR_API_KEY privateKey=YOUR_PRIVATE_KEY    # Parallel websocket and trading");
        logger.info("  mode=SBE key=YOUR_API_KEY                                 # Monitor SBE stream");
        logger.info("");
        logger.info("  Optional parameters:");
        logger.info("    symbol=COINUSDT     # Trading pair (default: BTCUSDT)");
        logger.info("    date=17:00          # Time today or full date");
        logger.info("    date=\"2025-09-23 17:00\"  # Specific date and time");
        logger.info("    testnet=true/false  # Use testnet or mainnet");
        logger.info("    key=YOUR_API_KEY    # Binance API key");
        logger.info("    privateKey=YOUR_PRIVATE_KEY    # Ed25519 private key value");
        logger.info("");
    }
}
