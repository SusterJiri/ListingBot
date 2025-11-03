package org.vonlex.trading;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.openssl.PEMParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Low latency Binance REST API trading client with Ed25519 authentication
 */
public class BinanceRestTrader {

    private static final Logger logger = LoggerFactory.getLogger(BinanceRestTrader.class);
    private static final String MAINNET_BASE_URL = "https://api.binance.com";
    private static final String TESTNET_BASE_URL = "https://testnet.binance.vision";
    private static final String ORDER_ENDPOINT = "/api/v3/order";
    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(3000);
    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(1500);

    private final String apiKey;
    private final Ed25519PrivateKeyParameters privateKey;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final boolean isTestnet;
    private final ThreadLocal<Ed25519Signer> signerThreadLocal;

    public BinanceRestTrader(String apiKey, boolean useTestnet, String privateKeyPath) {
        this.apiKey = apiKey;
        this.isTestnet = useTestnet;
        this.baseUrl = useTestnet ? TESTNET_BASE_URL : MAINNET_BASE_URL;
        this.privateKey = loadPrivateKey(privateKeyPath);
        this.httpClient = createHttpClient();
        this.objectMapper = new ObjectMapper();
        ExecutorService tradingExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.signerThreadLocal = ThreadLocal.withInitial(() -> {
            Ed25519Signer signer = new Ed25519Signer();
            signer.init(true, privateKey);
            return signer;
        });

        logger.info("REST trader ready for {}", useTestnet ? "TESTNET" : "MAINNET");

        CompletableFuture.runAsync(() -> {
            try {
                Ed25519Signer warmupSigner = signerThreadLocal.get();
                warmupSigner.reset();
                warmupSigner.update("warmup".getBytes(StandardCharsets.US_ASCII), 0, 6);
                warmupSigner.generateSignature();
                logger.debug("Pre-warmed trading executor and signer");
            } catch (Exception e) {
                logger.warn("Pre-warm failed (non-critical): {}", e.getMessage());
            }
        }, tradingExecutor).join();
    }

    public OrderResponse marketBuy(String symbol, double quoteAmount) {
        return executeOrder(symbol.toUpperCase(), "BUY", "type=MARKET&quoteOrderQty=" + formatDecimal(quoteAmount));
    }

    public OrderResponse marketSell(String symbol, double quantity) {
        return executeOrder(symbol.toUpperCase(), "SELL", "type=MARKET&quantity=" + formatDecimal(quantity));
    }

    private OrderResponse executeOrder(String symbol, String side, String orderParams) {
        try {
            long timestamp = System.currentTimeMillis();
            String queryString = "symbol=" + symbol + "&side=" + side + "&" + orderParams + "&timestamp=" + timestamp;

            long signingStart = System.nanoTime();
            String signature = signRequest(queryString);
            long signingTime = (System.nanoTime() - signingStart) / 1_000_000;

            logger.info("Placing {} {} on {} (scheduling: 0ms, signing: {}ms)",
                    side, symbol, isTestnet ? "TESTNET" : "MAINNET", signingTime);

            String fullQuery = queryString + "&signature=" + signature;
            logger.info("Full query: {}", fullQuery);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + ORDER_ENDPOINT + "?" + fullQuery))
                    .header("X-MBX-APIKEY", apiKey)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .timeout(REQUEST_TIMEOUT)
                    .build();

