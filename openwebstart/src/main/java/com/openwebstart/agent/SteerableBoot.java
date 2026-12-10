package com.openwebstart.agent;

import net.sourceforge.jnlp.runtime.Boot;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Entry point wrapper used when steering is enabled (--steer-port / OWS_STEER_PORT).
 * Starts the in-process {@link OwsSteeringServer} inside the JNLP application's JVM
 * before delegating to IcedTea-Web's {@link Boot#main(String[])}.
 */
public final class SteerableBoot {

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private SteerableBoot() {
    }

    public static void main(final String[] args) {
        final String portProp = System.getProperty(AgentConfig.PROP_STEER_PORT);
        if (portProp != null && !portProp.trim().isEmpty()) {
            final int port = Integer.parseInt(portProp.trim());
            final String bind = System.getProperty(AgentConfig.PROP_STEER_BIND, "127.0.0.1");
            final String token = System.getProperty(AgentConfig.PROP_STEER_TOKEN);
            final String artifacts = System.getProperty(AgentConfig.PROP_STEER_ARTIFACTS);
            final Path artifactsDir = (artifacts != null && !artifacts.trim().isEmpty())
                    ? Paths.get(artifacts.trim())
                    : null;
            startSteeringOnce(bind, port, token, artifactsDir, null);
        }

        Boot.main(args);
    }

    public static void startSteeringOnce(
            final String bind,
            final int port,
            final String token,
            final Path artifactsDir,
            final String statusFileOverride
    ) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            final OwsSteeringServer server = new OwsSteeringServer(bind, port, token, artifactsDir);
            server.start();
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    server.stop();
                }
            }, "ows-steering-cleanup"));

            final Map<String, Object> ready = new LinkedHashMap<>();
            ready.put("state", "steering_ready");
            ready.put("steer_bind", bind);
            ready.put("steer_port", server.getBoundPort());
            ready.put("steer_url", server.getBaseUrl());
            AgentEvents.emit("steering_ready", ready);
            AgentEvents.writeStatusFile(statusFileOverride, ready);
        } catch (Exception e) {
            STARTED.set(false);
            System.err.println("[OWS-AGENT] Failed to start steering server: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(2);
        }
    }
}
