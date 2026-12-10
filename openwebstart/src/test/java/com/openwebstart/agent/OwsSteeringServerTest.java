package com.openwebstart.agent;

import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.GraphicsEnvironment;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class OwsSteeringServerTest {

    private static final Gson GSON = new Gson();
    private OwsSteeringServer server;
    private JFrame frame;

    @AfterEach
    void tearDown() throws Exception {
        if (server != null) {
            server.stop();
        }
        if (frame != null) {
            final JFrame toDispose = frame;
            SwingUtilities.invokeAndWait(toDispose::dispose);
        }
    }

    @Test
    void enforcesBearerTokenAuthOnHealth(@TempDir final Path tempDir) throws Exception {
        server = new OwsSteeringServer("127.0.0.1", 0, "top-secret", tempDir);
        server.start();

        final HttpResponse unauth = request("GET", server.getBaseUrl() + "/health", null, null);
        assertEquals(401, unauth.status);

        final HttpResponse ok = request("GET", server.getBaseUrl() + "/health", "top-secret", null);
        assertEquals(200, ok.status);
        @SuppressWarnings("unchecked")
        final Map<String, Object> body = GSON.fromJson(new String(ok.bytes, StandardCharsets.UTF_8), LinkedHashMap.class);
        assertEquals(Boolean.TRUE, body.get("ok"));
        assertEquals("ows-agent", body.get("mode"));
    }

    @Test
    void drivesSwingFormEndToEndOverHttp(@TempDir final Path tempDir) throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Requires non-headless Swing environment");

        SwingUtilities.invokeAndWait(() -> {
            frame = new JFrame("Distributions (Test Form)");
            final JPanel panel = new JPanel(new BorderLayout());
            final JTextField glAccount = new JTextField(20);
            glAccount.getAccessibleContext().setAccessibleName("GL Account");
            final JLabel status = new JLabel("Idle");
            status.getAccessibleContext().setAccessibleName("Status");
            final JButton apply = new JButton("Apply");
            apply.getAccessibleContext().setAccessibleName("Apply");
            apply.addActionListener(e -> status.setText("Applied:" + glAccount.getText()));

            panel.add(glAccount, BorderLayout.NORTH);
            panel.add(status, BorderLayout.CENTER);
            panel.add(apply, BorderLayout.SOUTH);
            frame.setContentPane(panel);
            frame.pack();
            frame.setVisible(true);
        });

        server = new OwsSteeringServer("127.0.0.1", 0, null, tempDir);
        server.start();

        // 1. Discover windows & tree
        final HttpResponse windowsRes = request("GET", server.getBaseUrl() + "/v1/windows", null, null);
        assertEquals(200, windowsRes.status);
        assertTrue(new String(windowsRes.bytes, StandardCharsets.UTF_8).contains("Distributions (Test Form)"));

        final HttpResponse treeRes = request("GET", server.getBaseUrl() + "/v1/tree?window=Distributions", null, null);
        assertEquals(200, treeRes.status);
        assertTrue(new String(treeRes.bytes, StandardCharsets.UTF_8).contains("GL Account"));

        // 2. Focus window
        assertEquals(200, postAction("focus", locator("frame", "Distributions"), null, null).status);

        // 3. Fill GL Account
        assertEquals(200, postAction("fill", locator("text", "GL Account"), "TEST-GL-6790001", null).status);

        // 4. Click Apply button
        assertEquals(200, postAction("click", locator("push button", "Apply"), null, null).status);

        // 5. Assert status text & GL Account value
        assertEquals(200, postAction("assert_value", locator("text", "GL Account"), null, "TEST-GL-6790001").status);
        assertEquals(200, postAction("assert_text", locator("label", "Status"), null, "Applied:TEST-GL-6790001").status);

        // 6. Capture checkpoint screenshot & direct PNG screenshot
        final HttpResponse checkpointRes = postAction("checkpoint", null, null, null);
        assertEquals(200, checkpointRes.status);
        @SuppressWarnings("unchecked")
        final Map<String, Object> cpBody = GSON.fromJson(new String(checkpointRes.bytes, StandardCharsets.UTF_8), LinkedHashMap.class);
        final Path pngPath = Paths.get(String.valueOf(cpBody.get("screenshot")));
        assertTrue(Files.isRegularFile(pngPath));
        assertTrue(Files.size(pngPath) > 0);

        final HttpResponse pngRes = request("GET", server.getBaseUrl() + "/v1/screenshot?window=Distributions", null, null);
        assertEquals(200, pngRes.status);
        assertTrue(pngRes.bytes.length > 8);
        assertEquals((byte) 0x89, pngRes.bytes[0]);
        assertEquals((byte) 'P', pngRes.bytes[1]);
    }

    private HttpResponse postAction(final String action, final Map<String, Object> locator, final String value, final String expected) throws Exception {
        final Map<String, Object> req = new LinkedHashMap<>();
        req.put("step_id", "test-" + action);
        req.put("action", action);
        if (locator != null) {
            req.put("locator", locator);
        }
        if (value != null) {
            req.put("value", value);
        }
        if (expected != null) {
            req.put("expected", expected);
        }
        return request("POST", server.getBaseUrl() + "/v1/action", null, GSON.toJson(req));
    }

    private static Map<String, Object> locator(final String role, final String name) {
        final Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("strategy", "jab");
        loc.put("role", role);
        loc.put("name", name);
        return loc;
    }

    private static HttpResponse request(final String method, final String urlStr, final String token, final String jsonBody) throws Exception {
        final HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        final int status = conn.getResponseCode();
        final InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (is != null) {
            final byte[] buf = new byte[4096];
            int r;
            while ((r = is.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            is.close();
        }
        return new HttpResponse(status, out.toByteArray());
    }

    private static final class HttpResponse {
        final int status;
        final byte[] bytes;

        HttpResponse(final int status, final byte[] bytes) {
            this.status = status;
            this.bytes = bytes;
        }
    }
}
