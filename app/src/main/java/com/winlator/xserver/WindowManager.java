package com.winlator.xserver;

import android.util.SparseArray;

import com.winlator.xconnector.XInputStream;
import com.winlator.xserver.errors.BadIdChoice;
import com.winlator.xserver.errors.BadMatch;
import com.winlator.xserver.errors.BadValue;
import com.winlator.xserver.errors.XRequestError;
import com.winlator.xserver.events.ConfigureNotify;
import com.winlator.xserver.events.ConfigureRequest;
import com.winlator.xserver.events.DestroyNotify;
import com.winlator.xserver.events.Event;
import com.winlator.xserver.events.Expose;
import com.winlator.xserver.events.FocusChange;
import com.winlator.xserver.events.FocusIn;
import com.winlator.xserver.events.FocusOut;
import com.winlator.xserver.events.KeymapNotify;
import com.winlator.xserver.events.MapNotify;
import com.winlator.xserver.events.MapRequest;
import com.winlator.xserver.events.ResizeRequest;
import com.winlator.xserver.events.UnmapNotify;

import java.util.ArrayList;
import java.util.List;

public class WindowManager extends XResourceManager {
    public enum FocusRevertTo {NONE, POINTER_ROOT, PARENT}
    public final Window rootWindow;
    private final SparseArray<Window> windows = new SparseArray<>();
    public final DrawableManager drawableManager;
    private Window focusedWindow;
    private FocusRevertTo focusRevertTo = FocusRevertTo.NONE;
    private final ArrayList<OnWindowModificationListener> onWindowModificationListeners = new ArrayList<>();
    /**
     * When true, Map/Configure complete locally even if a client selected
     * SubstructureRedirect on the parent. Linux APP sessions have no WM answering
     * MapRequest, so without this xterm never appears on screen.
     */
    private boolean automanageTopLevel = false;

    public void setAutomanageTopLevel(boolean automanageTopLevel) {
        this.automanageTopLevel = automanageTopLevel;
    }

    public interface OnWindowModificationListener {
        default void onMapWindow(Window window) {}

        default void onUnmapWindow(Window window) {}

        default void onChangeWindowZOrder(Window window) {}

        default void onUpdateWindowContent(Window window) {}

        default void onUpdateWindowGeometry(Window window, boolean resized) {}

        default void onUpdateWindowAttributes(Window window, Bitmask mask) {}

        default void onModifyWindowProperty(Window window, Property property) {}

        default void onDestroyWindow(Window window) {}
    }

    public WindowManager(ScreenInfo screenInfo, DrawableManager drawableManager) {
        this.drawableManager = drawableManager;
        int id = IDGenerator.generate();
        Drawable drawable = drawableManager.createDrawable(id, screenInfo.width, screenInfo.height, drawableManager.getVisual());
        rootWindow = new Window(id, drawable, 0, 0, screenInfo.width, screenInfo.height, null);
        rootWindow.attributes.setMapped(true);
        windows.put(id, rootWindow);
    }

    public Window getWindow(int id) {
        return windows.get(id);
    }

    public Window findWindowWithProcessId(int processId) {
        for (int i = 0; i < windows.size(); i++) {
            Window window = windows.valueAt(i);
            if (window != null && window.getProcessId() == processId) return window;
        }
        return null;
    }

    public void destroyWindow(int id) {
        Window window = getWindow(id);
        if (window != null && rootWindow.id != id) {
            unmapWindow(window);
            removeAllSubwindowsAndWindow(window);
        }
    }

