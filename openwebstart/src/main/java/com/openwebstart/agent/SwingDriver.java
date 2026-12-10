package com.openwebstart.agent;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleAction;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.TextComponent;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-process AWT/Swing/Oracle Forms semantic automation driver.
 *
 * Implements the FormPath desktop-agent contract directly inside the launched
 * JVM without requiring OS accessibility permissions, Java Access Bridge, or
 * screen-recording permissions.
 */
public final class SwingDriver {

    private static final String[][] SESSION_ERROR_MARKERS = new String[][]{
            {"log on session is no longer valid", "Oracle Forms session expired ('Your log on session is no longer valid')."},
            {"session is no longer valid", "Oracle Forms session expired ('session is no longer valid')."},
            {"frm-92102", "Oracle Forms network error (FRM-92102): Forms client lost connection to the server."},
            {"frm-92101", "Oracle Forms server error (FRM-92101)."},
            {"frm-93652", "Oracle Forms runtime process terminated (FRM-93652)."}
    };

    private final Path artifactsDir;
    private volatile Window rootWindow;
    private volatile Component focusedSurface;
    private volatile Component lastInteractedComponent;

    public SwingDriver(final Path artifactsDir) {
        this.artifactsDir = artifactsDir != null
                ? artifactsDir.toAbsolutePath()
                : Paths.get("artifacts/ows-agent").toAbsolutePath();
    }

