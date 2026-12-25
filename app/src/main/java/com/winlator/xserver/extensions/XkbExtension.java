package com.winlator.xserver.extensions;

import static com.winlator.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;
import com.winlator.xserver.XClient;

import java.io.IOException;

/**
 * Minimal XKEYBOARD so libxcb clients can keep the connection.
 *
 * Weston, SDL, and other xcb clients call {@code xcb_xkb_use_extension} after
 * QueryExtension. libxcb refuses to send a request for an extension the server
 * says it lacks and closes the socket, which then looks like MIT-SHM vanished.
 * Core keyboard events still carry the keys; this only answers the probes.
 */
public class XkbExtension implements Extension {
    public static final byte MAJOR_OPCODE = -98;
    public static final String NAME = "XKEYBOARD";
    public static final int SERVER_MAJOR = 1;
    public static final int SERVER_MINOR = 0;

    private byte firstEventId = 0;
    private byte firstErrorId = 0;

    private static abstract class ClientOpcodes {
        private static final int USE_EXTENSION = 0;
        private static final int SELECT_EVENTS = 1;
        private static final int GET_STATE = 3;
        private static final int LATCH_LOCK_STATE = 4;
        private static final int SET_CONTROLS = 6;
        private static final int SET_MAP = 8;
        private static final int SET_COMPAT_MAP = 10;
        private static final int SET_INDICATOR_MAP = 13;
        private static final int SET_NAMED_INDICATOR = 15;
        private static final int SET_NAMES = 17;
        private static final int SET_DEVICE_INFO = 22;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public byte getMajorOpcode() {
        return MAJOR_OPCODE;
    }

    @Override
    public int getNumEvents() {
        return 1;
    }

    @Override
    public int getNumErrors() {
        return 1;
    }

    @Override
    public void setFirstEventId(byte id) {
        this.firstEventId = id;
    }

    @Override
    public void setFirstErrorId(byte id) {
        this.firstErrorId = id;
    }

    @Override
    public byte getFirstEventId() {
        return firstEventId;
    }

    @Override
    public byte getFirstErrorId() {
        return firstErrorId;
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        int opcode = client.getRequestData() & 0xff;
        switch (opcode) {
            case ClientOpcodes.USE_EXTENSION:
                useExtension(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_STATE:
                getState(client, inputStream, outputStream);
                break;
            case ClientOpcodes.SELECT_EVENTS:
            case ClientOpcodes.LATCH_LOCK_STATE:
            case ClientOpcodes.SET_CONTROLS:
            case ClientOpcodes.SET_MAP:
            case ClientOpcodes.SET_COMPAT_MAP:
            case ClientOpcodes.SET_INDICATOR_MAP:
            case ClientOpcodes.SET_NAMED_INDICATOR:
            case ClientOpcodes.SET_NAMES:
            case ClientOpcodes.SET_DEVICE_INFO:
                inputStream.skip(client.getRemainingRequestLength());
                break;
            default:
                inputStream.skip(client.getRemainingRequestLength());
                writeEmptyReply(client, outputStream);
                break;
        }
    }

    private static void useExtension(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 1); // supported
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort((short) SERVER_MAJOR);
            outputStream.writeShort((short) SERVER_MINOR);
            outputStream.writePad(20);
        }
    }

    private static void getState(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0); // deviceID
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeByte((byte) 0); // mods
            outputStream.writeByte((byte) 0); // baseMods
            outputStream.writeByte((byte) 0); // latchedMods
            outputStream.writeByte((byte) 0); // lockedMods
            outputStream.writeByte((byte) 0); // group
            outputStream.writeByte((byte) 0); // lockedGroup
            outputStream.writeShort((short) 0); // baseGroup
            outputStream.writeShort((short) 0); // latchedGroup
            outputStream.writeByte((byte) 0); // compatState
            outputStream.writeByte((byte) 0); // grabMods
            outputStream.writeByte((byte) 0); // compatGrabMods
            outputStream.writeByte((byte) 0); // lookupMods
            outputStream.writeByte((byte) 0); // compatLookupMods
            outputStream.writeByte((byte) 0); // pad
            outputStream.writeShort((short) 0); // ptrBtnState
        }
    }

    private static void writeEmptyReply(XClient client, XOutputStream outputStream) throws IOException {
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writePad(24);
        }
    }
}
