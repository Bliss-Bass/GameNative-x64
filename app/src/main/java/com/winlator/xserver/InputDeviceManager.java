package com.winlator.xserver;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewConfiguration;

import com.winlator.winhandler.MouseEventFlags;
import com.winlator.winhandler.WinHandler;
import com.winlator.xserver.events.ButtonPress;
import com.winlator.xserver.events.ButtonRelease;
import com.winlator.xserver.events.EnterNotify;
import com.winlator.xserver.events.Event;
import com.winlator.xserver.events.KeyPress;
import com.winlator.xserver.events.KeyRelease;
import com.winlator.xserver.events.KeymapNotify;
import com.winlator.xserver.events.LeaveNotify;
import com.winlator.xserver.events.MappingNotify;
import com.winlator.xserver.events.MotionNotify;
import com.winlator.xserver.events.PointerWindowEvent;
import com.winlator.xserver.extensions.XInput2Extension;

public class InputDeviceManager implements Pointer.OnPointerMotionListener, Keyboard.OnKeyboardListener, WindowManager.OnWindowModificationListener, XResourceManager.OnResourceLifecycleListener {
    private static final byte MOUSE_WHEEL_DELTA = 120;
    private Window pointWindow;
    private final XServer xServer;
    private final Handler autoRepeatHandler = new Handler(Looper.getMainLooper());
    private byte currentRepeatingKeycode;
    private int currentRepeatingKeysym;
    private int repeatDelayMs = 500;
    private int repeatRateMs = 50;

