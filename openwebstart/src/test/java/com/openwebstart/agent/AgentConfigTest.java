package com.openwebstart.agent;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentConfigTest {

    @Test
    void parsesCliFlagsAndStripsThemBeforeForwarding() {
        final String[] args = new String[]{
                "--agent-mode",
                "--json-events",
                "--trust-all",
                "--jvm-path", "/opt/jdk8",
                "--javaagent", "/opt/custom-agent.jar=foo=bar",
                "--vm-arg=-Xmx1g",
                "--steer-port", "8765",
                "--steer-token", "secret123",
                "--status-file", "/tmp/ows-status.json",
                "https://ebs.example.gov/forms/frmservlet.jnlp"
        };

        final AgentConfig cfg = AgentConfig.parse(args, Collections.<String, String>emptyMap());

        assertTrue(cfg.isAgentModeEnabled());
        assertTrue(cfg.isJsonEvents());
        assertTrue(cfg.isTrustAll());
        assertTrue(cfg.isSteeringEnabled());
        assertEquals(Integer.valueOf(8765), cfg.getSteerPort());
        assertEquals("127.0.0.1", cfg.getSteerBind());
        assertEquals("secret123", cfg.getSteerToken());
        assertEquals("/opt/jdk8", cfg.getJvmPath());
        assertEquals("/tmp/ows-status.json", cfg.getStatusFile());
        assertEquals(Collections.singletonList("/opt/custom-agent.jar=foo=bar"), cfg.getJavaAgents());
        assertEquals(Collections.singletonList("-Xmx1g"), cfg.getExtraVmArgs());

        final List<String> forwarded = cfg.getForwardedArgs();
        assertTrue(forwarded.contains("-Xtrustall"));
        assertTrue(forwarded.contains("-Xnosplash"));
        assertTrue(forwarded.contains("https://ebs.example.gov/forms/frmservlet.jnlp"));
        assertFalse(forwarded.contains("--agent-mode"));
        assertFalse(forwarded.contains("--steer-port"));
        assertFalse(forwarded.contains("--javaagent"));

        final List<String> stage2VmArgs = cfg.toStage2VmArgs();
        assertTrue(stage2VmArgs.contains("-Dows.agent.mode=true"));
        assertTrue(stage2VmArgs.contains("-Dows.steer.port=8765"));
        assertTrue(stage2VmArgs.contains("-Dows.steer.token=secret123"));
        assertTrue(stage2VmArgs.contains("-javaagent:/opt/custom-agent.jar=foo=bar"));
        assertTrue(stage2VmArgs.contains("-Xmx1g"));
    }

    @Test
    void parsesEnvVars() {
        final Map<String, String> env = new HashMap<>();
        env.put(AgentConfig.ENV_AGENT_MODE, "1");
        env.put(AgentConfig.ENV_STEER_PORT, "0");
        env.put(AgentConfig.ENV_JAVAAGENT, "/a.jar, /b.jar=x");
        env.put(AgentConfig.ENV_EXTRA_VM_ARGS, "-Dfoo=bar \"-Dwith space=1\"");

        final AgentConfig cfg = AgentConfig.parse(new String[]{"app.jnlp"}, env);
        assertTrue(cfg.isAgentModeEnabled());
        assertTrue(cfg.isSteeringEnabled());
        assertEquals(Integer.valueOf(0), cfg.getSteerPort());
        assertEquals(2, cfg.getJavaAgents().size());
        assertEquals(2, cfg.getExtraVmArgs().size());
        assertEquals("-Dwith space=1", cfg.getExtraVmArgs().get(1));
    }

    @Test
    void requiresTokenForNonLoopbackSteeringBind() {
        assertThrows(IllegalArgumentException.class, () -> AgentConfig.parse(
                new String[]{"--steer-port=8765", "--steer-bind=0.0.0.0", "app.jnlp"},
                Collections.<String, String>emptyMap()
        ));
    }

    @Test
    void dryRunEnablesAgentMode() {
        final AgentConfig cfg = AgentConfig.parse(
                new String[]{"--dry-run", "app.jnlp"},
                Collections.<String, String>emptyMap()
        );
        assertTrue(cfg.isDryRun());
        assertTrue(cfg.isAgentModeEnabled());
    }
}