    private void removeAllSubwindowsAndWindow(Window window) {
        List<Window> children = new ArrayList<>(window.getChildren());
        for (Window child : children) removeAllSubwindowsAndWindow(child);

        Window parent = window.getParent();
        window.sendEvent(Event.STRUCTURE_NOTIFY, new DestroyNotify(window, window));
        parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new DestroyNotify(parent, window));
        windows.remove(window.id);
        if (window.isInputOutput()) drawableManager.removeDrawable(window.getContent().id);
        triggerOnFreeResourceListener(window);
        if (window == focusedWindow) revertFocus();
        parent.removeChild(window);
    }

    public void mapWindow(Window window) {
        if (!window.attributes.isMapped()) {
            Window parent = window.getParent();
            if (automanageTopLevel
                    || !parent.hasEventListenerFor(Event.SUBSTRUCTURE_REDIRECT)
                    || window.attributes.isOverrideRedirect()) {
                window.attributes.setMapped(true);
                window.sendEvent(Event.STRUCTURE_NOTIFY, new MapNotify(window, window));
                parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new MapNotify(parent, window));
                window.sendEvent(Event.EXPOSURE, new Expose(window));
                triggerOnMapWindow(window);
            }
            else parent.sendEvent(Event.SUBSTRUCTURE_REDIRECT, new MapRequest(parent, window));
        }
    }

    public void unmapWindow(Window window) {
        if (rootWindow.id != window.id && window.attributes.isMapped()) {
            window.attributes.setMapped(false);
            Window parent = window.getParent();
            window.sendEvent(Event.STRUCTURE_NOTIFY, new UnmapNotify(window, window));
            parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new UnmapNotify(parent, window));
            if (window == focusedWindow) revertFocus();
            triggerOnUnmapWindow(window);
        }
    }

    public void mapSubWindows(Window window) {
        for (Window child : window.getChildren()) {
            mapSubWindows(child);
        }
        mapWindow(window);
    }

    public Window getFocusedWindow() {
        return focusedWindow;
    }

    public void revertFocus() {
        switch (focusRevertTo) {
            case NONE:
                focusedWindow = null;
                break;
            case POINTER_ROOT:
                focusedWindow = rootWindow;
                break;
            case PARENT:
                if (focusedWindow.getParent() != null) focusedWindow = focusedWindow.getParent();
                break;
        }
    }

    public void setFocus(Window focusedWindow, FocusRevertTo focusRevertTo) {
        Window previous = this.focusedWindow;
        this.focusedWindow = focusedWindow;
        this.focusRevertTo = focusRevertTo;
        // Native Linux clients (xterm/Xt) ignore KeyPress until they see FocusIn on a
        // window that selected FocusChangeMask — often the shell parent, not the VT child.
        if (previous == focusedWindow) return;
        if (previous != null) {
            sendFocusOutChain(previous);
        }
        if (focusedWindow != null) {
            sendFocusInChain(focusedWindow);
        }
    }

    /** Re-emit FocusIn for the current focus (e.g. after a parent map). */
    public void reannounceFocus() {
        if (focusedWindow != null) {
            sendFocusInChain(focusedWindow);
        }
    }

    /**
     * X11 focus-chain notifications: the focus window gets NONLINEAR, then each ancestor
     * that selected FocusChangeMask gets NONLINEAR_VIRTUAL. Without the parent FocusIn,
     * Xt never assigns keyboard focus and discards KeyPress even when the VT selected it.
     */
    private void sendFocusInChain(Window target) {
        if (target.hasEventListenerFor(Event.FOCUS_CHANGE)) {
            target.sendEvent(
                    Event.FOCUS_CHANGE,
                    new FocusIn(target, FocusChange.Detail.NONLINEAR, FocusChange.Mode.NORMAL));
            // Weston asserts the next event after FocusIn is KeymapNotify.
            target.sendEvent(Event.KEYMAP_STATE, new KeymapNotify());
        }
        Window ancestor = target.getParent();
        while (ancestor != null && ancestor != rootWindow) {
            if (ancestor.hasEventListenerFor(Event.FOCUS_CHANGE)) {
                ancestor.sendEvent(
                        Event.FOCUS_CHANGE,
                        new FocusIn(ancestor, FocusChange.Detail.NONLINEAR_VIRTUAL, FocusChange.Mode.NORMAL));
                ancestor.sendEvent(Event.KEYMAP_STATE, new KeymapNotify());
            }
            ancestor = ancestor.getParent();
        }
    }

    private void sendFocusOutChain(Window target) {
        if (target.hasEventListenerFor(Event.FOCUS_CHANGE)) {
            target.sendEvent(
                    Event.FOCUS_CHANGE,
                    new FocusOut(target, FocusChange.Detail.NONLINEAR, FocusChange.Mode.NORMAL));
        }
        Window ancestor = target.getParent();
        while (ancestor != null && ancestor != rootWindow) {
            if (ancestor.hasEventListenerFor(Event.FOCUS_CHANGE)) {
                ancestor.sendEvent(
                        Event.FOCUS_CHANGE,
                        new FocusOut(ancestor, FocusChange.Detail.NONLINEAR_VIRTUAL, FocusChange.Mode.NORMAL));
            }
            ancestor = ancestor.getParent();
        }
    }

    public FocusRevertTo getFocusRevertTo() {
        return focusRevertTo;
    }

    public Window createWindow(int id, Window parent, short x, short y, short width, short height, WindowAttributes.WindowClass windowClass, Visual visual, byte depth, XClient client) throws XRequestError {
        if (windows.indexOfKey(id) >= 0) throw new BadIdChoice(id);

        boolean isInputOutput = false;
        switch (windowClass) {
            case COPY_FROM_PARENT:
                depth = (depth != 0 || !parent.isInputOutput()) ? depth : parent.getContent().visual.depth;
                isInputOutput = parent.isInputOutput();
                break;
            case INPUT_OUTPUT:
                if (parent.isInputOutput()) {
                    depth = depth == 0 ? parent.getContent().visual.depth : depth;
                    isInputOutput = true;
                } else throw new BadMatch();
                break;
            case INPUT_ONLY:
                isInputOutput = false;
                break;
        }

        if (isInputOutput) {
            visual = visual == null ? parent.getContent().visual : visual;
            if (depth != visual.depth) throw new BadMatch();
        }

        Drawable drawable = null;
        if (isInputOutput) {
            drawable = drawableManager.createDrawable(id, width, height, visual);
            if (drawable == null) throw new BadIdChoice(id);
        }

        final Window window = new Window(id, drawable, x, y, width, height, client);
        window.attributes.setWindowClass(windowClass);
        if (drawable != null) drawable.setOnDrawListener(() -> triggerOnUpdateWindowContent(window));
        windows.put(id, window);
        parent.addChild(window);
        triggerOnCreateResourceListener(window);
        return window;
    }

    public void setWindowGeometry(Window window, short x, short y, short width, short height) {
        short oldX = window.getX(), oldY = window.getY(), oldWidth = window.getWidth(), oldHeight = window.getHeight();
        changeWindowGeometry(window, x, y, width, height);
        x = window.getX();
        y = window.getY();
        width = window.getWidth();
        height = window.getHeight();
        if (x == oldX && y == oldY && width == oldWidth && height == oldHeight) return;

        Window parent = window.getParent();
        Window previousSibling = window.previousSibling();
        short borderWidth = window.getBorderWidth();
        boolean overrideRedirect = window.attributes.isOverrideRedirect();
        window.sendEvent(Event.STRUCTURE_NOTIFY, new ConfigureNotify(window, window, previousSibling, x, y, width, height, borderWidth, overrideRedirect));
        parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new ConfigureNotify(parent, window, previousSibling, x, y, width, height, borderWidth, overrideRedirect));
    }

    private void changeWindowGeometry(Window window, short x, short y, short width, short height) {
        applyGeometry(window, x, y, width, height, /* honorResizeRedirect= */ true);
    }

    private void applyGeometry(
            Window window, short x, short y, short width, short height, boolean honorResizeRedirect) {
        boolean resized = window.getWidth() != width || window.getHeight() != height;
        if (resized && honorResizeRedirect && window.hasEventListenerFor(Event.RESIZE_REDIRECT)) {
            window.sendEvent(Event.SUBSTRUCTURE_REDIRECT, new ResizeRequest(window, width, height));
            width = window.getWidth();
            height = window.getHeight();
            resized = false;
        }

        if (resized && window.isInputOutput()) {
            Drawable content = window.getContent();
            if (content != null) {
                try {
                    content.reallocate(width, height);
                } catch (IllegalStateException shared) {
                    drawableManager.removeDrawable(content.id);
                    Drawable newContent = drawableManager.createDrawable(
                        content.id, width, height, content.visual);
                    newContent.setOnDrawListener(() -> triggerOnUpdateWindowContent(window));
                    window.setContent(newContent);
                }
            }
        }

        boolean moved = window.getX() != x || window.getY() != y;

        if (resized || window.getX() != x || window.getY() != y) {
            window.setX(x);
            window.setY(y);
            window.setWidth(width);
            window.setHeight(height);
            triggerOnUpdateWindowGeometry(window, resized);

            if (moved) {
                notifyChildGeometryUpdate(window);
            }
        }

        if (resized && window.isInputOutput() && window.attributes.isMapped()) {
            window.sendEvent(new Expose(window));
        }
    }

    private void notifyChildGeometryUpdate(Window parent) {
        for (Window child : parent.getChildren()) {
            triggerOnUpdateWindowGeometry(child, false);
            notifyChildGeometryUpdate(child);
        }
    }

    /** Restack a window above all its siblings, as a WM would; Linux app sessions run without one. */
    public void raiseWindow(Window window) {
        if (window == null || window == rootWindow || window.getParent() == null) return;
        changeWindowZOrder(Window.StackMode.ABOVE, window, null);
    }

    private void changeWindowZOrder(Window.StackMode stackMode, Window window, Window sibling) {
        Window parent = window.getParent();
        switch (stackMode) {
            case ABOVE:
                parent.moveChildAbove(window, sibling);
                break;
            case BELOW:
                parent.moveChildBelow(window, sibling);
                break;
        }
        triggerOnChangeWindowZOrder(window);
    }

    public void configureWindow(Window window, Bitmask valueMask, XInputStream inputStream) throws XRequestError {
        short x = window.getX();
        short y = window.getY();
        short width = window.getWidth();
        short height = window.getHeight();
        short borderWidth = window.getBorderWidth();
        Window sibling = null;
        Window.StackMode stackMode = null;

        for (int index : valueMask) {
            switch (index) {
                case Window.FLAG_X:
                    x = (short)inputStream.readInt();
                    break;
                case Window.FLAG_Y:
                    y = (short)inputStream.readInt();
                    break;
                case Window.FLAG_WIDTH:
                    width = (short)inputStream.readInt();
                    break;
                case Window.FLAG_HEIGHT:
                    height = (short)inputStream.readInt();
                    break;
                case Window.FLAG_BORDER_WIDTH:
                    borderWidth = (short)inputStream.readInt();
                    break;
                case Window.FLAG_SIBLING:
                    sibling = getWindow(inputStream.readInt());
                    break;
                case Window.FLAG_STACK_MODE:
                    stackMode = Window.StackMode.values()[inputStream.readInt()];
                    break;
            }
        }

        if (width <= 0) throw new BadValue(width);
        if (height <= 0) throw new BadValue(height);

        Window parent = window.getParent();
        boolean overrideRedirect = window.attributes.isOverrideRedirect();
        // APP sessions have no real WM. Clients (GTK) often ConfigureWindow back to their
        // preferred size after we force-fill the freeform frame; applying that shrink leaves
        // X geometry / Present buffers smaller than the Android window → under-fill strips.
        // Keep sizable top-levels locked to the root (screen) size, matching forceGeometry.
        if (automanageTopLevel
                && parent == rootWindow
                && !overrideRedirect
                && window.isInputOutput()
                && width >= 200 && height >= 150
                && !keepAppDialogSize(window)) {
            short fillW = rootWindow.getWidth();
            short fillH = rootWindow.getHeight();
            if (width != fillW || height != fillH || x != 0 || y != 0) {
                android.util.Log.i(
                    "WindowManager",
                    "APP fill-lock win=0x" + Integer.toHexString(window.id)
                        + " client=" + width + "x" + height + "@" + x + "," + y
                        + " -> " + fillW + "x" + fillH);
            }
            x = 0;
            y = 0;
            width = fillW;
            height = fillH;
        }
        if (automanageTopLevel
                || !parent.hasEventListenerFor(Event.SUBSTRUCTURE_REDIRECT)
                || overrideRedirect) {
            changeWindowGeometry(window, x, y, width, height);

            window.setBorderWidth(borderWidth);
            if (stackMode != null) changeWindowZOrder(stackMode, window, sibling);

            Window previousSibling = window.previousSibling();
            window.sendEvent(Event.STRUCTURE_NOTIFY, new ConfigureNotify(window, window, previousSibling, x, y, width, height, borderWidth, overrideRedirect));
            parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new ConfigureNotify(parent, window, previousSibling, x, y, width, height, borderWidth, overrideRedirect));
        }
        else parent.sendEvent(Event.SUBSTRUCTURE_REDIRECT, new ConfigureRequest(parent, window, window.previousSibling(), x, y, width, height, borderWidth, stackMode, valueMask));
    }

    public void reparentWindow(Window window, Window newParent, short x, short y) {
        Window oldParent = window.getParent();
        if (oldParent != null) oldParent.removeChild(window);
        newParent.addChild(window);

        window.setX(x);
        window.setY(y);

        triggerOnUpdateWindowGeometry(window, false);
        notifyChildGeometryUpdate(window);
        triggerOnChangeWindowZOrder(window);
    }

    public Window findPointWindow(short rootX, short rootY) {
        return findPointWindow(rootWindow, rootX, rootY);
    }

    private Window findPointWindow(Window window, short rootX, short rootY) {
        if (!(window.attributes.isMapped() && window.containsPoint(rootX, rootY))) return null;
        Window child = window.getChildByCoords(rootX, rootY);
        return child != null ? findPointWindow(child, rootX, rootY) : window;
    }

    public void addOnWindowModificationListener(OnWindowModificationListener onWindowModificationListener) {
        onWindowModificationListeners.add(onWindowModificationListener);
    }

    public void removeOnWindowModificationListener(OnWindowModificationListener onWindowModificationListener) {
        onWindowModificationListeners.remove(onWindowModificationListener);
    }

    private void triggerOnMapWindow(Window window) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onMapWindow(window);
        }
    }

    private void triggerOnUnmapWindow(Window window) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onUnmapWindow(window);
        }
    }

    private void triggerOnChangeWindowZOrder(Window window) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onChangeWindowZOrder(window);
        }
    }

    protected void triggerOnUpdateWindowContent(Window window) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onUpdateWindowContent(window);
        }
    }

    protected void triggerOnUpdateWindowGeometry(Window window, boolean resized) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onUpdateWindowGeometry(window, resized);
        }
    }

    public void triggerOnUpdateWindowAttributes(Window window, Bitmask mask) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onUpdateWindowAttributes(window, mask);
        }
    }

    public void triggerOnModifyWindowProperty(Window window, Property property) {
        for (int i = onWindowModificationListeners.size()-1; i >= 0; i--) {
            onWindowModificationListeners.get(i).onModifyWindowProperty(window, property);
        }
    }

    /**
     * Resize/move a window as a WM would, without SubstructureRedirect or ResizeRedirect.
     * Used by Linux app sessions that run without openbox on Android X.
     * Must bypass {@link Event#RESIZE_REDIRECT}: otherwise geometry stays put while
     * ConfigureNotify lies about the new size and the guest stops painting.
     */
    public void forceGeometry(Window window, short x, short y, short width, short height) {
        if (window == null || window == rootWindow) return;
        if (width <= 0 || height <= 0) return;
        applyGeometry(window, x, y, width, height, /* honorResizeRedirect= */ false);
        window.setBorderWidth((short) 0);
        Window previousSibling = window.previousSibling();
        boolean overrideRedirect = window.attributes.isOverrideRedirect();
        window.sendEvent(Event.STRUCTURE_NOTIFY, new ConfigureNotify(window, window, previousSibling, x, y, width, height, (short) 0, overrideRedirect));
        Window parent = window.getParent();
        if (parent != null) {
            parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new ConfigureNotify(parent, window, previousSibling, x, y, width, height, (short) 0, overrideRedirect));
        }
    }

    /**
     * Re-send ConfigureNotify+Expose at the window's current size without reallocating.
     * Used after freeform resize when X geometry already matches but GTK/Mesa still
     * Present undersized buffers — a size nudge would wipe the drawable to white.
     */
    public void reannounceGeometry(Window window) {
        if (window == null || window == rootWindow) return;
        if (!window.isInputOutput() || !window.attributes.isMapped()) return;
        short x = window.getX();
        short y = window.getY();
        short width = window.getWidth();
        short height = window.getHeight();
        Window previousSibling = window.previousSibling();
        boolean overrideRedirect = window.attributes.isOverrideRedirect();
        window.sendEvent(Event.STRUCTURE_NOTIFY, new ConfigureNotify(window, window, previousSibling, x, y, width, height, (short) 0, overrideRedirect));
        Window parent = window.getParent();
        if (parent != null) {
            parent.sendEvent(Event.SUBSTRUCTURE_NOTIFY, new ConfigureNotify(parent, window, previousSibling, x, y, width, height, (short) 0, overrideRedirect));
        }
        window.sendEvent(new Expose(window));
    }

    /**
     * APP fill-lock stretches sizable top-levels to the screen. Steam's update UI
     * and fatal dialog are 480x176 transients; stretching them leaves a white
     * fullscreen until a tap expose, and bootstrap sits on the symlink line.
     */
    static boolean keepAppDialogSize(Window window) {
        if (window.getProperty(Atom.getId("WM_TRANSIENT_FOR")) != null) return true;
        Property types = window.getProperty(Atom.getId("_NET_WM_WINDOW_TYPE"));
        if (types == null || types.data == null) return false;
        int dialog = Atom.getId("_NET_WM_WINDOW_TYPE_DIALOG");
        int splash = Atom.getId("_NET_WM_WINDOW_TYPE_SPLASH");
        int count = types.data.capacity() / 4;
        for (int i = 0; i < count; i++) {
            int id = types.getInt(i);
            if (id == dialog || id == splash) return true;
        }
        return false;
    }

    /**
     * Grows or shrinks the root window drawable to a new screen size.
     * {@link #forceGeometry} refuses the root; Linux freeform resize needs this explicitly.
     */
    public void resizeRootWindow(short width, short height) {
        if (width <= 0 || height <= 0) return;
        if (rootWindow.getWidth() == width && rootWindow.getHeight() == height) return;

        Drawable content = rootWindow.getContent();
        if (content != null) {
            try {
                content.reallocate(width, height);
            } catch (IllegalStateException shared) {
                drawableManager.removeDrawable(content.id);
                Drawable newContent = drawableManager.createDrawable(
                    content.id, width, height, content.visual);
                newContent.setOnDrawListener(() -> triggerOnUpdateWindowContent(rootWindow));
                rootWindow.setContent(newContent);
            }
        }
        rootWindow.setWidth(width);
        rootWindow.setHeight(height);
        triggerOnUpdateWindowGeometry(rootWindow, true);
        rootWindow.sendEvent(
            Event.STRUCTURE_NOTIFY,
            new ConfigureNotify(
                rootWindow, rootWindow, null,
                (short) 0, (short) 0, width, height, (short) 0, false));
        if (rootWindow.attributes.isMapped()) {
            rootWindow.sendEvent(new Expose(rootWindow));
        }
    }
}
