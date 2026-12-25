package com.winlator.xserver.events;

import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;

import java.io.IOException;

/**
 * X11 KeymapNotify (event code 11).
 *
 * The protocol sends this immediately after FocusIn or EnterNotify. Weston
 * asserts that the next event after FocusIn is KeymapNotify.
 */
public class KeymapNotify extends Event {
    public KeymapNotify() {
        super(11);
    }

    @Override
    public void send(short sequenceNumber, XOutputStream outputStream) throws IOException {
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(code);
            // 31 bytes of key state; QueryKeymap on this server is likewise empty.
            outputStream.writePad(31);
        }
    }
}
