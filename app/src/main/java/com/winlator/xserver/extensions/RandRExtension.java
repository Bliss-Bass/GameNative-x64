package com.winlator.xserver.extensions;

import static com.winlator.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;
import com.winlator.xserver.Atom;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.XClient;
import com.winlator.xserver.XServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Single-output RANDR for the in-process X server.
 *
 * Steam, SDL, and GTK query RANDR for the current mode. Without it they log
 * {@code extension "RANDR" missing} and keep going with a guessed size, which is
 * the stall Lineout hits after SteamRT starts. This reports one connected output
 * whose mode is the current {@link ScreenInfo}.
 */
public class RandRExtension implements Extension {
    public static final byte MAJOR_OPCODE = -99;
    public static final int SERVER_MAJOR = 1;
    public static final int SERVER_MINOR = 5;
    public static final int CRTC_ID = 0x100;
    public static final int OUTPUT_ID = 0x101;
    public static final int MODE_ID = 0x102;
    public static final String OUTPUT_NAME = "default";
    static final short REFRESH_HZ = 60;
    private static final short ROTATE_0 = 1;
    private static final byte CONNECTED = 0;
    private static final byte CONFIG_SUCCESS = 0;
    private static final int MODE_FLAGS = 0x00000005; // HSyncPositive | VSyncPositive

    private final XServer xServer;
    private byte firstEventId = 0;
    private byte firstErrorId = 0;

    public RandRExtension(XServer xServer) {
        this.xServer = xServer;
    }

    private static abstract class ClientOpcodes {
        private static final int QUERY_VERSION = 0;
        private static final int OLD_GET_SCREEN_INFO = 1;
        private static final int SET_SCREEN_CONFIG = 2;
        private static final int OLD_SCREEN_CHANGE_SELECT_INPUT = 3;
        private static final int SELECT_INPUT = 4;
        private static final int GET_SCREEN_INFO = 5;
        private static final int GET_SCREEN_SIZE_RANGE = 6;
        private static final int SET_SCREEN_SIZE = 7;
        private static final int GET_SCREEN_RESOURCES = 8;
        private static final int GET_OUTPUT_INFO = 9;
        private static final int LIST_OUTPUT_PROPERTIES = 10;
        private static final int QUERY_OUTPUT_PROPERTY = 11;
        private static final int CONFIGURE_OUTPUT_PROPERTY = 12;
        private static final int CHANGE_OUTPUT_PROPERTY = 13;
        private static final int DELETE_OUTPUT_PROPERTY = 14;
        private static final int GET_OUTPUT_PROPERTY = 15;
        private static final int CREATE_MODE = 16;
        private static final int DESTROY_MODE = 17;
        private static final int ADD_OUTPUT_MODE = 18;
        private static final int DELETE_OUTPUT_MODE = 19;
        private static final int GET_CRTC_INFO = 20;
        private static final int SET_CRTC_CONFIG = 21;
        private static final int GET_CRTC_GAMMA_SIZE = 22;
        private static final int GET_CRTC_GAMMA = 23;
        private static final int SET_CRTC_GAMMA = 24;
        private static final int GET_SCREEN_RESOURCES_CURRENT = 25;
        private static final int SET_CRTC_TRANSFORM = 26;
        private static final int GET_CRTC_TRANSFORM = 27;
        private static final int GET_PANNING = 28;
        private static final int SET_PANNING = 29;
        private static final int SET_OUTPUT_PRIMARY = 30;
        private static final int GET_OUTPUT_PRIMARY = 31;
        private static final int GET_PROVIDERS = 32;
        private static final int GET_PROVIDER_INFO = 33;
        private static final int GET_MONITORS = 42;
    }

    @Override
    public String getName() {
        return "RANDR";
    }

    @Override
    public byte getMajorOpcode() {
        return MAJOR_OPCODE;
    }

    @Override
    public int getNumEvents() {
        return 2;
    }

