package com.openwebstart.agent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Embedded HTTP steering server hosted inside the Stage 2 JNLP application JVM.
 *
 * Endpoints:
 *   GET  /health            - liveness & mode metadata (FormPath compatible)
 *   GET  /v1/windows        - list all AWT/Swing windows and session health
 *   GET  /v1/tree           - dump accessible/Swing component tree (?window=&maxDepth=)
 *   GET  /v1/screenshot     - capture window PNG directly (?window=)
 *   POST /v1/action         - execute FormPath semantic action (focus/fill/click/assert/checkpoint/...)
 *   POST /v1/shutdown       - gracefully terminate the JNLP JVM
 */
public final class OwsSteeringServer {

    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final String bindHost;
    private final int requestedPort;
    private final String bearerToken;
    private final SwingDriver driver;
    private HttpServer server;
    private ExecutorService executor;

    public OwsSteeringServer(final String bindHost, final int port, final String bearerToken, final Path artifactsDir) {
        this.bindHost = (bindHost == null || bindHost.trim().isEmpty()) ? "127.0.0.1" : bindHost.trim();
        this.requestedPort = port;
        this.bearerToken = (bearerToken == null || bearerToken.trim().isEmpty()) ? null : bearerToken.trim();
        if (!AgentConfig.isLoopback(this.bindHost) && this.bearerToken == null) {
            throw new IllegalArgumentException("Bearer token is required when binding steering server beyond loopback");
        }
        this.driver = new SwingDriver(artifactsDir);
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(bindHost, requestedPort), 0);
        executor = Executors.newCachedThreadPool(new ThreadFactory() {
            @Override
            public Thread newThread(final Runnable r) {
                final Thread t = new Thread(r, "ows-steering-http");
                t.setDaemon(true);
                return t;
            }
        });
        server.setExecutor(executor);
        server.createContext("/health", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleHealth(exchange);
            }
        });
        server.createContext("/v1/windows", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleWindows(exchange);
            }
        });
        server.createContext("/v1/tree", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleTree(exchange);
            }
        });
        server.createContext("/v1/screenshot", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleScreenshot(exchange);
            }
        });
        server.createContext("/v1/action", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleAction(exchange);
            }
        });
        server.createContext("/v1/shutdown", new HttpHandler() {
            @Override
            public void handle(final HttpExchange exchange) throws IOException {
                handleShutdown(exchange);
            }
        });
        server.start();
    }

    public int getBoundPort() {
        return server != null ? server.getAddress().getPort() : requestedPort;
    }

    public String getBaseUrl() {
        return "http://" + bindHost + ":" + getBoundPort();
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private boolean checkAuth(final HttpExchange exchange) throws IOException {
        if (bearerToken == null) {
            return true;
        }
        final String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (("Bearer " + bearerToken).equals(header)) {
            return true;
        }
        sendError(exchange, 401, "Unauthorized");
        return false;
    }

    private void handleHealth(final HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("mode", "ows-agent");
        body.put("version", 1);
        body.put("steer_url", getBaseUrl());
        try {
            body.put("window_count", driver.listWindows().size());
        } catch (Exception ignored) {
            body.put("window_count", 0);
        }
        sendJson(exchange, 200, body);
    }

    private void handleWindows(final HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        try {
            final Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("windows", driver.listWindows());
            sendJson(exchange, 200, body);
        } catch (Exception e) {
            sendError(exchange, 500, messageOf(e));
        }
    }

    private void handleTree(final HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        try {
            final Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            final String window = query.get("window");
            int maxDepth = 16;
            if (query.containsKey("maxDepth")) {
                maxDepth = Integer.parseInt(query.get("maxDepth"));
            }
            sendJson(exchange, 200, driver.dumpTree(window, maxDepth));
        } catch (IllegalArgumentException e) {
            sendError(exchange, 400, messageOf(e));
        } catch (Exception e) {
            sendError(exchange, 500, messageOf(e));
        }
    }

    private void handleScreenshot(final HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        try {
            final Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            final byte[] png = driver.captureScreenshotPng(query.get("window"));
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        } catch (IllegalStateException e) {
            sendError(exchange, 404, messageOf(e));
        } catch (Exception e) {
            sendError(exchange, 500, messageOf(e));
        }
    }

    @SuppressWarnings("unchecked")
    private void handleAction(final HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        try {
            final String raw = readBodyUtf8(exchange.getRequestBody());
            final Map<String, Object> request = GSON.fromJson(raw, LinkedHashMap.class);
            if (request == null) {
                throw new IllegalArgumentException("Request body must be a JSON object");
            }
            final Map<String, Object> result = driver.executeAction(request);
            sendJson(exchange, 200, result);
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendError(exchange, 400, messageOf(e));
        } catch (Exception e) {
            sendError(exchange, 500, messageOf(e));
        }
    }

    private void handleShutdown(final HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method not allowed");
            return;
        }
        if (!checkAuth(exchange)) {
            return;
        }
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("shutting_down", true);
        sendJson(exchange, 200, body);
        final Thread stopper = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException ignored) {
                    // ignore
                }
                stop();
                System.exit(0);
            }
        }, "ows-steering-shutdown");
        stopper.setDaemon(true);
        stopper.start();
    }

    private static void sendJson(final HttpExchange exchange, final int status, final Map<String, Object> body) throws IOException {
        final byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void sendError(final HttpExchange exchange, final int status, final String message) throws IOException {
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", message);
        sendJson(exchange, status, body);
    }

    private static String readBodyUtf8(final InputStream in) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buf = new byte[4096];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > MAX_BODY_BYTES) {
                throw new IllegalArgumentException("Request body exceeds " + MAX_BODY_BYTES + " bytes");
            }
            out.write(buf, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(final String rawQuery) {
        final Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            final int idx = pair.indexOf('=');
            try {
                if (idx >= 0) {
                    params.put(
                            URLDecoder.decode(pair.substring(0, idx), "UTF-8"),
                            URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    );
                } else {
                    params.put(URLDecoder.decode(pair, "UTF-8"), "");
                }
            } catch (UnsupportedEncodingException ignored) {
                // UTF-8 is always supported
            }
        }
        return params;
    }

    private static String messageOf(final Exception e) {
        return e.getMessage() != null && !e.getMessage().isEmpty()
                ? e.getMessage()
                : e.getClass().getSimpleName();
    }
}