    private final Runnable autoRepeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (xServer.keyboard.getPressedKeys().contains(currentRepeatingKeycode)) {
                onKeyPress(currentRepeatingKeycode, currentRepeatingKeysym);
                autoRepeatHandler.postDelayed(this, repeatRateMs);
            }
        }
    };

    /**
     * Called when the guest process is suspended (overlay/editor pause SIGSTOPs it). A suspended guest stops draining
     * its X socket, so the main-thread key auto-repeat ({@link #autoRepeatRunnable}) must be stopped here — otherwise
     * its next {@code onKeyPress} -> {@code Window.sendEvent} -> blocking {@code ClientSocket.write} to the
     * non-draining guest hangs the UI thread until an ANR. Clearing {@link #currentRepeatingKeycode} also stops the
     * runnable re-arming itself, since it only re-posts while its own keycode is still held.
     *
     * Deliberately does NOT clear {@code keyboard.getPressedKeys()}: this runs on the general overlay-suspend path
     * for every user, and dropping the held-key set desyncs the guest — {@code Keyboard.setKeyRelease} no-ops for a
     * keycode that isn't in the set, so a key held across the overlay would never send its KeyRelease and would stay
     * latched down inside the game. Pure local state — sends no X events. Call BEFORE suspending the guest.
     */
    public void onGuestSuspended() {
        autoRepeatHandler.removeCallbacks(autoRepeatRunnable);
        currentRepeatingKeycode = 0;
    }

    public InputDeviceManager(XServer xServer) {
        this.xServer = xServer;
        pointWindow = xServer.windowManager.rootWindow;
        xServer.windowManager.addOnWindowModificationListener(this);
        xServer.windowManager.addOnResourceLifecycleListener(this);
        xServer.pointer.addOnPointerMotionListener(this);
        xServer.keyboard.addOnKeyboardListener(this);

        repeatDelayMs = ViewConfiguration.getKeyRepeatTimeout();
        repeatRateMs = ViewConfiguration.getKeyRepeatDelay();
    }

    @Override
    public void onMapWindow(Window window) {
        updatePointWindow();
    }

    @Override
    public void onUnmapWindow(Window window) {
        updatePointWindow();
    }

    @Override
    public void onChangeWindowZOrder(Window window) {
        updatePointWindow();
    }

    @Override
    public void onUpdateWindowGeometry(Window window, boolean resized) {
        updatePointWindow();
    }

    @Override
    public void onCreateResource(XResource resource) {
        updatePointWindow();
    }

    @Override
    public void onFreeResource(XResource resource) {
        updatePointWindow();
    }

    private void updatePointWindow() {
        Window pointWindow = xServer.windowManager.findPointWindow(xServer.pointer.getClampedX(), xServer.pointer.getClampedY());
        this.pointWindow = pointWindow != null ? pointWindow : xServer.windowManager.rootWindow;
    }

    public Window getPointWindow() {
        return pointWindow;
    }

    /**
     * Core button delivery. Motion already goes through the grab listener; buttons
     * used to call Window.sendEvent, which only sees SelectInput. Wine's ClipCursor
     * grab asks for ButtonPress/Release on the grab mask, so hover worked and clicks
     * never reached the guest.
     */
    private void deliverPointerButton(Window eventWindow, int eventId, Event event) {
        Window grabWindow = xServer.grabManager.getWindow();
        EventListener grabListener = xServer.grabManager.getEventListener();
        boolean grabActive = grabWindow != null && grabWindow.attributes.isEnabled();
        boolean grabInterested = grabListener != null && grabListener.isInterestedIn(eventId);
        android.util.Log.d("MouseClickDbg", "deliver eventId=" + eventId
                + " eventWindow=" + (eventWindow != null ? eventWindow.id : -1)
                + " grabWindow=" + (grabWindow != null ? grabWindow.id : -1)
                + " ownerEvents=" + xServer.grabManager.isOwnerEvents()
                + " grabInterested=" + grabInterested
                + " grabMask=" + (grabListener != null ? grabListener.eventMask.getBits() : -1));
        // Match motion: an active grab delivers by the grab mask, not the grab
        // window's SelectInput. Wine ClipCursor grabs ButtonPress/Release on a
        // clip window that never selected those core events.
        if (grabActive) {
            if (xServer.grabManager.isOwnerEvents() && eventWindow != null
                    && eventWindow.attributes.isEnabled()) {
                eventWindow.sendEvent(eventId, event, xServer.grabManager.getClient());
                return;
            }
            if (grabInterested) {
                grabListener.sendEvent(event);
                return;
            }
        }
        if (eventWindow != null && eventWindow.attributes.isEnabled()) {
            eventWindow.sendEvent(eventId, event);
        }
    }

    private Window resolvePointerButtonWindow(int eventId) {
        Window grabWindow = xServer.grabManager.getWindow();
        if (grabWindow != null && grabWindow.attributes.isEnabled()) {
            return grabWindow;
        }
        Window eventWindow = pointWindow.getAncestorWithEventId(eventId);
        if (eventWindow == null && eventId != Event.BUTTON_PRESS) {
            eventWindow = pointWindow.getAncestorWithEventId(Event.BUTTON_PRESS);
        }
        return eventWindow;
    }

    private void sendEvent(Window window, int eventId, Event event) {
        Window grabWindow = xServer.grabManager.getWindow();
        if (grabWindow != null && grabWindow.attributes.isEnabled()) {
            EventListener eventListener = xServer.grabManager.getEventListener();
            if (xServer.grabManager.isOwnerEvents() && window != null) {
                window.sendEvent(eventId, event, xServer.grabManager.getClient());
            }
            else if (eventListener.isInterestedIn(eventId)) {
                eventListener.sendEvent(event);
            }
        }
        else if (window != null && window.attributes.isEnabled()) {
            window.sendEvent(eventId, event);
        }
    }

    private void sendEvent(Window window, Bitmask eventMask, Event event) {
        Window grabWindow = xServer.grabManager.getWindow();
        if (grabWindow != null && grabWindow.attributes.isEnabled()) {
            EventListener eventListener = xServer.grabManager.getEventListener();
            if (xServer.grabManager.isOwnerEvents() && window != null) {
                window.sendEvent(eventMask, event, eventListener.client);
            }
            else if (eventListener.isInterestedIn(eventMask)) {
                eventListener.sendEvent(event);
            }
        }
        else if (window != null && window.attributes.isEnabled()) {
            window.sendEvent(eventMask, event);
        }
    }

    public void sendEnterLeaveNotify(Window windowA, Window windowB, PointerWindowEvent.Mode mode) {
        if (windowA == windowB) return;
        short x = xServer.pointer.getX();
        short y = xServer.pointer.getY();

        short[] localPointA = windowA.rootPointToLocal(x, y);
        short[] localPointB = windowB.rootPointToLocal(x, y);

        boolean sameScreenAndFocus = windowB.isAncestorOf(xServer.windowManager.getFocusedWindow());
        PointerWindowEvent.Detail detailA = PointerWindowEvent.Detail.NONLINEAR;
        PointerWindowEvent.Detail detailB = PointerWindowEvent.Detail.NONLINEAR;

        if (windowA.isAncestorOf(windowB)) {
            detailA = PointerWindowEvent.Detail.ANCESTOR;
            detailB = PointerWindowEvent.Detail.INFERIOR;
        }
        else if (windowB.isAncestorOf(windowA)) {
            detailB = PointerWindowEvent.Detail.ANCESTOR;
            detailA = PointerWindowEvent.Detail.INFERIOR;
        }

        Bitmask keyButMask = getKeyButMask();
        sendEvent(windowA, Event.LEAVE_WINDOW, new LeaveNotify(detailA, xServer.windowManager.rootWindow, windowA, null, x, y, localPointA[0], localPointA[1], keyButMask, mode, sameScreenAndFocus));
        sendEvent(windowB, Event.ENTER_WINDOW, new EnterNotify(detailB, xServer.windowManager.rootWindow, windowB, null, x, y, localPointB[0], localPointB[1], keyButMask, mode, sameScreenAndFocus));
        sendEvent(windowB, Event.KEYMAP_STATE, new KeymapNotify());
    }

    @Override
    public void onPointerButtonPress(Pointer.Button button) {
        android.util.Log.d("MouseClickDbg", "X press begin " + button
                + " relative=" + xServer.isRelativeMouseMovement()
                + " grab=" + (xServer.grabManager.getWindow() != null));
        if (xServer.isRelativeMouseMovement()) {
            WinHandler winHandler = xServer.getWinHandler();
            int wheelDelta = button == Pointer.Button.BUTTON_SCROLL_UP ? MOUSE_WHEEL_DELTA : (button == Pointer.Button.BUTTON_SCROLL_DOWN ? -MOUSE_WHEEL_DELTA : 0);
            winHandler.mouseEvent(MouseEventFlags.getFlagFor(button, true), 0, 0, wheelDelta);
        }
        else {
            updatePointWindow();
            Window grabWindow = xServer.grabManager.getWindow();
            Window eventWindow = resolvePointerButtonWindow(Event.BUTTON_PRESS);
            if (grabWindow == null && eventWindow != null) {
                xServer.grabManager.activatePointerGrab(eventWindow);
            }

            android.util.Log.d("MouseClickDbg", "X press target grabWindow="
                    + (grabWindow != null ? grabWindow.id : -1)
                    + " enabled=" + (grabWindow != null && grabWindow.attributes.isEnabled())
                    + " eventWindow=" + (eventWindow != null ? eventWindow.id : -1)
                    + " pointWindow=" + (pointWindow != null ? pointWindow.id : -1));
            if (eventWindow != null && eventWindow.attributes.isEnabled()) {
                Bitmask eventMask = createPointerEventMask();
                eventMask.unset(button.flag());

                short x = xServer.pointer.getX();
                short y = xServer.pointer.getY();
                short[] localPoint = eventWindow.rootPointToLocal(x, y);

                Window child = eventWindow.isAncestorOf(pointWindow) ? pointWindow : null;
                deliverPointerButton(
                        eventWindow,
                        Event.BUTTON_PRESS,
                        new ButtonPress(button.code(), xServer.windowManager.rootWindow, eventWindow, child, x, y, localPoint[0], localPoint[1], eventMask));
            }
            emitXiPointer(XInput2Extension.XI_BUTTON_PRESS, button.code());
        }
    }

    /**
     * Reports X11 state before release, although Pointer has already cleared the button.
     * Owner-events use normal delivery only for the grab client; otherwise use its grab window.
     */
    @Override
    public void onPointerButtonRelease(Pointer.Button button) {
        if (xServer.isRelativeMouseMovement()) {
            WinHandler winHandler = xServer.getWinHandler();
            winHandler.mouseEvent(MouseEventFlags.getFlagFor(button, false), 0, 0, 0);
        }
        else {
            updatePointWindow();
            // Pointer already cleared the button; X11 ButtonRelease state is pre-transition.
            Bitmask keyButMask = getKeyButMask();
            keyButMask.set(button.flag());

            // Owner-events deliver to the window under the pointer when the grab client
            // selected ButtonRelease there; otherwise the grab window. Wine ClipCursor
            // still needs deliverPointerButton so a grab mask can receive the release
            // even when the clip window never SelectInput'd ButtonRelease.
            Window grabWindow = xServer.grabManager.getWindow();
            Window window = grabWindow == null || xServer.grabManager.isOwnerEvents()
                    ? pointWindow.getAncestorWithEventId(Event.BUTTON_RELEASE) : null;
            if (window == null && (grabWindow == null || xServer.grabManager.isOwnerEvents())) {
                window = pointWindow.getAncestorWithEventId(Event.BUTTON_PRESS);
            }
            XClient grabClient = xServer.grabManager.getClient();
            if (grabWindow != null && window != null && grabClient != null
                    && !grabClient.isInterestedIn(Event.BUTTON_RELEASE, window)
                    && !grabClient.isInterestedIn(Event.BUTTON_PRESS, window)) {
                window = null;
            }

            Window eventWindow = window != null ? window : grabWindow;
            if (eventWindow == null) {
                eventWindow = resolvePointerButtonWindow(Event.BUTTON_RELEASE);
            }

            if (eventWindow != null && eventWindow.attributes.isEnabled()) {
                short x = xServer.pointer.getX();
                short y = xServer.pointer.getY();
                short[] localPoint = eventWindow.rootPointToLocal(x, y);
                Window child = eventWindow.isAncestorOf(pointWindow) ? pointWindow : null;
                deliverPointerButton(
                        eventWindow,
                        Event.BUTTON_RELEASE,
                        new ButtonRelease(
                                button.code(),
                                xServer.windowManager.rootWindow,
                                eventWindow,
                                child,
                                x,
                                y,
                                localPoint[0],
                                localPoint[1],
                                keyButMask));
            }

            if (xServer.pointer.getButtonMask().isEmpty() && xServer.grabManager.isReleaseWithButtons()) {
                xServer.grabManager.deactivatePointerGrab();
            }
            emitXiPointer(XInput2Extension.XI_BUTTON_RELEASE, button.code());
        }
    }

    @Override
    public void onPointerMove(short x, short y) {
        updatePointWindow();
        Bitmask eventMask = createPointerEventMask();
        Window grabWindow = xServer.grabManager.getWindow();
        Window window = grabWindow == null || xServer.grabManager.isOwnerEvents() ? pointWindow.getAncestorWithEventMask(eventMask) : null;

        if (grabWindow != null || window != null) {
            Window eventWindow = window != null ? window : grabWindow;
            short[] localPoint = eventWindow.rootPointToLocal(x, y);

            Window child = eventWindow.isAncestorOf(pointWindow) ? pointWindow : null;
            sendEvent(window, eventMask, new MotionNotify(false, xServer.windowManager.rootWindow, eventWindow, child, x, y, localPoint[0], localPoint[1], getKeyButMask()));
        }
        emitXiPointer(XInput2Extension.XI_MOTION, 0);
    }

    @Override
    public void onKeyPress(byte keycode, int keysym) {
        Window focusedWindow = xServer.windowManager.getFocusedWindow();
        if (focusedWindow == null) return;
        updatePointWindow();

        Window eventWindow = null;
        Window child = null;
        if (focusedWindow == pointWindow) {
            // isAncestorOf(self) is false by design; same-window focus still delivers keys.
            if (focusedWindow.hasEventListenerFor(Event.KEY_PRESS)) {
                eventWindow = focusedWindow;
            } else {
                eventWindow = findDescendantWithEventId(focusedWindow, Event.KEY_PRESS);
            }
        } else if (focusedWindow.isAncestorOf(pointWindow)) {
            eventWindow = pointWindow.getAncestorWithEventId(Event.KEY_PRESS, focusedWindow);
            child = eventWindow != null && eventWindow.isAncestorOf(pointWindow) ? pointWindow : null;
        }
        if (eventWindow == null) {
            if (focusedWindow.hasEventListenerFor(Event.KEY_PRESS)) {
                eventWindow = focusedWindow;
            } else {
                // Linux clients often focus a shell window while KeyPress is on a child VT.
                eventWindow = findDescendantWithEventId(focusedWindow, Event.KEY_PRESS);
            }
        }
        if (eventWindow == null) {
            return;
        }

        if (!eventWindow.attributes.isEnabled()) return;

        Bitmask keyButMask = getKeyButMask();
        short x = xServer.pointer.getX();
        short y = xServer.pointer.getY();
        short[] localPoint = eventWindow.rootPointToLocal(x, y);

        if (keysym != 0 && !xServer.keyboard.hasKeysym(keycode, keysym)) {
            xServer.keyboard.setKeysyms(keycode, keysym, keysym);
            eventWindow.sendEvent(new MappingNotify(MappingNotify.Request.KEYBOARD, keycode, 1));
        }

        eventWindow.sendEvent(Event.KEY_PRESS, new KeyPress(keycode, xServer.windowManager.rootWindow, eventWindow, child, x, y, localPoint[0], localPoint[1], keyButMask));

        autoRepeatHandler.removeCallbacks(autoRepeatRunnable);
        currentRepeatingKeycode = keycode;
        currentRepeatingKeysym = keysym;
        autoRepeatHandler.postDelayed(autoRepeatRunnable, repeatDelayMs);
    }

    @Override
    public void onKeyRelease(byte keycode) {
        if (keycode == currentRepeatingKeycode) {
            autoRepeatHandler.removeCallbacks(autoRepeatRunnable);
        }

        Window focusedWindow = xServer.windowManager.getFocusedWindow();
        if (focusedWindow == null) return;
        updatePointWindow();

        Window eventWindow = null;
        Window child = null;
        if (focusedWindow == pointWindow) {
            if (focusedWindow.hasEventListenerFor(Event.KEY_RELEASE)) {
                eventWindow = focusedWindow;
            } else {
                eventWindow = findDescendantWithEventId(focusedWindow, Event.KEY_RELEASE);
            }
        } else if (focusedWindow.isAncestorOf(pointWindow)) {
            eventWindow = pointWindow.getAncestorWithEventId(Event.KEY_RELEASE, focusedWindow);
            child = eventWindow != null && eventWindow.isAncestorOf(pointWindow) ? pointWindow : null;
        }
        if (eventWindow == null) {
            if (focusedWindow.hasEventListenerFor(Event.KEY_RELEASE)) {
                eventWindow = focusedWindow;
            } else {
                eventWindow = findDescendantWithEventId(focusedWindow, Event.KEY_RELEASE);
            }
        }
        if (eventWindow == null) return;

        if (!eventWindow.attributes.isEnabled()) return;

        Bitmask keyButMask = getKeyButMask();
        short x = xServer.pointer.getX();
        short y = xServer.pointer.getY();
        short[] localPoint = eventWindow.rootPointToLocal(x, y);

        eventWindow.sendEvent(Event.KEY_RELEASE, new KeyRelease(keycode, xServer.windowManager.rootWindow, eventWindow, child, x, y, localPoint[0], localPoint[1], keyButMask));
    }

    /** Depth-first search for a mapped descendant that selected [eventId] (e.g. xterm VT). */
    private static Window findDescendantWithEventId(Window root, int eventId) {
        if (root == null) return null;
        for (Window child : root.getChildren()) {
            if (!child.attributes.isMapped()) continue;
            if (child.hasEventListenerFor(eventId)) return child;
            Window nested = findDescendantWithEventId(child, eventId);
            if (nested != null) return nested;
        }
        return null;
    }

    private Bitmask createPointerEventMask() {
        Bitmask eventMask = new Bitmask();
        eventMask.set(Event.POINTER_MOTION);

        Bitmask buttonMask = xServer.pointer.getButtonMask();
        if (!buttonMask.isEmpty()) {
            eventMask.set(Event.BUTTON_MOTION);

            if (buttonMask.isSet(Pointer.Button.BUTTON_LEFT.flag())) {
                eventMask.set(Event.BUTTON1_MOTION);
            }
            if (buttonMask.isSet(Pointer.Button.BUTTON_MIDDLE.flag())) {
                eventMask.set(Event.BUTTON2_MOTION);
            }
            if (buttonMask.isSet(Pointer.Button.BUTTON_RIGHT.flag())) {
                eventMask.set(Event.BUTTON3_MOTION);
            }
            if (buttonMask.isSet(Pointer.Button.BUTTON_SCROLL_UP.flag())) {
                eventMask.set(Event.BUTTON4_MOTION);
            }
            if (buttonMask.isSet(Pointer.Button.BUTTON_SCROLL_DOWN.flag())) {
                eventMask.set(Event.BUTTON5_MOTION);
            }
        }
        return eventMask;
    }

    /** XI2 pointer event for clients that selected it and ignore core clicks. */
    private void emitXiPointer(int evtype, int detail) {
        if (xServer.isRelativeMouseMovement() || pointWindow == null) return;
        XInput2Extension xi = xServer.getExtension(XInput2Extension.MAJOR_OPCODE);
        if (xi == null) return;
        int bits = 0;
        for (Pointer.Button button : Pointer.Button.values()) {
            if (xServer.pointer.isButtonPressed(button)) bits |= 1 << (button.code() - 1);
        }
        xi.emitDevicePointer(evtype, pointWindow, detail & 0xff,
                xServer.pointer.getX(), xServer.pointer.getY(), bits);
    }

    public Bitmask getKeyButMask() {
        Bitmask keyButMask = new Bitmask();
        keyButMask.join(xServer.pointer.getButtonMask());
        keyButMask.join(xServer.keyboard.getModifiersMask());
        return keyButMask;
    }
}
