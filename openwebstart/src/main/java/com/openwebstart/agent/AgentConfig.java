package com.openwebstart.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Configuration for agentic / steerable OpenWebStart launches.
 *
 * Parses OWS-specific CLI flags (stripping them before forwarding remaining
 * arguments to IcedTea-Web) and merges them with environment variables.
 */
public final class AgentConfig {

    public static final String ENV_AGENT_MODE = "OWS_AGENT_MODE";
    public static final String ENV_JVM_PATH = "OWS_JVM_PATH";
    public static final String ENV_JAVAAGENT = "OWS_JAVAAGENT";
    public static final String ENV_EXTRA_VM_ARGS = "OWS_EXTRA_VM_ARGS";
    public static final String ENV_STEER_PORT = "OWS_STEER_PORT";
    public static final String ENV_STEER_BIND = "OWS_STEER_BIND";
    public static final String ENV_STEER_TOKEN = "OWS_STEER_TOKEN";
    public static final String ENV_STEER_ARTIFACTS = "OWS_STEER_ARTIFACTS";
    public static final String ENV_JSON_EVENTS = "OWS_JSON_EVENTS";
    public static final String ENV_STATUS_FILE = "OWS_STATUS_FILE";
    public static final String ENV_DRY_RUN = "OWS_DRY_RUN";
    public static final String ENV_TRUST_ALL = "OWS_TRUST_ALL";
    public static final String ENV_NO_SPLASH = "OWS_NO_SPLASH";

    public static final String PROP_AGENT_MODE = "ows.agent.mode";
    public static final String PROP_STEER_PORT = "ows.steer.port";
    public static final String PROP_STEER_BIND = "ows.steer.bind";
    public static final String PROP_STEER_TOKEN = "ows.steer.token";
    public static final String PROP_STEER_ARTIFACTS = "ows.steer.artifacts";
    public static final String PROP_STATUS_FILE = "ows.agent.statusFile";
    public static final String PROP_JSON_EVENTS = "ows.agent.jsonEvents";

    private static volatile AgentConfig CURRENT = fromEnvOnly(System.getenv());

    private final boolean agentMode;
    private final boolean dryRun;
    private final boolean jsonEvents;
    private final boolean trustAll;
    private final boolean noSplash;
    private final String jvmPath;
    private final List<String> javaAgents;
    private final List<String> extraVmArgs;
    private final Integer steerPort;
    private final String steerBind;
    private final String steerToken;
    private final String steerArtifacts;
    private final String statusFile;
    private final List<String> forwardedArgs;

    private AgentConfig(
            final boolean agentMode,
            final boolean dryRun,
            final boolean jsonEvents,
            final boolean trustAll,
            final boolean noSplash,
            final String jvmPath,
            final List<String> javaAgents,
            final List<String> extraVmArgs,
            final Integer steerPort,
            final String steerBind,
            final String steerToken,
            final String steerArtifacts,
            final String statusFile,
            final List<String> forwardedArgs
    ) {
        this.agentMode = agentMode;
        this.dryRun = dryRun;
        this.jsonEvents = jsonEvents;
        this.trustAll = trustAll;
        this.noSplash = noSplash;
        this.jvmPath = jvmPath;
        this.javaAgents = Collections.unmodifiableList(new ArrayList<>(javaAgents));
        this.extraVmArgs = Collections.unmodifiableList(new ArrayList<>(extraVmArgs));
        this.steerPort = steerPort;
        this.steerBind = steerBind;
        this.steerToken = steerToken;
        this.steerArtifacts = steerArtifacts;
        this.statusFile = statusFile;
        this.forwardedArgs = Collections.unmodifiableList(new ArrayList<>(forwardedArgs));
    }

    public static AgentConfig getCurrent() {
        return CURRENT;
    }

    public static void setCurrent(final AgentConfig config) {
        CURRENT = config != null ? config : fromEnvOnly(System.getenv());
    }

    public static boolean isAgentMode() {
        return CURRENT.agentMode
                || Boolean.parseBoolean(System.getProperty(PROP_AGENT_MODE, "false"));
    }

    public static AgentConfig fromEnvOnly(final Map<String, String> env) {
        return parse(new String[0], env);
    }

    public static AgentConfig parseAndActivate(final String[] args) {
        final AgentConfig config = parse(args, System.getenv());
        setCurrent(config);
        return config;
    }