            long startTime = System.nanoTime();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());
            long latency = (System.nanoTime() - startTime) / 1_000_000;

            logger.info("Response in {}ms - Status: {}", latency, response.statusCode());

            if (response.statusCode() == 200) {
                long parseStart = System.nanoTime();
                OrderResponse orderResponse = parseResponse(response.body());
                long parseTime = (System.nanoTime() - parseStart) / 1_000_000;

                orderResponse.setLatencyMs(latency);
                logger.info("JSON parsed in {}ms", parseTime);
                return orderResponse;
            } else {
                String errorMsg = String.format("Order failed for %s: %d - %s",
                        symbol, response.statusCode(), response.body());
                logger.error(errorMsg);
                throw new RuntimeException(errorMsg);
            }
        } catch (Exception e) {
            logger.error("Exception placing {} order for {}: {}", side, symbol, e.getMessage());
            throw new RuntimeException(e);
        }
    }

    private OrderResponse parseResponse(String json) {
        OrderResponse response = new OrderResponse();

        response.setSymbol(extractJsonField(json, "symbol"));
        response.setExecutedQty(extractJsonField(json, "executedQty"));
        response.setCummulativeQuoteQty(extractJsonField(json, "cummulativeQuoteQty"));
        response.setSide(extractJsonField(json, "side"));
        response.setStatus(extractJsonField(json, "status"));

        return response;
    }

    private String extractJsonField(String json, String fieldName) {
        String searchPattern = "\"" + fieldName + "\":\"";
        int startIndex = json.indexOf(searchPattern);
        if (startIndex == -1) return "";

        startIndex += searchPattern.length();
        int endIndex = json.indexOf("\"", startIndex);
        if (endIndex == -1) return "";

        return json.substring(startIndex, endIndex);
    }

    private String signRequest(String payload) {
        try {
            Ed25519Signer signer = signerThreadLocal.get();
            signer.reset();

            byte[] payloadBytes = payload.getBytes(StandardCharsets.US_ASCII);
            signer.update(payloadBytes, 0, payloadBytes.length);
            byte[] signature = signer.generateSignature();

            return Base64.getEncoder().encodeToString(signature);
        } catch (Exception e) {
            logger.error("Failed to sign request: {}", e.getMessage());
            throw new RuntimeException("Failed to sign request", e);
        }
    }

    private HttpClient createHttpClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(CONNECTION_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private Ed25519PrivateKeyParameters loadPrivateKey(String privateKeyPath) {
        try {
            String keyContent = Files.readString(Paths.get(privateKeyPath != null ? privateKeyPath :
                    "/Users/jirisuster/Desktop/code/sbe_fun/keys/main/Private_key.pem"));

            try (PEMParser pemParser = new PEMParser(new StringReader(keyContent))) {
                Object pemObject = pemParser.readObject();

                switch (pemObject) {
                    case org.bouncycastle.openssl.PEMKeyPair keyPair -> {

                        byte[] rawKeyBytes = keyPair.getPrivateKeyInfo().getPrivateKey().getOctets();

                        org.bouncycastle.asn1.ASN1OctetString octetString =
                                org.bouncycastle.asn1.ASN1OctetString.getInstance(rawKeyBytes);
                        byte[] actualPrivateKey = octetString.getOctets();

                        logger.info("Successfully loaded Ed25519 private key from PEMKeyPair, raw key length: {} bytes", actualPrivateKey.length);
                        return new Ed25519PrivateKeyParameters(actualPrivateKey, 0);
                    }
                    case org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo pkcs8EncryptedPrivateKeyInfo ->
                            throw new RuntimeException("Encrypted keys not supported - use unencrypted key");
                    case org.bouncycastle.asn1.pkcs.PrivateKeyInfo keyInfo -> {

                        byte[] rawKeyBytes = keyInfo.getPrivateKey().getOctets();

                        org.bouncycastle.asn1.ASN1OctetString octetString =
                                org.bouncycastle.asn1.ASN1OctetString.getInstance(rawKeyBytes);
                        byte[] actualPrivateKey = octetString.getOctets();

                        return new Ed25519PrivateKeyParameters(actualPrivateKey, 0);
                    }
                    default -> throw new RuntimeException("Unsupported key format: " + pemObject.getClass().getName());
                }
            }
        } catch (Exception e) {
            logger.error("Failed to load private key: {}", e.getMessage());
            throw new RuntimeException("Could not load Ed25519 private key", e);
        }
    }

    private String formatDecimal(double value) {
        // Avoid BigDecimal; produce plain decimal without scientific notation.
        if (value == 0.0) return "0";
        // Whole number fast path
        if (value == (long) value) return Long.toString((long) value);

        String s = Double.toString(value); // may contain 'E'
        int ePos = s.indexOf('E');
        if (ePos >= 0) {
            boolean neg = s.charAt(0) == '-';
            int mantissaStart = neg ? 1 : 0;
            String mantissa = s.substring(mantissaStart, ePos); // e.g. 5.0 or 1.2345
            int exp = Integer.parseInt(s.substring(ePos + 1)); // may be negative
            int dotPos = mantissa.indexOf('.');
            String digits = dotPos >= 0 ? mantissa.replace(".", "") : mantissa;
            int intDigits = dotPos >= 0 ? dotPos : mantissa.length();
            StringBuilder out = new StringBuilder(digits.length() + Math.abs(exp) + 4);
            if (neg) out.append('-');
            if (exp >= 0) {
                int newPoint = intDigits + exp;
                if (newPoint >= digits.length()) {
                    out.append(digits);
                    for (int i = digits.length(); i < newPoint; i++) out.append('0');
                } else {
                    out.append(digits, 0, newPoint).append('.').append(digits.substring(newPoint));
                }
            } else { // negative exponent
                int shiftLeft = -exp;
                if (shiftLeft >= intDigits) {
                    out.append('0').append('.');
                    for (int i = 0; i < (shiftLeft - intDigits); i++) out.append('0');
                    out.append(digits);
                } else {
                    int point = intDigits - shiftLeft;
                    out.append(digits, 0, point).append('.').append(digits.substring(point));
                }
            }
            s = out.toString();
        }
        // Trim trailing zeros after decimal
        int dot = s.indexOf('.');
        if (dot >= 0) {
            int end = s.length();
            while (end > dot + 1 && s.charAt(end - 1) == '0') end--;
            if (end == dot + 1) end = dot; // remove lone decimal point
            s = s.substring(0, end);
        }
        // Enforce Binance length constraints (prevent excessive digits)
        dot = s.indexOf('.');
        if (dot >= 0) {
            String intPart = s.substring(0, dot);
            String fracPart = s.substring(dot + 1);
            if (intPart.length() > 20) intPart = intPart.substring(0, 20);
            if (fracPart.length() > 20) fracPart = fracPart.substring(0, 20);
            s = fracPart.isEmpty() ? intPart : intPart + '.' + fracPart;
        } else if (s.length() > 20) {
            s = s.substring(0, 20);
        }
        return s;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class OrderResponse {
        private String symbol;
        private String orderId;
        private String orderListId;
        private String clientOrderId;
        private String transactTime;
        private String price;
        private String origQty;
        private String status;
        private String timeInForce;
        private String side;
        private String type;
        private String executedQty;
        private String cummulativeQuoteQty;
        private String workingTime;
        private String selfTradePreventionMode;
        private long latencyMs;

        // Essential getters used by the trading logic
        public String getSymbol() { return symbol; }
        public String getExecutedQty() { return executedQty; }
        public String getCummulativeQuoteQty() { return cummulativeQuoteQty; }

        // All setters required for Jackson deserialization
        public void setSymbol(String symbol) { this.symbol = symbol; }
        public void setOrderId(String orderId) { this.orderId = orderId; }
        public void setOrderListId(String orderListId) { this.orderListId = orderListId; }
        public void setClientOrderId(String clientOrderId) { this.clientOrderId = clientOrderId; }
        public void setTransactTime(String transactTime) { this.transactTime = transactTime; }
        public void setPrice(String price) { this.price = price; }
        public void setOrigQty(String origQty) { this.origQty = origQty; }
        public void setStatus(String status) { this.status = status; }
        public void setTimeInForce(String timeInForce) { this.timeInForce = timeInForce; }
        public void setSide(String side) { this.side = side; }
        public void setType(String type) { this.type = type; }
        public void setExecutedQty(String executedQty) { this.executedQty = executedQty; }
        public void setCummulativeQuoteQty(String cummulativeQuoteQty) { this.cummulativeQuoteQty = cummulativeQuoteQty; }
        public void setWorkingTime(String workingTime) { this.workingTime = workingTime; }
        public void setSelfTradePreventionMode(String selfTradePreventionMode) { this.selfTradePreventionMode = selfTradePreventionMode; }
        public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }

        @Override
        public String toString() {
            return String.format("Order[%s %s %s, executed=%s, latency=%dms]",
                    symbol, side, status, executedQty, latencyMs);
        }
    }
}