    public List<Map<String, Object>> listWindows() throws Exception {
        final List<Window> windows = AppContextSupport.getAllWindows();
        final List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < windows.size(); i++) {
            final int index = i;
            final Window w = windows.get(i);
            final Map<String, Object> item = AppContextSupport.invokeOnTargetEdt(w, new Callable<Map<String, Object>>() {
                @Override
                public Map<String, Object> call() {
                    final Map<String, Object> map = new LinkedHashMap<>();
                    map.put("index", index);
                    map.put("title", windowTitle(w));
                    map.put("name", w.getName());
                    map.put("accessible_name", accessibleName(w));
                    map.put("class", w.getClass().getName());
                    map.put("showing", w.isShowing());
                    map.put("visible", w.isVisible());
                    map.put("focused", w.isFocused());
                    map.put("active", w.isActive());
                    map.put("bounds", boundsMap(w.getBounds()));
                    final String sessionError = detectSessionError(w);
                    if (sessionError != null) {
                        map.put("session_error", sessionError);
                    }
                    return map;
                }
            });
            result.add(item);
        }
        return result;
    }

    public Map<String, Object> dumpTree(final String windowFilter, final int maxDepth) throws Exception {
        final int effectiveDepth = maxDepth > 0 ? Math.min(maxDepth, 40) : 16;
        final List<Window> windows = AppContextSupport.getAllWindows();
        final List<Map<String, Object>> trees = new ArrayList<>();
        for (final Window w : windows) {
            final Map<String, Object> tree = AppContextSupport.invokeOnTargetEdt(w, new Callable<Map<String, Object>>() {
                @Override
                public Map<String, Object> call() {
                    if (!w.isDisplayable() && !w.isShowing()) {
                        return null;
                    }
                    if (windowFilter != null && !windowFilter.trim().isEmpty()) {
                        final String needle = windowFilter.trim().toLowerCase(Locale.ROOT);
                        final String title = windowTitle(w).toLowerCase(Locale.ROOT);
                        final String acc = accessibleName(w).toLowerCase(Locale.ROOT);
                        if (!title.contains(needle) && !acc.contains(needle)) {
                            return null;
                        }
                    }
                    return serializeComponent(w, 0, effectiveDepth);
                }
            });
            if (tree != null) {
                trees.add(tree);
            }
        }
        final Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("window_count", trees.size());
        response.put("windows", trees);
        return response;
    }

    public byte[] captureScreenshotPng(final String windowFilter) throws Exception {
        final Window target = selectWindowForScreenshot(windowFilter);
        if (target == null) {
            throw new IllegalStateException("No showing window available for screenshot");
        }
        return AppContextSupport.invokeOnTargetEdt(target, new Callable<byte[]>() {
            @Override
            public byte[] call() throws Exception {
                final int w = Math.max(1, target.getWidth());
                final int h = Math.max(1, target.getHeight());
                final BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                final Graphics2D g2d = image.createGraphics();
                try {
                    target.paintAll(g2d);
                } finally {
                    g2d.dispose();
                }
                final ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(image, "png", out);
                return out.toByteArray();
            }
        });
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> executeAction(final Map<String, Object> request) throws Exception {
        final String action = asString(request.get("action"));
        final String stepId = asString(request.get("step_id"));
        final Map<String, Object> locator = (Map<String, Object>) request.get("locator");

        if ("wait".equals(action)) {
            return executeWait(request, locator);
        }

        if ("checkpoint".equals(action)) {
            final String windowName = locator != null ? asString(locator.get("name")) : null;
            final Path saved = saveCheckpointPng(stepId, windowName);
            return ok("screenshot", saved.toString());
        }

        if ("focus".equals(action)) {
            final WindowMatch match = findWindowOrSurfaceAcrossAppContexts(locator);
            if (match == null) {
                final String targetName = locator != null ? asString(locator.get("name")) : "";
                throw new IllegalArgumentException("No window or surface found matching '" + targetName + "'");
            }
            return AppContextSupport.invokeOnTargetEdt(match.root, new Callable<Map<String, Object>>() {
                @Override
                public Map<String, Object> call() {
                    rootWindow = match.root;
                    focusedSurface = match.surface;
                    if (match.root instanceof Frame) {
                        ((Frame) match.root).setState(Frame.NORMAL);
                    }
                    match.root.setVisible(true);
                    match.root.toFront();
                    match.root.requestFocus();
                    if (match.surface instanceof JInternalFrame) {
                        final JInternalFrame internal = (JInternalFrame) match.surface;
                        internal.toFront();
                        try {
                            internal.setSelected(true);
                        } catch (Exception ignored) {
                            // non-fatal
                        }
                    }
                    final Map<String, Object> res = ok("focused", windowTitle(match.root));
                    res.put("surface", match.surface.getClass().getSimpleName());
                    return res;
                }
            });
        }

        if ("press".equals(action)) {
            final String key = asString(request.get("key"));
            if (key.isEmpty()) {
                throw new IllegalArgumentException("press action requires 'key'");
            }
            final Window targetWin = findActiveModalOrDefaultWindow();
            return AppContextSupport.invokeOnTargetEdt(targetWin, new Callable<Map<String, Object>>() {
                @Override
                public Map<String, Object> call() {
                    final Component keyTarget = dispatchKeyCombo(key, targetWin);
                    final Map<String, Object> res = ok("pressed", key);
                    res.put("target", keyTarget.getClass().getName());
                    return res;
                }
            });
        }

        assertHealthySessionAcrossAppContexts();

        final Window dispatchWindow = resolveDispatchWindow(locator);
        return AppContextSupport.invokeOnTargetEdt(dispatchWindow, new Callable<Map<String, Object>>() {
            @Override
            public Map<String, Object> call() throws Exception {
                return executeOnEdt(action, stepId, request, locator, dispatchWindow);
            }
        });
    }

    private Map<String, Object> executeWait(final Map<String, Object> request, final Map<String, Object> locator) throws Exception {
        final String expected = asString(request.get("expected"));
        final boolean wantVisible = "visible".equalsIgnoreCase(expected) || expected.isEmpty();
        final boolean isFrame = locator != null && "frame".equalsIgnoreCase(asString(locator.get("role")));
        final long timeoutMs = resolveTimeoutMs(request, isFrame ? 45_000L : 15_000L);
        final long deadline = System.currentTimeMillis() + timeoutMs;
        String lastError = null;

        while (System.currentTimeMillis() <= deadline) {
            boolean visible = false;
            lastError = null;
            try {
                if (isFrame) {
                    final WindowMatch match = findWindowOrSurfaceAcrossAppContexts(locator);
                    visible = match != null && AppContextSupport.invokeOnTargetEdt(match.root, new Callable<Boolean>() {
                        @Override
                        public Boolean call() {
                            return match.surface.isShowing();
                        }
                    });
                } else {
                    final Window dispatchWin = resolveDispatchWindow(locator);
                    if (dispatchWin != null) {
                        visible = AppContextSupport.invokeOnTargetEdt(dispatchWin, new Callable<Boolean>() {
                            @Override
                            public Boolean call() {
                                final Component comp = resolveInWindow(locator, dispatchWin);
                                return comp != null && comp.isShowing();
                            }
                        });
                    }
                }
            } catch (Exception e) {
                visible = false;
                lastError = e.getMessage();
            }
            if (visible == wantVisible) {
                return ok("state", expected.isEmpty() ? "visible" : expected);
            }
            Thread.sleep(200L);
        }

        final String name = locator != null ? asString(locator.get("name")) : "";
        final String detail = lastError != null ? " (" + lastError + ")" : "";
        throw new IllegalStateException("Timed out waiting for '" + name + "' to be " + expected + detail);
    }

    private Map<String, Object> executeOnEdt(
            final String action,
            final String stepId,
            final Map<String, Object> request,
            final Map<String, Object> locator,
            final Window dispatchWindow
    ) throws Exception {
        final Component target = resolveInWindow(locator, dispatchWindow);

        if ("click".equals(action) || "expand".equals(action)) {
            performClick(target);
            return ok("clicked", true);
        }

        if ("fill".equals(action) || "select".equals(action)) {
            final String value = asString(request.get("value"));
            final String mode = performFillOrSelect(target, value, locator);
            final Map<String, Object> res = ok("filled", true);
            res.put("mode", mode);
            return res;
        }

        if ("check".equals(action) || "uncheck".equals(action)) {
            final boolean desired = "check".equals(action);
            if (target instanceof JToggleButton) {
                final JToggleButton toggle = (JToggleButton) target;
                if (toggle.isSelected() != desired) {
                    toggle.doClick();
                }
                return ok("checked", desired);
            }
            performClick(target);
            return ok("checked", desired);
        }

        if ("assert_visible".equals(action)) {
            if (target == null || !target.isShowing()) {
                throw new IllegalStateException("Target is not visible");
            }
            return ok("visible", true);
        }

        if ("assert_value".equals(action)) {
            final String actual = readValue(target);
            final String expected = asString(request.get("expected"));
            if (!Objects.equals(actual, expected)) {
                throw new IllegalStateException("Expected '" + expected + "', got '" + actual + "'");
            }
            return ok("actual", actual);
        }

        if ("assert_text".equals(action)) {
            final String actual = readValue(target);
            final String expected = asString(request.get("expected"));
            if (!actual.contains(expected)) {
                throw new IllegalStateException("Expected text containing '" + expected + "', got '" + actual + "'");
            }
            final Map<String, Object> res = ok("actual", actual);
            res.put("matched", expected);
            return res;
        }

        throw new IllegalArgumentException("Unsupported action: " + action);
    }

    private void performClick(final Component target) {
        this.lastInteractedComponent = target;
        if (target instanceof AbstractButton) {
            ((AbstractButton) target).doClick();
            return;
        }
        if (target instanceof Accessible) {
            final AccessibleContext ctx = ((Accessible) target).getAccessibleContext();
            if (ctx != null) {
                final AccessibleAction accAction = ctx.getAccessibleAction();
                if (accAction != null && accAction.getAccessibleActionCount() > 0) {
                    accAction.doAccessibleAction(0);
                    return;
                }
            }
        }
        target.requestFocusInWindow();
        final int cx = Math.max(1, target.getWidth() / 2);
        final int cy = Math.max(1, target.getHeight() / 2);
        final long now = System.currentTimeMillis();
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_PRESSED, now, MouseEvent.BUTTON1_DOWN_MASK, cx, cy, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_RELEASED, now + 10, 0, cx, cy, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_CLICKED, now + 15, 0, cx, cy, 1, false, MouseEvent.BUTTON1));
    }

    private String performFillOrSelect(final Component target, final String value, final Map<String, Object> locator) {
        this.lastInteractedComponent = target;
        final boolean sendTab = locator != null && Boolean.TRUE.equals(locator.get("tab"));
        if (target instanceof JComboBox) {
            final JComboBox<?> combo = (JComboBox<?>) target;
            combo.requestFocusInWindow();
            for (int i = 0; i < combo.getItemCount(); i++) {
                final Object item = combo.getItemAt(i);
                if (value.equals(String.valueOf(item))) {
                    combo.setSelectedIndex(i);
                    if (sendTab) {
                        dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
                    }
                    return "combobox-item";
                }
            }
            combo.setSelectedItem(value);
            if (sendTab) {
                dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
            }
            return "combobox-value";
        }
        if (target instanceof JTextComponent) {
            final JTextComponent text = (JTextComponent) target;
            if (!text.isEditable()) {
                throw new IllegalArgumentException("Target text control is read-only");
            }
            text.requestFocusInWindow();
            text.setText(value);
            if (sendTab) {
                dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
            }
            return "swing-text";
        }
        if (target instanceof TextComponent) {
            final TextComponent text = (TextComponent) target;
            if (!text.isEditable()) {
                throw new IllegalArgumentException("Target AWT text control is read-only");
            }
            text.requestFocus();
            text.setText(value);
            if (sendTab) {
                dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
            }
            return "awt-text";
        }
        // Oracle Forms / EWT text controls (e.g., oracle.forms.ui.VTextField / LWTextComponent):
        // LWTextComponent.setText(String) intentionally suppresses TextEvent.TEXT_VALUE_CHANGED
        // so TextComponentItem never sets mDirty = true. Drive edits through AWT mouse-focus +
        // selectAll() + VK_BACK_SPACE + per-character KeyEvents so Forms marks the item dirty
        // and runs LOV / WHEN-VALIDATE-ITEM triggers on Tab.
        if (isOracleEwtTextComponent(target)) {
            return fillOracleEwtTextComponent(target, value, sendTab);
        }
        // Reflection fallback for other custom controls with setText(String)
        try {
            final Method setText = target.getClass().getMethod("setText", String.class);
            target.requestFocusInWindow();
            setText.invoke(target, value);
            if (sendTab) {
                dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
            }
            return "reflective-setText";
        } catch (Exception ignored) {
            // Fall through to synthetic keystrokes
        }
        dispatchSyntheticFocusClick(target);
        dispatchTypedString(target, value);
        if (sendTab) {
            dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
        }
        return "keystrokes";
    }

    private String fillOracleEwtTextComponent(final Component target, final String value, final boolean sendTab) {
        // 1. Move Forms logical cursor and keyboard focus to target
        dispatchSyntheticFocusClick(target);

        // 2. Clear existing text via selectAll() + Backspace so LWTextComponent fires TEXT_VALUE_CHANGED
        final String before = tryReflectiveGetText(target);
        if (before != null && !before.isEmpty()) {
            final boolean selected = tryReflectiveInvoke(target, "selectAll");
            if (!selected) {
                dispatchKeyEvent(target, KeyEvent.VK_A, KeyEvent.CTRL_DOWN_MASK, KeyEvent.CHAR_UNDEFINED);
            }
            dispatchKeyEvent(target, KeyEvent.VK_BACK_SPACE, 0, '\b');
            // Safety fallback if any characters remain after selectAll + Backspace
            final String remaining = tryReflectiveGetText(target);
            if (remaining != null && !remaining.isEmpty()) {
                final int maxDeletes = Math.min(remaining.length() + 4, 512);
                for (int i = 0; i < maxDeletes; i++) {
                    final String cur = tryReflectiveGetText(target);
                    if (cur == null || cur.isEmpty()) {
                        break;
                    }
                    dispatchKeyEvent(target, KeyEvent.VK_BACK_SPACE, 0, '\b');
                }
            }
        }

        // 3. Type new value character by character via KEY_PRESSED / KEY_TYPED / KEY_RELEASED
        dispatchTypedString(target, value);

        // 4. Optional Tab to trigger WHEN-VALIDATE-ITEM / LOV validation
        if (sendTab) {
            dispatchKeyEvent(target, KeyEvent.VK_TAB, 0, '\t');
        }
        return "oracle-ewt-keystrokes";
    }

    static boolean isOracleEwtTextComponent(final Component comp) {
        if (comp == null) {
            return false;
        }
        Class<?> c = comp.getClass();
        while (c != null && c != Object.class) {
            final String name = c.getName();
            if ((name.startsWith("oracle.forms.") || name.startsWith("oracle.ewt."))
                    && (name.contains("TextComponent") || name.contains("TextField") || name.contains("TextArea"))) {
                return true;
            }
            c = c.getSuperclass();
        }
        return false;
    }

    private void dispatchSyntheticFocusClick(final Component target) {
        final int cx = Math.max(1, target.getWidth() / 2);
        final int cy = Math.max(1, target.getHeight() / 2);
        final long now = System.currentTimeMillis();
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_PRESSED, now, MouseEvent.BUTTON1_DOWN_MASK, cx, cy, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_RELEASED, now + 5, 0, cx, cy, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_CLICKED, now + 10, 0, cx, cy, 1, false, MouseEvent.BUTTON1));
        target.requestFocusInWindow();
    }

    private void dispatchTypedString(final Component target, final String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            final int keyCode = KeyEvent.getExtendedKeyCodeForChar(ch);
            final int modifiers = Character.isUpperCase(ch) ? KeyEvent.SHIFT_DOWN_MASK : 0;
            dispatchKeyEvent(target, keyCode, modifiers, ch);
        }
    }

    private static boolean tryReflectiveInvoke(final Component comp, final String methodName) {
        try {
            final Method m = comp.getClass().getMethod(methodName);
            m.invoke(comp);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private Component dispatchKeyCombo(final String combo, final Window dispatchWindow) {
        final Component target = resolveKeyTarget(dispatchWindow);
        if (target == null) {
            throw new IllegalStateException("No focused component or window to receive key '" + combo + "'");
        }
        final String[] parts = combo.toLowerCase(Locale.ROOT).split("\\+");
        int modifiers = 0;
        for (int i = 0; i < parts.length - 1; i++) {
            final String mod = parts[i].trim();
            if ("ctrl".equals(mod) || "control".equals(mod)) {
                modifiers |= KeyEvent.CTRL_DOWN_MASK;
            } else if ("shift".equals(mod)) {
                modifiers |= KeyEvent.SHIFT_DOWN_MASK;
            } else if ("alt".equals(mod) || "option".equals(mod)) {
                modifiers |= KeyEvent.ALT_DOWN_MASK;
            } else if ("cmd".equals(mod) || "command".equals(mod) || "meta".equals(mod)) {
                modifiers |= KeyEvent.META_DOWN_MASK;
            }
        }
        final String keyToken = parts[parts.length - 1].trim();
        final int keyCode = resolveKeyCode(keyToken);
        final char keyChar = resolveKeyChar(keyToken);
        dispatchKeyEvent(target, keyCode, modifiers, keyChar);
        return target;
    }

    private Component resolveKeyTarget(final Window dispatchWindow) {
        final Component focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focusOwner != null && focusOwner.isShowing()) {
            return focusOwner;
        }
        // When OWS is not OS-foregrounded, KeyboardFocusManager.getFocusOwner() is null.
        // Prefer any active showing modal dialog or lightweight EWT modal overlay (e.g., LOV / AlertPane)
        // over the parent ExtendedFrame behind it.
        if (dispatchWindow != null && dispatchWindow.isShowing()) {
            if (isModalWindow(dispatchWindow)) {
                final Component modalChild = findBestFocusableChild(dispatchWindow);
                return modalChild != null ? modalChild : dispatchWindow;
            }
            final Component lwModal = findActiveLightweightModal(dispatchWindow);
            if (lwModal != null) {
                final Component modalChild = findBestFocusableChild(lwModal);
                return modalChild != null ? modalChild : lwModal;
            }
        }
        if (lastInteractedComponent != null && lastInteractedComponent.isShowing()) {
            return lastInteractedComponent;
        }
        if (focusedSurface != null && focusedSurface.isShowing()) {
            return focusedSurface;
        }
        return dispatchWindow != null ? dispatchWindow : rootWindow;
    }

    private Window findActiveModalOrDefaultWindow() throws Exception {
        final List<Window> windows = AppContextSupport.getAllWindows();
        for (int i = windows.size() - 1; i >= 0; i--) {
            final Window w = windows.get(i);
            final boolean isActiveModal = AppContextSupport.invokeOnTargetEdt(w, new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return w.isShowing() && isModalWindow(w);
                }
            });
            if (isActiveModal) {
                return w;
            }
        }
        if (rootWindow != null && rootWindow.isShowing()) {
            return rootWindow;
        }
        return findDefaultShowingWindow();
    }

    private static boolean isModalWindow(final Window w) {
        if (w == null) {
            return false;
        }
        final String name = w.getClass().getName();
        if (name.contains("SharedOwnerFrame")) {
            return false;
        }
        if (w instanceof Dialog) {
            return true;
        }
        final String simple = w.getClass().getSimpleName();
        return simple.contains("Dialog") || simple.contains("Alert") || simple.contains("LOV") || simple.contains("Lov");
    }

    private static Component findActiveLightweightModal(final Component comp) {
        if (comp == null || !comp.isShowing()) {
            return null;
        }
        if (comp instanceof Container) {
            final Component[] children = ((Container) comp).getComponents();
            // Search children first (innermost / topmost modal wins)
            for (int i = children.length - 1; i >= 0; i--) {
                final Component nested = findActiveLightweightModal(children[i]);
                if (nested != null) {
                    return nested;
                }
            }
        }
        if (!(comp instanceof Window) && isLightweightModalClass(comp)) {
            return comp;
        }
        return null;
    }

    private static boolean isLightweightModalClass(final Component comp) {
        Class<?> c = comp.getClass();
        while (c != null && c != Object.class) {
            final String name = c.getSimpleName();
            if (name.contains("ExtendedDialog")
                    || name.contains("LWWindow")
                    || name.contains("AlertPane")
                    || name.contains("EwtDialog")
                    || name.contains("LOVDialog")
                    || name.contains("LovDialog")
                    || "JOptionPane".equals(name)) {
                return true;
            }
            c = c.getSuperclass();
        }
        return false;
    }

    private static Component findBestFocusableChild(final Component root) {
        final List<Component> textCandidates = new ArrayList<>();
        final List<Component> otherCandidates = new ArrayList<>();
        collectFocusableChildren(root, textCandidates, otherCandidates);
        if (!textCandidates.isEmpty()) {
            return textCandidates.get(0);
        }
        if (!otherCandidates.isEmpty()) {
            return otherCandidates.get(0);
        }
        return null;
    }

    private static void collectFocusableChildren(
            final Component comp,
            final List<Component> textCandidates,
            final List<Component> otherCandidates
    ) {
        if (comp == null || !comp.isShowing() || !comp.isEnabled()) {
            return;
        }
        if (comp instanceof JTextComponent || comp instanceof TextComponent || isOracleEwtTextComponent(comp)) {
            textCandidates.add(comp);
        } else if (comp instanceof AbstractButton || comp instanceof JComboBox) {
            otherCandidates.add(comp);
        }
        if (comp instanceof Container) {
            for (Component child : ((Container) comp).getComponents()) {
                collectFocusableChildren(child, textCandidates, otherCandidates);
            }
        }
    }

    private void dispatchKeyEvent(final Component target, final int keyCode, final int modifiers, final char keyChar) {
        final long now = System.currentTimeMillis();
        target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_PRESSED, now, modifiers, keyCode, keyChar));
        final boolean hasNonShiftModifier = (modifiers & (KeyEvent.CTRL_DOWN_MASK | KeyEvent.ALT_DOWN_MASK | KeyEvent.META_DOWN_MASK)) != 0;
        if (keyChar != KeyEvent.CHAR_UNDEFINED && !hasNonShiftModifier) {
            target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_TYPED, now + 5, modifiers, KeyEvent.VK_UNDEFINED, keyChar));
        }
        target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_RELEASED, now + 10, modifiers, keyCode, keyChar));
    }

    private static char resolveKeyChar(final String token) {
        if ("enter".equals(token) || "return".equals(token)) return '\n';
        if ("tab".equals(token)) return '\t';
        if ("escape".equals(token) || "esc".equals(token)) return '\u001b';
        if ("space".equals(token)) return ' ';
        if ("backspace".equals(token)) return '\b';
        if (token.length() == 1) return token.charAt(0);
        return KeyEvent.CHAR_UNDEFINED;
    }

    private int resolveKeyCode(final String token) {
        if ("enter".equals(token) || "return".equals(token)) return KeyEvent.VK_ENTER;
        if ("tab".equals(token)) return KeyEvent.VK_TAB;
        if ("escape".equals(token) || "esc".equals(token)) return KeyEvent.VK_ESCAPE;
        if ("space".equals(token)) return KeyEvent.VK_SPACE;
        if ("backspace".equals(token)) return KeyEvent.VK_BACK_SPACE;
        if ("delete".equals(token)) return KeyEvent.VK_DELETE;
        if ("up".equals(token)) return KeyEvent.VK_UP;
        if ("down".equals(token)) return KeyEvent.VK_DOWN;
        if ("left".equals(token)) return KeyEvent.VK_LEFT;
        if ("right".equals(token)) return KeyEvent.VK_RIGHT;
        if ("home".equals(token)) return KeyEvent.VK_HOME;
        if ("end".equals(token)) return KeyEvent.VK_END;
        if ("pageup".equals(token)) return KeyEvent.VK_PAGE_UP;
        if ("pagedown".equals(token)) return KeyEvent.VK_PAGE_DOWN;
        if (token.startsWith("f") && token.length() >= 2 && token.length() <= 3) {
            try {
                final int fn = Integer.parseInt(token.substring(1));
                if (fn >= 1 && fn <= 12) {
                    return KeyEvent.VK_F1 + (fn - 1);
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (token.length() == 1) {
            return KeyEvent.getExtendedKeyCodeForChar(token.charAt(0));
        }
        throw new IllegalArgumentException("Unsupported key: '" + token + "'");
    }

    private Window resolveDispatchWindow(final Map<String, Object> locator) throws Exception {
        if (locator != null) {
            final String role = asString(locator.get("role"));
            if ("frame".equalsIgnoreCase(role) || "window".equalsIgnoreCase(role)) {
                final WindowMatch match = findWindowOrSurfaceAcrossAppContexts(locator);
                if (match != null) {
                    return match.root;
                }
            }
        }
        if (rootWindow != null && rootWindow.isShowing()) {
            return rootWindow;
        }
        return findDefaultShowingWindow();
    }

    private Component resolveInWindow(final Map<String, Object> locator, final Window dispatchWindow) {
        if (locator == null) {
            throw new IllegalArgumentException("Locator is required");
        }
        final String strategy = asString(locator.get("strategy"));
        if (!strategy.isEmpty() && !"jab".equalsIgnoreCase(strategy) && !"swing".equalsIgnoreCase(strategy)) {
            throw new IllegalArgumentException("In-process Swing driver expects 'jab' or 'swing' locator, got '" + strategy + "'");
        }
        final String role = asString(locator.get("role"));
        final String name = asString(locator.get("name"));
        final Integer row = asOptionalInt(locator.get("row"));

        if ("frame".equalsIgnoreCase(role) || "window".equalsIgnoreCase(role)) {
            if (dispatchWindow == null) {
                throw new IllegalArgumentException("No frame/window found matching '" + name + "'");
            }
            if (!name.isEmpty()) {
                final String needle = name.toLowerCase(Locale.ROOT);
                if (windowTitle(dispatchWindow).toLowerCase(Locale.ROOT).contains(needle)
                        || accessibleName(dispatchWindow).toLowerCase(Locale.ROOT).contains(needle)) {
                    return dispatchWindow;
                }
                final Component sub = findSubSurface(dispatchWindow, needle);
                if (sub != null) {
                    return sub;
                }
                throw new IllegalArgumentException("No frame/window found matching '" + name + "'");
            }
            return dispatchWindow;
        }

        final Component searchRoot = (focusedSurface != null && dispatchWindow == rootWindow)
                ? focusedSurface
                : dispatchWindow;
        if (searchRoot == null) {
            throw new IllegalStateException("No showing window available");
        }

        List<Component> matches = findAll(searchRoot, role, name);
        if (matches.isEmpty() && dispatchWindow != null && dispatchWindow != searchRoot) {
            matches = findAll(dispatchWindow, role, name);
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("No " + role + " named '" + name + "' found");
        }
        if (row != null) {
            final int idx = row - 1;
            if (idx < 0 || idx >= matches.size()) {
                throw new IllegalArgumentException("row=" + row + " out of range; found " + matches.size() + " match(es)");
            }
            return matches.get(idx);
        }
        return matches.get(0);
    }

    private WindowMatch findWindowOrSurfaceAcrossAppContexts(final Map<String, Object> locator) throws Exception {
        final String name = locator != null
                ? firstNonEmpty(asString(locator.get("name")), asString(locator.get("title")))
                : "";
        final String needle = name.toLowerCase(Locale.ROOT);
        final List<Window> windows = AppContextSupport.getAllWindows();

        // 1. Prefer most recently created showing windows (skip SharedOwnerFrame unless explicitly named)
        for (int i = windows.size() - 1; i >= 0; i--) {
            final Window w = windows.get(i);
            final WindowMatch match = AppContextSupport.invokeOnTargetEdt(w, new Callable<WindowMatch>() {
                @Override
                public WindowMatch call() {
                    if (!w.isShowing()) {
                        return null;
                    }
                    if (needle.isEmpty()) {
                        return w.getClass().getName().contains("SharedOwnerFrame") ? null : new WindowMatch(w, w);
                    }
                    if (windowTitle(w).toLowerCase(Locale.ROOT).contains(needle)
                            || accessibleName(w).toLowerCase(Locale.ROOT).contains(needle)) {
                        return new WindowMatch(w, w);
                    }
                    return null;
                }
            });
            if (match != null) {
                return match;
            }
        }

        // 2. Check JInternalFrames or named containers inside showing windows (Oracle Forms MDI sub-windows)
        if (!needle.isEmpty()) {
            for (int i = windows.size() - 1; i >= 0; i--) {
                final Window w = windows.get(i);
                final WindowMatch match = AppContextSupport.invokeOnTargetEdt(w, new Callable<WindowMatch>() {
                    @Override
                    public WindowMatch call() {
                        if (!w.isShowing()) {
                            return null;
                        }
                        final Component sub = findSubSurface(w, needle);
                        return sub != null ? new WindowMatch(w, sub) : null;
                    }
                });
                if (match != null) {
                    return match;
                }
            }
        }
        return null;
    }

    private Component findSubSurface(final Component comp, final String needle) {
        if (comp instanceof JInternalFrame) {
            final String title = ((JInternalFrame) comp).getTitle();
            if (title != null && title.toLowerCase(Locale.ROOT).contains(needle)) {
                return comp;
            }
        }
        final String acc = accessibleName(comp).toLowerCase(Locale.ROOT);
        if (!acc.isEmpty() && acc.contains(needle) && comp instanceof Container && !(comp instanceof Window)) {
            return comp;
        }
        if (comp instanceof Container) {
            for (Component child : ((Container) comp).getComponents()) {
                final Component found = findSubSurface(child, needle);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private List<Component> findAll(final Component root, final String role, final String name) {
        final String normRole = normalize(role);
        final String needle = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        final List<Component> exact = new ArrayList<>();
        final List<Component> prefix = new ArrayList<>();
        final List<Component> substring = new ArrayList<>();
        collectMatches(root, normRole, needle, exact, prefix, substring);
        final List<Component> combined = new ArrayList<>(exact.size() + prefix.size() + substring.size());
        combined.addAll(exact);
        combined.addAll(prefix);
        combined.addAll(substring);
        return combined;
    }

    private void collectMatches(
            final Component comp,
            final String normRole,
            final String needle,
            final List<Component> exact,
            final List<Component> prefix,
            final List<Component> substring
    ) {
        if (comp == null) {
            return;
        }
        if (roleMatches(comp, normRole)) {
            if (needle.isEmpty()) {
                exact.add(comp);
            } else {
                final List<String> labels = candidateNames(comp);
                boolean matched = false;
                for (String label : labels) {
                    if (label.equals(needle)) {
                        exact.add(comp);
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    for (String label : labels) {
                        if (label.startsWith(needle)) {
                            prefix.add(comp);
                            matched = true;
                            break;
                        }
                    }
                }
                if (!matched) {
                    for (String label : labels) {
                        if (label.contains(needle)) {
                            substring.add(comp);
                            break;
                        }
                    }
                }
            }
        }
        if (comp instanceof Container) {
            for (Component child : ((Container) comp).getComponents()) {
                collectMatches(child, normRole, needle, exact, prefix, substring);
            }
        }
    }

    private boolean roleMatches(final Component comp, final String normRole) {
        if (normRole.isEmpty()) {
            return true;
        }
        final String accRole = normalize(accessibleRole(comp));
        if (normRole.equals(accRole)) {
            return true;
        }
        if ("text".equals(normRole) && (comp instanceof JTextComponent || comp instanceof TextComponent
                || comp.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("textfield"))) {
            return true;
        }
        if ("pushbutton".equals(normRole) && comp instanceof AbstractButton) {
            return true;
        }
        if ("combobox".equals(normRole) && comp instanceof JComboBox) {
            return true;
        }
        if ("label".equals(normRole) && comp instanceof JLabel) {
            return true;
        }
        if ("dialog".equals(normRole) && comp instanceof Dialog) {
            return true;
        }
        if ("pagetab".equals(normRole) && comp instanceof JTabbedPane) {
            return true;
        }
        return false;
    }

    private List<String> candidateNames(final Component comp) {
        final List<String> out = new ArrayList<>();
        addLower(out, accessibleName(comp));
        addLower(out, comp.getName());
        if (comp instanceof Accessible) {
            final AccessibleContext ctx = ((Accessible) comp).getAccessibleContext();
            if (ctx != null) {
                addLower(out, ctx.getAccessibleDescription());
            }
        }
        if (comp instanceof JComponent) {
            addLower(out, ((JComponent) comp).getToolTipText());
        }
        if (comp instanceof AbstractButton) {
            addLower(out, ((AbstractButton) comp).getText());
        } else if (comp instanceof JLabel) {
            addLower(out, ((JLabel) comp).getText());
        } else if (comp instanceof Frame) {
            addLower(out, ((Frame) comp).getTitle());
        } else if (comp instanceof Dialog) {
            addLower(out, ((Dialog) comp).getTitle());
        }
        return out;
    }

    private void addLower(final List<String> out, final String value) {
        if (value != null) {
            final String trimmed = value.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
    }

    private String readValue(final Component comp) {
        if (comp instanceof JTextComponent) {
            return nullSafe(((JTextComponent) comp).getText());
        }
        if (comp instanceof TextComponent) {
            return nullSafe(((TextComponent) comp).getText());
        }
        if (comp instanceof JLabel) {
            return nullSafe(((JLabel) comp).getText());
        }
        if (comp instanceof AbstractButton) {
            return nullSafe(((AbstractButton) comp).getText());
        }
        if (comp instanceof JComboBox) {
            final Object sel = ((JComboBox<?>) comp).getSelectedItem();
            return sel == null ? "" : String.valueOf(sel);
        }
        // Reflection fallback for Oracle Forms VTextField / custom controls
        try {
            final Method getText = comp.getClass().getMethod("getText");
            final Object val = getText.invoke(comp);
            return val == null ? "" : String.valueOf(val);
        } catch (Exception ignored) {
            // fall through
        }
        final String acc = accessibleName(comp);
        if (!acc.isEmpty()) {
            return acc;
        }
        throw new IllegalArgumentException("Target " + comp.getClass().getName() + " has no readable value");
    }

    private void assertHealthySessionAcrossAppContexts() throws Exception {
        for (final Window w : AppContextSupport.getAllWindows()) {
            final String err = AppContextSupport.invokeOnTargetEdt(w, new Callable<String>() {
                @Override
                public String call() {
                    if (!w.isShowing()) {
                        return null;
                    }
                    return detectSessionError(w);
                }
            });
            if (err != null) {
                throw new IllegalStateException(err);
            }
        }
    }

    private String detectSessionError(final Component comp) {
        final StringBuilder blob = new StringBuilder();
        blob.append(accessibleName(comp)).append(' ');
        blob.append(accessibleDescription(comp)).append(' ');
        if (comp instanceof JComponent) {
            blob.append(nullSafe(((JComponent) comp).getToolTipText())).append(' ');
        }
        if (comp instanceof Dialog) {
            blob.append(nullSafe(((Dialog) comp).getTitle())).append(' ');
        } else if (comp instanceof JLabel) {
            blob.append(nullSafe(((JLabel) comp).getText())).append(' ');
        } else if (comp instanceof JTextComponent) {
            blob.append(nullSafe(((JTextComponent) comp).getText())).append(' ');
        } else {
            // Reflective getText() for Oracle EWT / fndswing.jar labels (e.g., LWLabel, VLabel)
            final String reflectiveText = tryReflectiveGetText(comp);
            if (reflectiveText != null) {
                blob.append(reflectiveText).append(' ');
            }
        }
        final String lower = blob.toString().toLowerCase(Locale.ROOT);
        for (String[] entry : SESSION_ERROR_MARKERS) {
            if (lower.contains(entry[0])) {
                return entry[1];
            }
        }
        if (comp instanceof Container) {
            for (Component child : ((Container) comp).getComponents()) {
                final String found = detectSessionError(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private Path saveCheckpointPng(final String stepId, final String windowFilter) throws Exception {
        Files.createDirectories(artifactsDir);
        final String safeStep = (stepId == null || stepId.isEmpty() ? "checkpoint" : stepId)
                .replaceAll("[^A-Za-z0-9_.-]", "-");
        final Path path = artifactsDir.resolve(safeStep + "-" + UUID.randomUUID().toString().substring(0, 8) + ".png");
        final byte[] png = captureScreenshotPng(windowFilter);
        Files.write(path, png);
        return path;
    }

    private Window selectWindowForScreenshot(final String windowFilter) throws Exception {
        if (windowFilter != null && !windowFilter.trim().isEmpty()) {
            final Map<String, Object> loc = Collections.<String, Object>singletonMap("name", windowFilter);
            final WindowMatch match = findWindowOrSurfaceAcrossAppContexts(loc);
            if (match != null) {
                return match.root;
            }
        }
        if (rootWindow != null && rootWindow.isShowing()) {
            return rootWindow;
        }
        return findDefaultShowingWindow();
    }

    private Window findDefaultShowingWindow() {
        final List<Window> windows = AppContextSupport.getAllWindows();
        for (int i = windows.size() - 1; i >= 0; i--) {
            final Window w = windows.get(i);
            if (w.isShowing() && !w.getClass().getName().contains("SharedOwnerFrame")) {
                return w;
            }
        }
        for (int i = windows.size() - 1; i >= 0; i--) {
            if (windows.get(i).isShowing()) {
                return windows.get(i);
            }
        }
        return null;
    }

    private Map<String, Object> serializeComponent(final Component comp, final int depth, final int maxDepth) {
        final Map<String, Object> node = new LinkedHashMap<>();
        node.put("class", comp.getClass().getName());
        final String role = accessibleRole(comp);
        if (!role.isEmpty()) {
            node.put("role", role);
        }
        final String accName = accessibleName(comp);
        if (!accName.isEmpty()) {
            node.put("accessible_name", accName);
        }
        final String accDesc = accessibleDescription(comp);
        if (!accDesc.isEmpty()) {
            node.put("accessible_description", accDesc);
        }
        if (comp.getName() != null && !comp.getName().isEmpty()) {
            node.put("name", comp.getName());
        }
        if (comp instanceof Window) {
            final String title = windowTitle((Window) comp);
            if (!title.isEmpty()) {
                node.put("title", title);
            }
        }
        final String text = tryReadTextQuietly(comp);
        if (text != null) {
            node.put("text", text);
        }
        if (comp instanceof JTextComponent) {
            node.put("editable", ((JTextComponent) comp).isEditable());
        }
        node.put("enabled", comp.isEnabled());
        node.put("showing", comp.isShowing());
        node.put("focused", comp.isFocusOwner());
        node.put("bounds", boundsMap(comp.getBounds()));

        if (depth < maxDepth && comp instanceof Container) {
            final Component[] children = ((Container) comp).getComponents();
            if (children.length > 0) {
                final List<Map<String, Object>> childNodes = new ArrayList<>(children.length);
                for (Component child : children) {
                    childNodes.add(serializeComponent(child, depth + 1, maxDepth));
                }
                node.put("children", childNodes);
            }
        }
        return node;
    }

    private String tryReadTextQuietly(final Component comp) {
        if (comp instanceof JTextComponent) {
            return ((JTextComponent) comp).getText();
        }
        if (comp instanceof TextComponent) {
            return ((TextComponent) comp).getText();
        }
        if (comp instanceof JLabel) {
            return ((JLabel) comp).getText();
        }
        if (comp instanceof AbstractButton) {
            return ((AbstractButton) comp).getText();
        }
        if (comp instanceof JComboBox) {
            final Object sel = ((JComboBox<?>) comp).getSelectedItem();
            return sel == null ? null : String.valueOf(sel);
        }
        return tryReflectiveGetText(comp);
    }

    private static String tryReflectiveGetText(final Component comp) {
        try {
            final Method getText = comp.getClass().getMethod("getText");
            if (getText.getParameterTypes().length == 0) {
                final Object val = getText.invoke(comp);
                return val == null ? null : String.valueOf(val);
            }
        } catch (Exception ignored) {
            // not a text-bearing component
        }
        return null;
    }

    private static String accessibleDescription(final Component comp) {
        if (comp instanceof Accessible) {
            final AccessibleContext ctx = ((Accessible) comp).getAccessibleContext();
            if (ctx != null && ctx.getAccessibleDescription() != null) {
                return ctx.getAccessibleDescription();
            }
        }
        return "";
    }

    private static Map<String, Object> boundsMap(final Rectangle r) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("x", r.x);
        m.put("y", r.y);
        m.put("width", r.width);
        m.put("height", r.height);
        return m;
    }

    private static String windowTitle(final Window w) {
        if (w instanceof Frame) {
            return nullSafe(((Frame) w).getTitle());
        }
        if (w instanceof Dialog) {
            return nullSafe(((Dialog) w).getTitle());
        }
        return accessibleName(w);
    }

    private static String accessibleName(final Component comp) {
        if (comp instanceof Accessible) {
            final AccessibleContext ctx = ((Accessible) comp).getAccessibleContext();
            if (ctx != null && ctx.getAccessibleName() != null) {
                return ctx.getAccessibleName();
            }
        }
        return "";
    }

    private static String accessibleRole(final Component comp) {
        if (comp instanceof Accessible) {
            final AccessibleContext ctx = ((Accessible) comp).getAccessibleContext();
            if (ctx != null) {
                final AccessibleRole role = ctx.getAccessibleRole();
                if (role != null) {
                    return role.toDisplayString(Locale.US);
                }
            }
        }
        return "";
    }

    private static <T> T onEdt(final Callable<T> task) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) {
            return task.call();
        }
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<Exception> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                try {
                    result.set(task.call());
                } catch (Exception e) {
                    error.set(e);
                }
            }
        });
        if (error.get() != null) {
            throw error.get();
        }
        return result.get();
    }

    private static Map<String, Object> ok(final String key, final Object value) {
        final Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put(key, value);
        return res;
    }

    private static long resolveTimeoutMs(final Map<String, Object> request, final long defaultMs) {
        final Object raw = request.get("timeout_ms");
        if (raw instanceof Number) {
            return Math.max(100L, ((Number) raw).longValue());
        }
        final String env = System.getenv("FORMPATH_DESKTOP_WAIT_TIMEOUT_S");
        if (env != null && !env.trim().isEmpty()) {
            try {
                return (long) (Double.parseDouble(env.trim()) * 1000.0);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return defaultMs;
    }

    private static Integer asOptionalInt(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String asString(final Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nullSafe(final String value) {
        return value == null ? "" : value;
    }

    private static String firstNonEmpty(final String a, final String b) {
        return (a != null && !a.trim().isEmpty()) ? a : nullSafe(b);
    }

    private static String normalize(final String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }

    private static final class WindowMatch {
        final Window root;
        final Component surface;

        WindowMatch(final Window root, final Component surface) {
            this.root = root;
            this.surface = surface;
        }
    }
}
