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

    @Test
    void drivesWindowInIsolatedAppContext(@TempDir final Path tempDir) throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Requires non-headless Swing environment");

        final java.util.concurrent.CountDownLatch created = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<Throwable> initError = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<JFrame> isolatedFrameRef = new java.util.concurrent.atomic.AtomicReference<>();

        final ThreadGroup appletGroup = new ThreadGroup("isolated-oracle-forms-group");
        final Thread appletThread = new Thread(appletGroup, () -> {
            try {
                final Class<?> sunToolkit = Class.forName("sun.awt.SunToolkit");
                sunToolkit.getMethod("createNewAppContext").invoke(null);
                SwingUtilities.invokeAndWait(() -> {
                    final JFrame f = new JFrame("Oracle Applications - EBSTST");
                    final JPanel panel = new JPanel(new BorderLayout());
                    final JTextField field = new JTextField(20);
                    field.getAccessibleContext().setAccessibleName("Customer Name");
                    final JLabel status = new JLabel("Ready");
                    status.getAccessibleContext().setAccessibleName("Status");
                    final JButton go = new JButton("Find");
                    go.getAccessibleContext().setAccessibleName("Find");
                    go.addActionListener(e -> status.setText("Found:" + field.getText()));
                    panel.add(field, BorderLayout.NORTH);
                    panel.add(status, BorderLayout.CENTER);
                    panel.add(go, BorderLayout.SOUTH);
                    f.setContentPane(panel);
                    f.pack();
                    f.setVisible(true);
                    isolatedFrameRef.set(f);
                });
            } catch (Throwable t) {
                initError.set(t);
            } finally {
                created.countDown();
            }
        }, "isolated-applet-init");
        appletThread.start();
        assertTrue(created.await(15, java.util.concurrent.TimeUnit.SECONDS), "Timed out creating isolated AppContext frame");
        if (initError.get() != null) {
            throw new RuntimeException(initError.get());
        }

        try {
            server = new OwsSteeringServer("127.0.0.1", 0, null, tempDir);
            server.start();

            // Window in isolated AppContext must be visible from main AppContext HTTP server
            final HttpResponse windowsRes = request("GET", server.getBaseUrl() + "/v1/windows", null, null);
            assertEquals(200, windowsRes.status);
            assertTrue(new String(windowsRes.bytes, StandardCharsets.UTF_8).contains("Oracle Applications - EBSTST"));

            final HttpResponse treeRes = request("GET", server.getBaseUrl() + "/v1/tree?window=EBSTST", null, null);
            assertEquals(200, treeRes.status);
            assertTrue(new String(treeRes.bytes, StandardCharsets.UTF_8).contains("Customer Name"));

            assertEquals(200, postAction("focus", locator("frame", "EBSTST"), null, null).status);
            assertEquals(200, postAction("fill", locator("text", "Customer Name"), "TREASURY-BFS", null).status);
            assertEquals(200, postAction("click", locator("push button", "Find"), null, null).status);
            assertEquals(200, postAction("assert_value", locator("text", "Customer Name"), null, "TREASURY-BFS").status);
            assertEquals(200, postAction("assert_text", locator("label", "Status"), null, "Found:TREASURY-BFS").status);

            final HttpResponse pngRes = request("GET", server.getBaseUrl() + "/v1/screenshot?window=EBSTST", null, null);
            assertEquals(200, pngRes.status);
            assertTrue(pngRes.bytes.length > 8);
        } finally {
            final JFrame isolated = isolatedFrameRef.get();
            if (isolated != null) {
                AppContextSupport.invokeOnTargetEdt(isolated, () -> {
                    isolated.dispose();
                    return null;
                });
            }
        }
    }

    @Test
    void drivesOracleEwtVTextFieldViaKeyEventsAndRoutesEscapeToLightweightModal(@TempDir final Path tempDir) throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Requires non-headless Swing environment");

        final oracle.forms.ui.VTextField sourceField = new oracle.forms.ui.VTextField("Source Required", "EXISTING");
        final java.util.concurrent.atomic.AtomicBoolean modalDismissed = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<LWWindow> modalRef = new java.util.concurrent.atomic.AtomicReference<>();

        SwingUtilities.invokeAndWait(() -> {
            frame = new JFrame("Transactions (MASTER : USD)");
            final JPanel root = new JPanel(new BorderLayout());
            root.add(sourceField, BorderLayout.NORTH);

            // Simulate an open Oracle EWT lightweight modal (e.g., Batch Sources LOV)
            final LWWindow lovModal = new LWWindow();
            final JTextField findField = new JTextField("%", 12);
            findField.getAccessibleContext().setAccessibleName("Find");
            findField.addKeyListener(new java.awt.event.KeyAdapter() {
                @Override
                public void keyPressed(final java.awt.event.KeyEvent e) {
                    if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) {
                        modalDismissed.set(true);
                        lovModal.setVisible(false);
                    }
                }
            });
            lovModal.add(findField);
            lovModal.setVisible(false);
            root.add(lovModal, BorderLayout.CENTER);
            modalRef.set(lovModal);

            frame.setContentPane(root);
            frame.pack();
            frame.setVisible(true);
        });

        server = new OwsSteeringServer("127.0.0.1", 0, null, tempDir);
        server.start();

        assertEquals(200, postAction("focus", locator("frame", "Transactions"), null, null).status);

        // 1. Fill Oracle VTextField with tab=true -> must use KeyEvents and mark mDirty=true
        final Map<String, Object> locWithTab = locator("text", "Source Required");
        locWithTab.put("tab", true);
        final HttpResponse fillRes = postAction("fill", locWithTab, "ZZZZ_INVALID", null);
        assertEquals(200, fillRes.status, new String(fillRes.bytes, StandardCharsets.UTF_8));
        @SuppressWarnings("unchecked")
        final Map<String, Object> fillBody = GSON.fromJson(new String(fillRes.bytes, StandardCharsets.UTF_8), LinkedHashMap.class);
        assertEquals("oracle-ewt-keystrokes", fillBody.get("mode"));
        assertTrue(sourceField.isMouseFocused());
        assertTrue(sourceField.isDirty());
        assertTrue(sourceField.isTabReceived());
        assertEquals("ZZZZ_INVALID", sourceField.getText());

        // 2. Empty-string fill("") must clear existing text and mark dirty
        sourceField.clearDirty();
        assertEquals(200, postAction("fill", locator("text", "Source Required"), "", null).status);
        assertTrue(sourceField.isDirty());
        assertEquals("", sourceField.getText());

        // 3. Open lightweight modal and clear focus owner to simulate unfocused OS window, then press Escape
        SwingUtilities.invokeAndWait(() -> {
            modalRef.get().setVisible(true);
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().clearGlobalFocusOwner();
        });
        final Map<String, Object> pressReq = new LinkedHashMap<>();
        pressReq.put("step_id", "dismiss-lov");
        pressReq.put("action", "press");
        pressReq.put("key", "Escape");
        final HttpResponse pressRes = request("POST", server.getBaseUrl() + "/v1/action", null, GSON.toJson(pressReq));
        assertEquals(200, pressRes.status);
        assertTrue(modalDismissed.get(), "Escape should route into the showing lightweight modal's focusable control");
    }

    private static final class LWWindow extends JPanel {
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