    public static AgentConfig parse(final String[] args, final Map<String, String> env) {
        boolean agentMode = parseBool(env.get(ENV_AGENT_MODE))
                || Boolean.parseBoolean(System.getProperty(PROP_AGENT_MODE, "false"));
        boolean dryRun = parseBool(env.get(ENV_DRY_RUN));
        boolean jsonEvents = parseBool(env.get(ENV_JSON_EVENTS))
                || Boolean.parseBoolean(System.getProperty(PROP_JSON_EVENTS, "false"));
        boolean trustAll = parseBool(env.get(ENV_TRUST_ALL));
        boolean noSplash = parseBool(env.get(ENV_NO_SPLASH));
        String jvmPath = trimToNull(env.get(ENV_JVM_PATH));
        String steerBind = trimToNull(env.get(ENV_STEER_BIND));
        if (steerBind == null) {
            steerBind = "127.0.0.1";
        }
        String steerToken = trimToNull(env.get(ENV_STEER_TOKEN));
        String steerArtifacts = trimToNull(env.get(ENV_STEER_ARTIFACTS));
        String statusFile = trimToNull(env.get(ENV_STATUS_FILE));
        Integer steerPort = parseOptionalInt(env.get(ENV_STEER_PORT), ENV_STEER_PORT);

        final List<String> javaAgents = new ArrayList<>();
        final String envAgents = trimToNull(env.get(ENV_JAVAAGENT));
        if (envAgents != null) {
            for (String part : envAgents.split(",")) {
                final String trimmed = trimToNull(part);
                if (trimmed != null) {
                    javaAgents.add(trimmed);
                }
            }
        }

        final List<String> extraVmArgs = new ArrayList<>();
        final String envVmArgs = trimToNull(env.get(ENV_EXTRA_VM_ARGS));
        if (envVmArgs != null) {
            extraVmArgs.addAll(splitWhitespaceAware(envVmArgs));
        }

        final List<String> forwarded = new ArrayList<>();
        final String[] safeArgs = args == null ? new String[0] : args;
        for (int i = 0; i < safeArgs.length; i++) {
            final String arg = safeArgs[i];
            if (arg == null) {
                continue;
            }
            if ("--agent-mode".equals(arg) || "--non-interactive".equals(arg)) {
                agentMode = true;
            } else if ("--dry-run".equals(arg)) {
                dryRun = true;
                agentMode = true;
            } else if ("--json-events".equals(arg)) {
                jsonEvents = true;
            } else if ("--trust-all".equals(arg)) {
                trustAll = true;
            } else if ("--no-splash".equals(arg)) {
                noSplash = true;
            } else if ("--jvm-path".equals(arg)) {
                jvmPath = requireNext(safeArgs, ++i, "--jvm-path");
            } else if (arg.startsWith("--jvm-path=")) {
                jvmPath = trimToNull(arg.substring("--jvm-path=".length()));
            } else if ("--javaagent".equals(arg)) {
                javaAgents.add(requireNext(safeArgs, ++i, "--javaagent"));
            } else if (arg.startsWith("--javaagent=")) {
                final String val = trimToNull(arg.substring("--javaagent=".length()));
                if (val != null) {
                    javaAgents.add(val);
                }
            } else if ("--vm-arg".equals(arg)) {
                extraVmArgs.add(requireNext(safeArgs, ++i, "--vm-arg"));
            } else if (arg.startsWith("--vm-arg=")) {
                final String val = trimToNull(arg.substring("--vm-arg=".length()));
                if (val != null) {
                    extraVmArgs.add(val);
                }
            } else if ("--steer-port".equals(arg)) {
                steerPort = parseOptionalInt(requireNext(safeArgs, ++i, "--steer-port"), "--steer-port");
            } else if (arg.startsWith("--steer-port=")) {
                steerPort = parseOptionalInt(arg.substring("--steer-port=".length()), "--steer-port");
            } else if ("--steer-bind".equals(arg)) {
                steerBind = requireNext(safeArgs, ++i, "--steer-bind");
            } else if (arg.startsWith("--steer-bind=")) {
                steerBind = trimToNull(arg.substring("--steer-bind=".length()));
            } else if ("--steer-token".equals(arg)) {
                steerToken = requireNext(safeArgs, ++i, "--steer-token");
            } else if (arg.startsWith("--steer-token=")) {
                steerToken = trimToNull(arg.substring("--steer-token=".length()));
            } else if ("--steer-artifacts".equals(arg)) {
                steerArtifacts = requireNext(safeArgs, ++i, "--steer-artifacts");
            } else if (arg.startsWith("--steer-artifacts=")) {
                steerArtifacts = trimToNull(arg.substring("--steer-artifacts=".length()));
            } else if ("--status-file".equals(arg)) {
                statusFile = requireNext(safeArgs, ++i, "--status-file");
            } else if (arg.startsWith("--status-file=")) {
                statusFile = trimToNull(arg.substring("--status-file=".length()));
            } else {
                forwarded.add(arg);
            }
        }

        if (trustAll && !forwarded.contains("-Xtrustall")) {
            forwarded.add(0, "-Xtrustall");
        }
        if ((noSplash || agentMode) && !forwarded.contains("-Xnosplash")) {
            forwarded.add(0, "-Xnosplash");
        }

        if (steerBind == null) {
            steerBind = "127.0.0.1";
        }
        if (steerPort != null && !isLoopback(steerBind) && steerToken == null) {
            throw new IllegalArgumentException(
                    "Binding steering server to non-loopback address '" + steerBind + "' requires --steer-token / " + ENV_STEER_TOKEN
            );
        }

        return new AgentConfig(
                agentMode,
                dryRun,
                jsonEvents,
                trustAll,
                noSplash,
                jvmPath,
                javaAgents,
                extraVmArgs,
                steerPort,
                steerBind,
                steerToken,
                steerArtifacts,
                statusFile,
                forwarded
        );
    }