    @Override
    public int getNumErrors() {
        return 5;
    }

    @Override
    public void setFirstEventId(byte firstEventId) {
        this.firstEventId = firstEventId;
    }

    @Override
    public void setFirstErrorId(byte firstErrorId) {
        this.firstErrorId = firstErrorId;
    }

    @Override
    public byte getFirstEventId() {
        return firstEventId;
    }

    @Override
    public byte getFirstErrorId() {
        return firstErrorId;
    }

    ScreenInfo screen() {
        return xServer.screenInfo;
    }

    static int pad4(int length) {
        return (length + 3) & ~3;
    }

    static String modeName(ScreenInfo screen) {
        return (screen.width & 0xffff) + "x" + (screen.height & 0xffff);
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        int opcode = client.getRequestData() & 0xff;
        switch (opcode) {
            case ClientOpcodes.QUERY_VERSION:
                queryVersion(client, inputStream, outputStream);
                break;
            case ClientOpcodes.OLD_SCREEN_CHANGE_SELECT_INPUT:
            case ClientOpcodes.SELECT_INPUT:
            case ClientOpcodes.SET_SCREEN_SIZE:
            case ClientOpcodes.CONFIGURE_OUTPUT_PROPERTY:
            case ClientOpcodes.CHANGE_OUTPUT_PROPERTY:
            case ClientOpcodes.DELETE_OUTPUT_PROPERTY:
            case ClientOpcodes.DESTROY_MODE:
            case ClientOpcodes.ADD_OUTPUT_MODE:
            case ClientOpcodes.DELETE_OUTPUT_MODE:
            case ClientOpcodes.SET_CRTC_GAMMA:
            case ClientOpcodes.SET_CRTC_TRANSFORM:
            case ClientOpcodes.SET_OUTPUT_PRIMARY:
                inputStream.skip(client.getRemainingRequestLength());
                break;
            case ClientOpcodes.OLD_GET_SCREEN_INFO:
            case ClientOpcodes.GET_SCREEN_INFO:
                getScreenInfo(client, inputStream, outputStream);
                break;
            case ClientOpcodes.SET_SCREEN_CONFIG:
                setScreenConfig(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_SCREEN_SIZE_RANGE:
                getScreenSizeRange(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_SCREEN_RESOURCES:
            case ClientOpcodes.GET_SCREEN_RESOURCES_CURRENT:
                getScreenResources(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_OUTPUT_INFO:
                getOutputInfo(client, inputStream, outputStream);
                break;
            case ClientOpcodes.LIST_OUTPUT_PROPERTIES:
                listOutputProperties(client, inputStream, outputStream);
                break;
            case ClientOpcodes.QUERY_OUTPUT_PROPERTY:
                queryOutputProperty(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_OUTPUT_PROPERTY:
                getOutputProperty(client, inputStream, outputStream);
                break;
            case ClientOpcodes.CREATE_MODE:
                createMode(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_CRTC_INFO:
                getCrtcInfo(client, inputStream, outputStream);
                break;
            case ClientOpcodes.SET_CRTC_CONFIG:
                setCrtcConfig(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_CRTC_GAMMA_SIZE:
                getCrtcGammaSize(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_CRTC_GAMMA:
                getCrtcGamma(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_CRTC_TRANSFORM:
                getCrtcTransform(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_PANNING:
                getPanning(client, inputStream, outputStream);
                break;
            case ClientOpcodes.SET_PANNING:
                setPanning(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_OUTPUT_PRIMARY:
                getOutputPrimary(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_PROVIDERS:
                getProviders(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_PROVIDER_INFO:
                getProviderInfo(client, inputStream, outputStream);
                break;
            case ClientOpcodes.GET_MONITORS:
                getMonitors(client, inputStream, outputStream);
                break;
            default:
                // Later provider/lease requests are unused here. Reply-bearing
                // ones still need a 32-byte answer or the client waits forever.
                inputStream.skip(client.getRemainingRequestLength());
                if (expectsReply(opcode)) writeEmptyReply(client, outputStream);
                break;
        }
    }

    private static boolean expectsReply(int opcode) {
        switch (opcode) {
            case 33:
            case 36:
            case 37:
            case 41:
            case 45:
                return true;
            default:
                return false;
        }
    }

    private void queryVersion(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        int clientMajor = inputStream.readInt();
        inputStream.skip(client.getRemainingRequestLength());
        int major = Math.min(clientMajor, SERVER_MAJOR);
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(major);
            outputStream.writeInt(major < SERVER_MAJOR ? 0 : SERVER_MINOR);
            outputStream.writePad(16);
        }
    }

    private void getScreenInfo(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        int extra = 8 + 4;
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) ROTATE_0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(extra / 4);
            outputStream.writeInt(rootId(client));
            outputStream.writeInt(timestamp());
            outputStream.writeInt(timestamp());
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 0);
            outputStream.writeShort(ROTATE_0);
            outputStream.writeShort(REFRESH_HZ);
            outputStream.writeShort((short) 2);
            outputStream.writePad(2);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writeShort(screen.getWidthInMillimeters());
            outputStream.writeShort(screen.getHeightInMillimeters());
            outputStream.writeShort((short) 1);
            outputStream.writeShort(REFRESH_HZ);
        }
    }

    private void setScreenConfig(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(timestamp());
            outputStream.writeInt(timestamp());
            outputStream.writeInt(rootId(client));
            outputStream.writeShort((short) 0);
            outputStream.writePad(10);
        }
    }

    private void getScreenSizeRange(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writePad(16);
        }
    }

    private void getScreenResources(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        byte[] name = modeName(screen).getBytes(StandardCharsets.ISO_8859_1);
        int extra = 4 + 4 + 32 + pad4(name.length);
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(extra / 4);
            outputStream.writeInt(timestamp());
            outputStream.writeInt(timestamp());
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) name.length);
            outputStream.writePad(8);
            outputStream.writeInt(CRTC_ID);
            outputStream.writeInt(OUTPUT_ID);
            writeModeInfo(outputStream, screen, name.length);
            outputStream.write(name);
            outputStream.writePad(pad4(name.length) - name.length);
        }
    }

    private void getOutputInfo(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        byte[] name = OUTPUT_NAME.getBytes(StandardCharsets.ISO_8859_1);
        // GetOutputInfo's fixed reply is 36 bytes: nClones and nameLength sit
        // after the 32-byte X header, so length counts those four bytes too.
        int extra = 4 + 4 + 4 + pad4(name.length);
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(extra / 4);
            outputStream.writeInt(timestamp());
            outputStream.writeInt(CRTC_ID);
            outputStream.writeInt(screen.getWidthInMillimeters() & 0xffff);
            outputStream.writeInt(screen.getHeightInMillimeters() & 0xffff);
            outputStream.writeByte(CONNECTED);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) name.length);
            outputStream.writeInt(CRTC_ID);
            outputStream.writeInt(MODE_ID);
            outputStream.write(name);
            outputStream.writePad(pad4(name.length) - name.length);
        }
    }

