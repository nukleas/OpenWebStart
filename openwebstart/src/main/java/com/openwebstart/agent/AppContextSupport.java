package com.openwebstart.agent;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.InvocationEvent;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cross-AppContext AWT/Swing utilities.
 *
 * IcedTea-Web launches JNLP applets (such as Oracle EBS Forms) inside an
 * isolated ThreadGroup with its own {@code sun.awt.AppContext} and
 * {@link EventQueue}. Standard {@link Window#getWindows()} and
 * {@link SwingUtilities#invokeAndWait(Runnable)} only observe the calling
 * thread's AppContext. This helper discovers windows across all AppContexts
 * and dispatches EDT work directly onto each target window's EventQueue.
 */
public final class AppContextSupport {

    private static final long EDT_TIMEOUT_SECONDS = 20L;

    private AppContextSupport() {
    }

    /**
     * Returns every {@link Window} across all {@code sun.awt.AppContext}s in
     * the JVM, deduplicated by identity while preserving creation order.
     */
    public static List<Window> getAllWindows() {
        final Set<Window> seen = Collections.newSetFromMap(new IdentityHashMap<Window, Boolean>());
        final List<Window> result = new ArrayList<>();

        // 1. Reflectively read java.awt.Window.allWindows (covers all AppContexts in JDK 8)
        try {
            final Field allWindowsField = Window.class.getDeclaredField("allWindows");
            allWindowsField.setAccessible(true);
            final Object listObj = allWindowsField.get(null);
            if (listObj instanceof Iterable) {
                synchronized (listObj) {
                    for (Object item : (Iterable<?>) listObj) {
                        if (item instanceof Window) {
                            addUnique(seen, result, (Window) item);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to AppContext enumeration
        }

        // 2. Enumerate sun.awt.AppContext.getAppContexts() -> appContext.get(Window.class)
        try {
            final Class<?> appContextClass = Class.forName("sun.awt.AppContext");
            final Method getAppContexts = appContextClass.getMethod("getAppContexts");
            final Method getMethod = appContextClass.getMethod("get", Object.class);
            final Object contextsObj = getAppContexts.invoke(null);
            if (contextsObj instanceof Collection) {
                for (Object ctx : (Collection<?>) contextsObj) {
                    if (ctx == null) {
                        continue;
                    }
                    final Object winList = getMethod.invoke(ctx, Window.class);
                    if (winList instanceof Iterable) {
                        synchronized (winList) {
                            for (Object entry : (Iterable<?>) winList) {
                                final Object candidate = (entry instanceof WeakReference)
                                        ? ((WeakReference<?>) entry).get()
                                        : entry;
                                if (candidate instanceof Window) {
                                    addUnique(seen, result, (Window) candidate);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to standard APIs
        }

        // 3. Merge current AppContext's Window.getWindows() and Frame.getFrames()
        for (Window w : Window.getWindows()) {
            addUnique(seen, result, w);
        }
        for (Frame f : Frame.getFrames()) {
            addUnique(seen, result, f);
        }

        return result;
    }

    /**
     * Returns true if any non-shared, showing/displayable application window or
     * secondary AppContext is currently alive (e.g., an in-process JNLP applet).
     */
    public static boolean hasAliveAppWindows() {
        for (Window w : getAllWindows()) {
            final String className = w.getClass().getName();
            if (className.contains("SharedOwnerFrame")) {
                continue;
            }
            if (w.isShowing() || w.isDisplayable()) {
                return true;
            }
        }
        try {
            final Class<?> appContextClass = Class.forName("sun.awt.AppContext");
            final Method getAppContexts = appContextClass.getMethod("getAppContexts");
            final Object contextsObj = getAppContexts.invoke(null);
            if (contextsObj instanceof Collection && ((Collection<?>) contextsObj).size() > 1) {
                return true;
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return false;
    }

    /**
     * Executes {@code task} on the {@link EventQueue} belonging to {@code target}'s
     * {@code sun.awt.AppContext} (falling back to {@link SwingUtilities#invokeAndWait}).
     */
    public static <T> T invokeOnTargetEdt(final Component target, final Callable<T> task) throws Exception {
        final Object targetCtx = targetToAppContext(target);
        final Object currentCtx = currentAppContext();

        if (EventQueue.isDispatchThread() && (targetCtx == null || targetCtx == currentCtx)) {
            return task.call();
        }

        final EventQueue targetQueue = getEventQueue(targetCtx);
        if (targetQueue == null) {
            return invokeOnDefaultEdt(task);
        }

        final AtomicReference<T> resultRef = new AtomicReference<>();
        final AtomicReference<Throwable> errorRef = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);

        final Runnable wrapper = new Runnable() {
            @Override
            public void run() {
                try {
                    resultRef.set(task.call());
                } catch (Throwable t) {
                    errorRef.set(t);
                } finally {
                    latch.countDown();
                }
            }
        };

        targetQueue.postEvent(new InvocationEvent(Toolkit.getDefaultToolkit(), wrapper));

        if (!latch.await(EDT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for target AppContext EDT after " + EDT_TIMEOUT_SECONDS + "s");
        }
        final Throwable err = errorRef.get();
        if (err != null) {
            if (err instanceof Exception) {
                throw (Exception) err;
            }
            if (err instanceof Error) {
                throw (Error) err;
            }
            throw new RuntimeException(err);
        }
        return resultRef.get();
    }

    public static Object targetToAppContext(final Component target) {
        if (target == null) {
            return currentAppContext();
        }
        try {
            final Class<?> sunToolkitClass = Class.forName("sun.awt.SunToolkit");
            final Method method = sunToolkitClass.getMethod("targetToAppContext", Object.class);
            final Object ctx = method.invoke(null, target);
            if (ctx != null) {
                return ctx;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return currentAppContext();
    }

    private static Object currentAppContext() {
        try {
            final Class<?> appContextClass = Class.forName("sun.awt.AppContext");
            final Method getAppContext = appContextClass.getMethod("getAppContext");
            return getAppContext.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static EventQueue getEventQueue(final Object appContext) {
        if (appContext == null) {
            return null;
        }
        try {
            final Class<?> appContextClass = Class.forName("sun.awt.AppContext");
            final Field eqKeyField = appContextClass.getField("EVENT_QUEUE_KEY");
            final Object eqKey = eqKeyField.get(null);
            final Method getMethod = appContextClass.getMethod("get", Object.class);
            final Object eq = getMethod.invoke(appContext, eqKey);
            if (eq instanceof EventQueue) {
                return (EventQueue) eq;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return null;
    }

    private static <T> T invokeOnDefaultEdt(final Callable<T> task) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) {
            return task.call();
        }
        final AtomicReference<T> resultRef = new AtomicReference<>();
        final AtomicReference<Exception> errorRef = new AtomicReference<>();
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                try {
                    resultRef.set(task.call());
                } catch (Exception e) {
                    errorRef.set(e);
                }
            }
        });
        if (errorRef.get() != null) {
            throw errorRef.get();
        }
        return resultRef.get();
    }

    private static void addUnique(final Set<Window> seen, final List<Window> result, final Window w) {
        if (w != null && seen.add(w)) {
            result.add(w);
        }
    }
}