    public static boolean hasDirectCliLaunchTarget(final String[] args) {
        if (args == null || args.length == 0) {
            return false;
        }
        for (String arg : args) {
            if (arg == null) {
                continue;
            }
            if ("--agent-mode".equals(arg)
                    || "--non-interactive".equals(arg)
                    || "--dry-run".equals(arg)
                    || "--steer-port".equals(arg)
                    || arg.startsWith("--steer-port=")
                    || arg.endsWith(".jnlp")
                    || arg.startsWith("http://")
                    || arg.startsWith("https://")
                    || arg.startsWith("file:")) {
                return true;
            }
        }
        return false;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isJsonEvents() {
        return jsonEvents;
    }

    public boolean isTrustAll() {
        return trustAll;
    }

    public boolean isNoSplash() {
        return noSplash;
    }

    public boolean isAgentModeEnabled() {
        return agentMode;
    }

    public String getJvmPath() {
        return jvmPath;
    }

    public List<String> getJavaAgents() {
        return javaAgents;
    }

    public List<String> getExtraVmArgs() {
        return extraVmArgs;
    }

    public boolean isSteeringEnabled() {
        return steerPort != null;
    }

    public Integer getSteerPort() {
        return steerPort;
    }

    public String getSteerBind() {
        return steerBind;
    }

    public String getSteerToken() {
        return steerToken;
    }

    public String getSteerArtifacts() {
        return steerArtifacts;
    }

    public String getStatusFile() {
        return statusFile;
    }

    public List<String> getForwardedArgs() {
        return forwardedArgs;
    }

    public List<String> toStage2VmArgs() {
        final List<String> result = new ArrayList<>();
        if (agentMode) {
            result.add("-D" + PROP_AGENT_MODE + "=true");
        }
        if (jsonEvents) {
            result.add("-D" + PROP_JSON_EVENTS + "=true");
        }
        if (statusFile != null) {
            result.add("-D" + PROP_STATUS_FILE + "=" + statusFile);
        }
        if (steerPort != null) {
            result.add("-D" + PROP_STEER_PORT + "=" + steerPort);
            result.add("-D" + PROP_STEER_BIND + "=" + steerBind);
            if (steerToken != null) {
                result.add("-D" + PROP_STEER_TOKEN + "=" + steerToken);
            }
            if (steerArtifacts != null) {
                result.add("-D" + PROP_STEER_ARTIFACTS + "=" + steerArtifacts);
            }
        }
        for (String agent : javaAgents) {
            if (agent.startsWith("-javaagent:")) {
                result.add(agent);
            } else {
                result.add("-javaagent:" + agent);
            }
        }
        result.addAll(extraVmArgs);
        return result;
    }

    public static boolean isLoopback(final String host) {
        return "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host);
    }

    private static String requireNext(final String[] args, final int index, final String flag) {
        if (index >= args.length || args[index] == null) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static boolean parseBool(final String value) {
        if (value == null) {
            return false;
        }
        final String v = value.trim().toLowerCase();
        return "1".equals(v) || "true".equals(v) || "yes".equals(v);
    }

    private static Integer parseOptionalInt(final String value, final String source) {
        final String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        try {
            final int parsed = Integer.parseInt(trimmed);
            if (parsed < 0 || parsed > 65535) {
                throw new IllegalArgumentException(source + " must be between 0 and 65535, got " + parsed);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + source + ": " + trimmed, e);
        }
    }

    private static String trimToNull(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static List<String> splitWhitespaceAware(final String input) {
        final List<String> tokens = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < input.length(); i++) {
            final char c = input.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }
}