    private void listOutputProperties(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort((short) 0);
            outputStream.writePad(22);
        }
    }

    private void queryOutputProperty(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        writeEmptyReply(client, outputStream);
    }

    private void getOutputProperty(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(0);
            outputStream.writeInt(0);
            outputStream.writeInt(0);
            outputStream.writePad(12);
        }
    }

    private void createMode(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(MODE_ID);
            outputStream.writePad(20);
        }
    }

    private void getCrtcInfo(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        int extra = 8;
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(extra / 4);
            outputStream.writeInt(timestamp());
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writeInt(MODE_ID);
            outputStream.writeShort(ROTATE_0);
            outputStream.writeShort(ROTATE_0);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeInt(OUTPUT_ID);
            outputStream.writeInt(OUTPUT_ID);
        }
    }

    private void setCrtcConfig(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(timestamp());
            outputStream.writePad(20);
        }
    }

    private void getCrtcGammaSize(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort((short) 0);
            outputStream.writePad(22);
        }
    }

    private void getCrtcGamma(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort((short) 0);
            outputStream.writePad(22);
        }
    }

    private void getCrtcTransform(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(16);
            writeIdentityTransform(outputStream);
            outputStream.writeByte((byte) 0);
            outputStream.writePad(3);
            writeIdentityTransform(outputStream);
            outputStream.writePad(4);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
        }
    }

    private void getPanning(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(1);
            outputStream.writeInt(timestamp());
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writePad(8);
        }
    }

    private void setPanning(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        setCrtcConfig(client, inputStream, outputStream);
    }

    private void getOutputPrimary(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(OUTPUT_ID);
            outputStream.writePad(20);
        }
    }

    private void getProviders(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(timestamp());
            outputStream.writeShort((short) 0);
            outputStream.writePad(18);
        }
    }

    private void getProviderInfo(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        writeEmptyReply(client, outputStream);
    }

    private void getMonitors(XClient client, XInputStream inputStream, XOutputStream outputStream)
            throws IOException {
        inputStream.skip(client.getRemainingRequestLength());
        ScreenInfo screen = screen();
        int extra = 24 + 4;
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(CONFIG_SUCCESS);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(extra / 4);
            outputStream.writeInt(timestamp());
            outputStream.writeInt(1);
            outputStream.writeInt(1);
            outputStream.writePad(12);
            outputStream.writeInt(Atom.internAtom(OUTPUT_NAME));
            outputStream.writeByte((byte) 1);
            outputStream.writeByte((byte) 1);
            outputStream.writeShort((short) 1);
            outputStream.writeShort((short) 0);
            outputStream.writeShort((short) 0);
            outputStream.writeShort(screen.width);
            outputStream.writeShort(screen.height);
            outputStream.writeInt(screen.getWidthInMillimeters() & 0xffff);
            outputStream.writeInt(screen.getHeightInMillimeters() & 0xffff);
            outputStream.writeInt(OUTPUT_ID);
        }
    }

    private void writeEmptyReply(XClient client, XOutputStream outputStream) throws IOException {
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte) 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writePad(24);
        }
    }

    private void writeModeInfo(XOutputStream outputStream, ScreenInfo screen, int nameLength) {
        int width = screen.width & 0xffff;
        int height = screen.height & 0xffff;
        int hTotal = width + 160;
        int vTotal = height + 20;
        outputStream.writeInt(MODE_ID);
        outputStream.writeShort((short) width);
        outputStream.writeShort((short) height);
        outputStream.writeInt(hTotal * vTotal * REFRESH_HZ);
        outputStream.writeShort((short) (width + 16));
        outputStream.writeShort((short) (width + 48));
        outputStream.writeShort((short) hTotal);
        outputStream.writeShort((short) 0);
        outputStream.writeShort((short) (height + 3));
        outputStream.writeShort((short) (height + 8));
        outputStream.writeShort((short) vTotal);
        outputStream.writeShort((short) nameLength);
        outputStream.writeInt(MODE_FLAGS);
    }

    private static void writeIdentityTransform(XOutputStream outputStream) {
        // FIX16.16 identity: 1, 0, 0 / 0, 1, 0 / 0, 0, 1
        outputStream.writeInt(1 << 16);
        outputStream.writeInt(0);
        outputStream.writeInt(0);
        outputStream.writeInt(0);
        outputStream.writeInt(1 << 16);
        outputStream.writeInt(0);
        outputStream.writeInt(0);
        outputStream.writeInt(0);
        outputStream.writeInt(1 << 16);
    }

    private static int rootId(XClient client) {
        return client.xServer.windowManager.rootWindow.id;
    }

    private static int timestamp() {
        return (int) (System.currentTimeMillis() & 0xffffffffL);
    }
}
