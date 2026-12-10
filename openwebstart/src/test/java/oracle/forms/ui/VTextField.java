package oracle.forms.ui;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.KeyEvent;

/**
 * Test double simulating {@code oracle.forms.ui.VTextField} / {@code LWTextComponent}:
 * {@link #setText(String)} updates text WITHOUT setting {@code dirty = true}, while
 * {@link #processKeyEvent(KeyEvent)} mutates text and sets {@code dirty = true}.
 */
public class VTextField extends Component implements Accessible {

    private final StringBuilder buffer = new StringBuilder();
    private boolean allSelected;
    private boolean dirty;
    private boolean tabReceived;
    private boolean mouseFocused;
    private String accessibleName = "";

    public VTextField(final String accessibleName, final String initialValue) {
        this.accessibleName = accessibleName;
        if (initialValue != null) {
            this.buffer.append(initialValue);
        }
        setPreferredSize(new Dimension(160, 24));
        setFocusTraversalKeysEnabled(false);
        enableEvents(AWTEvent.KEY_EVENT_MASK | AWTEvent.MOUSE_EVENT_MASK);
    }

    public String getText() {
        return buffer.toString();
    }

    /** Simulates LWTextComponent.setText -> __setTextWithoutCommit (does NOT mark dirty). */
    public void setText(final String value) {
        buffer.setLength(0);
        if (value != null) {
            buffer.append(value);
        }
        allSelected = false;
    }

    public void selectAll() {
        allSelected = buffer.length() > 0;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void clearDirty() {
        dirty = false;
    }

    public boolean isTabReceived() {
        return tabReceived;
    }

    public boolean isMouseFocused() {
        return mouseFocused;
    }

    @Override
    protected void processMouseEvent(final java.awt.event.MouseEvent e) {
        if (e.getID() == java.awt.event.MouseEvent.MOUSE_PRESSED) {
            mouseFocused = true;
        }
        super.processMouseEvent(e);
    }

    @Override
    protected void processKeyEvent(final KeyEvent e) {
        if (e.getID() == KeyEvent.KEY_PRESSED) {
            if (e.getKeyCode() == KeyEvent.VK_BACK_SPACE) {
                if (allSelected) {
                    buffer.setLength(0);
                    allSelected = false;
                    dirty = true;
                } else if (buffer.length() > 0) {
                    buffer.deleteCharAt(buffer.length() - 1);
                    dirty = true;
                }
            } else if (e.getKeyCode() == KeyEvent.VK_TAB) {
                tabReceived = true;
            }
        } else if (e.getID() == KeyEvent.KEY_TYPED) {
            final char ch = e.getKeyChar();
            if (ch != '\b' && ch != '\t' && ch != '\n' && ch != '\r' && ch != '\u001b' && !Character.isISOControl(ch)) {
                if (allSelected) {
                    buffer.setLength(0);
                    allSelected = false;
                }
                buffer.append(ch);
                dirty = true;
            }
        }
        super.processKeyEvent(e);
    }

    @Override
    public AccessibleContext getAccessibleContext() {
        if (accessibleContext == null) {
            accessibleContext = new AccessibleAWTComponent() {
                @Override
                public String getAccessibleName() {
                    return VTextField.this.accessibleName;
                }

                @Override
                public AccessibleRole getAccessibleRole() {
                    return AccessibleRole.TEXT;
                }
            };
        }
        return accessibleContext;
    }
}
