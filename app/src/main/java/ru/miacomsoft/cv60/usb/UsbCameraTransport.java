package ru.miacomsoft.cv60.usb;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Log;

import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Low-level USB transport for the HA CAM / HUAWEI CV60 camera.
 *
 * <p>The camera exposes one vendor interface with a bulk-OUT endpoint for
 * 31-byte SCSI-like command blocks and a bulk-IN endpoint for data plus a
 * 13-byte CSW.  The implementation is a cleaned-up port of the transport
 * logic recovered from the decompiled application.</p>
 */
public final class UsbCameraTransport {
    private static final String TAG = "CV60-USB";

    public static final int VENDOR_ID = 0x12D1;
    public static final int PRODUCT_ID = 0x109B;

    private static final int STATE_CLOSED = 0;
    private static final int STATE_OPEN = 3;

    private static final int MAIN_RESPONSE_SIZE = 65536;
    private static final int SHORT_RESPONSE_SIZE = 64;
    private static final int BULK_BUFFER_SIZE = 16384;
    private static final int DEFAULT_TIMEOUT_MS = 2000;
    private static final int SCSI_RESET_REQUEST = 0xFF;
    private static final byte[] KEEP_ALIVE_COMMAND = {0x7A, 0x03, (byte) 0xFF};

    private final UsbManager usbManager;
    private final Semaphore ioLock = new Semaphore(1, true);
    private final Random random = new Random();
    private final byte[] responseBuffer = new byte[MAIN_RESPONSE_SIZE];
    private final byte[] shortResponseBuffer = new byte[SHORT_RESPONSE_SIZE];
    private final byte[] bulkBuffer = new byte[BULK_BUFFER_SIZE];

    private volatile int state = STATE_CLOSED;
    private volatile int lastResponseLength = -1;

    private UsbDevice device;
    private UsbInterface usbInterface;
    private UsbEndpoint bulkInEndpoint;
    private UsbEndpoint bulkOutEndpoint;
    private UsbDeviceConnection connection;

    private ScheduledExecutorService keepAliveExecutor;
    private volatile boolean keepAliveRunning;
    private int keepAliveFailures;

    public UsbCameraTransport(Context context) {
        this.usbManager = (UsbManager) context.getApplicationContext()
                .getSystemService(Context.USB_SERVICE);
    }

    public static UsbDevice findCamera(Context context) {
        UsbManager manager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        return findCamera(manager);
    }

    public static UsbDevice findCamera(UsbManager manager) {
        if (manager == null) {
            return null;
        }
        for (UsbDevice candidate : manager.getDeviceList().values()) {
            if (candidate.getVendorId() == VENDOR_ID
                    && candidate.getProductId() == PRODUCT_ID) {
                return candidate;
            }
        }
        return null;
    }

    public boolean isOpen() {
        return state == STATE_OPEN && connection != null;
    }

    public boolean open(UsbDevice target) {
        if (target == null || usbManager == null) {
            return false;
        }
        if (!usbManager.hasPermission(target)) {
            Log.w(TAG, "USB permission is not granted");
            return false;
        }
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            if (state != STATE_CLOSED) {
                Log.w(TAG, "Transport is already open");
                return false;
            }
            if (!findBulkInterface(target)) {
                return false;
            }
            UsbDeviceConnection opened = usbManager.openDevice(target);
            if (opened == null) {
                Log.e(TAG, "openDevice() returned null");
                return false;
            }
            if (!opened.claimInterface(usbInterface, true)) {
                Log.e(TAG, "claimInterface() failed");
                opened.close();
                return false;
            }
            this.connection = opened;
            this.device = target;
            this.state = STATE_OPEN;
            Log.i(TAG, "Opened USB camera " + Integer.toHexString(target.getVendorId())
                    + ":" + Integer.toHexString(target.getProductId()));
            return true;
        } finally {
            ioLock.release();
        }
    }

    private boolean findBulkInterface(UsbDevice target) {
        UsbEndpoint in = null;
        UsbEndpoint out = null;
        UsbInterface selected = null;
        for (int i = 0; i < target.getInterfaceCount(); i++) {
            UsbInterface candidateInterface = target.getInterface(i);
            in = null;
            out = null;
            for (int j = 0; j < candidateInterface.getEndpointCount(); j++) {
                UsbEndpoint endpoint = candidateInterface.getEndpoint(j);
                if (endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    continue;
                }
                if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) {
                    in = endpoint;
                } else if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT) {
                    out = endpoint;
                }
            }
            if (in != null && out != null) {
                selected = candidateInterface;
                break;
            }
        }
        if (selected == null) {
            Log.e(TAG, "No interface with bulk-IN and bulk-OUT endpoints");
            return false;
        }
        this.usbInterface = selected;
        this.bulkInEndpoint = in;
        this.bulkOutEndpoint = out;
        return true;
    }

    public void close() {
        stopKeepAlive();
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            if (connection != null) {
                try {
                    if (usbInterface != null) {
                        connection.releaseInterface(usbInterface);
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "releaseInterface failed", e);
                }
                try {
                    connection.close();
                } catch (RuntimeException e) {
                    Log.w(TAG, "USB close failed", e);
                }
            }
            connection = null;
            device = null;
            usbInterface = null;
            bulkInEndpoint = null;
            bulkOutEndpoint = null;
            state = STATE_CLOSED;
            lastResponseLength = -1;
        } finally {
            ioLock.release();
        }
    }

    /**
     * Sends a command whose data stage is read into the main response buffer.
     *
     * @return number of data-stage bytes, -3 on USB timeout/error, -1 on
     * protocol error or a disconnected transport
     */
    public int sendCommand(byte[] command) {
        return sendCommand(command, false, DEFAULT_TIMEOUT_MS);
    }

    public int sendCommand(byte[] command, int timeoutMs) {
        return sendCommand(command, false, timeoutMs);
    }

    /**
     * Used by the 500 ms keep-alive command.  It deliberately uses the
     * 64-byte buffer so it can never overwrite the 64 KiB response used by
     * normal camera commands.
     */
    public int sendCommand(byte[] command, boolean shortBuffer) {
        return sendCommand(command, shortBuffer, DEFAULT_TIMEOUT_MS);
    }

    private int sendCommand(byte[] command, boolean shortBuffer, int timeoutMs) {
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
        try {
            if (state != STATE_OPEN) {
                Log.w(TAG, "sendCommand while transport is closed");
                return -1;
            }
            byte[] target = shortBuffer ? shortResponseBuffer : responseBuffer;
            int targetCapacity = shortBuffer ? SHORT_RESPONSE_SIZE : MAIN_RESPONSE_SIZE;
            int expectedLength = shortBuffer ? SHORT_RESPONSE_SIZE : MAIN_RESPONSE_SIZE;
            lastResponseLength = -1;

            ScsiCommandBuilder builder =
                    new ScsiCommandBuilder(expectedLength, (byte) 0x80, newTag());
            builder.setCommand(command);
            byte[] scsiCommand = builder.build();

            int written = bulkTransfer(bulkOutEndpoint, scsiCommand, 31, timeoutMs);
            if (written < 0) {
                Log.w(TAG, "Bulk OUT failed for command " + command[0]);
                return -3;
            }

            int total = 0;
            while (true) {
                int received = bulkTransfer(bulkInEndpoint, bulkBuffer, BULK_BUFFER_SIZE,
                        timeoutMs);
                if (received < 0) {
                    Log.w(TAG, "Bulk IN failed for command " + command[0]);
                    return -3;
                }
                if (received == 0) {
                    Log.w(TAG, "Bulk IN returned 0 bytes");
                    return -1;
                }
                if (isCsw(bulkBuffer, received, builder.getTag())) {
                    int payloadBytes = received - 13;
                    if (payloadBytes > 0) {
                        if (total + payloadBytes > targetCapacity) {
                            Log.w(TAG, "Response data stage too large");
                            return -1;
                        }
                        System.arraycopy(bulkBuffer, 0, target, total, payloadBytes);
                        total += payloadBytes;
                    }
                    lastResponseLength = total;
                    return total;
                }
                if (total + received > targetCapacity) {
                    Log.w(TAG, "Response buffer overflow");
                    return -1;
                }
                System.arraycopy(bulkBuffer, 0, target, total, received);
                total += received;
            }
        } finally {
            ioLock.release();
        }
    }

    /**
     * Sends a host-to-device data stage followed by the CSW.
     *
     * @return 0 on success, -1 on error
     */
    public int sendData(byte[] command, byte[] data, int length) {
        if (length < 0 || length > MAIN_RESPONSE_SIZE || data == null
                || length > data.length) {
            return -1;
        }
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
        try {
            if (state != STATE_OPEN) {
                return -1;
            }
            ScsiCommandBuilder builder =
                    new ScsiCommandBuilder(length, (byte) 0x00, newTag());
            builder.setCommand(command);
            byte[] scsiCommand = builder.build();
            if (bulkTransfer(bulkOutEndpoint, scsiCommand, 31, DEFAULT_TIMEOUT_MS) < 0) {
                Log.w(TAG, "Bulk OUT command failed for data write");
                return -1;
            }
            int offset = 0;
            int remaining = length;
            while (remaining > 0) {
                int chunk = Math.min(remaining, BULK_BUFFER_SIZE);
                System.arraycopy(data, offset, bulkBuffer, 0, chunk);
                int sent = bulkTransfer(bulkOutEndpoint, bulkBuffer, chunk,
                        DEFAULT_TIMEOUT_MS);
                if (sent != chunk) {
                    Log.w(TAG, "Bulk OUT data failed: " + sent + " of " + chunk);
                    return -1;
                }
                offset += chunk;
                remaining -= chunk;
            }
            int received = bulkTransfer(bulkInEndpoint, bulkBuffer, BULK_BUFFER_SIZE,
                    DEFAULT_TIMEOUT_MS);
            if (received < 13 || !isCswSignature(bulkBuffer, received)) {
                Log.w(TAG, "Invalid CSW after data write");
                return -1;
            }
            return 0;
        } finally {
            ioLock.release();
        }
    }

    private int bulkTransfer(UsbEndpoint endpoint, byte[] buffer, int length, int timeoutMs) {
        if (connection == null || endpoint == null) {
            return -1;
        }
        return connection.bulkTransfer(endpoint, buffer, length, timeoutMs);
    }

    private boolean isCsw(byte[] data, int length, int expectedTag) {
        if (!isCswSignature(data, length)) {
            return false;
        }
        int start = length - 13;
        return data[start + 4] == (byte) (expectedTag >> 24)
                && data[start + 5] == (byte) (expectedTag >> 16)
                && data[start + 6] == (byte) (expectedTag >> 8)
                && data[start + 7] == (byte) expectedTag;
    }

    private boolean isCswSignature(byte[] data, int length) {
        if (length < 13) {
            return false;
        }
        int start = length - 13;
        return data[start] == 'U'
                && data[start + 1] == 'S'
                && data[start + 2] == 'B'
                && data[start + 3] == 'S';
    }

    private int newTag() {
        int tag = random.nextInt();
        return tag == 0 ? 1 : tag;
    }

    public byte readByte(int offset) {
        if (offset < 0 || offset >= responseBuffer.length) {
            return 0;
        }
        return responseBuffer[offset];
    }

    public byte[] readBytes(int offset, int length) {
        if (offset < 0 || length <= 0 || offset + length > responseBuffer.length) {
            return new byte[0];
        }
        byte[] result = new byte[length];
        System.arraycopy(responseBuffer, offset, result, 0, length);
        return result;
    }

    public int readIntLE(int offset, int length) {
        byte[] bytes = readBytes(offset, length);
        if (length == 2 && bytes.length == 2) {
            return (bytes[0] & 0xFF) | ((bytes[1] & 0xFF) << 8);
        }
        if (length == 4 && bytes.length == 4) {
            return (bytes[0] & 0xFF)
                    | ((bytes[1] & 0xFF) << 8)
                    | ((bytes[2] & 0xFF) << 16)
                    | ((bytes[3] & 0xFF) << 24);
        }
        return 0;
    }

    public int getLastResponseLength() {
        return lastResponseLength;
    }

    public int resetScsi() {
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
        try {
            if (state != STATE_OPEN || connection == null || usbInterface == null) {
                return 0;
            }
            int result = connection.controlTransfer(0x21, SCSI_RESET_REQUEST, 0,
                    usbInterface.getId(), null, 0, DEFAULT_TIMEOUT_MS);
            return result < 0 ? -1 : 0;
        } finally {
            ioLock.release();
        }
    }

    public int reconnect() {
        try {
            ioLock.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
        try {
            if (connection != null) {
                connection.close();
                connection = null;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (device == null || usbManager == null) {
                return -1;
            }
            UsbDeviceConnection opened = usbManager.openDevice(device);
            if (opened == null) {
                return -1;
            }
            if (!opened.claimInterface(usbInterface, true)) {
                opened.close();
                return -1;
            }
            connection = opened;
            state = STATE_OPEN;
            return 0;
        } finally {
            ioLock.release();
        }
    }

    /**
     * The camera firmware expects this tiny command every 500 ms while the
     * communication channel is open.  Without it the camera may enter
     * power-save mode between UI commands.
     */
    public void startKeepAlive() {
        if (keepAliveRunning) {
            return;
        }
        keepAliveRunning = true;
        keepAliveExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cv60-keepalive");
            thread.setDaemon(true);
            return thread;
        });
        keepAliveExecutor.scheduleWithFixedDelay(() -> {
            if (!keepAliveRunning || state != STATE_OPEN) {
                return;
            }
            int result = sendCommand(KEEP_ALIVE_COMMAND, true, DEFAULT_TIMEOUT_MS);
            if (result == -1 || result == -3) {
                keepAliveFailures++;
                if (keepAliveFailures == 1 || keepAliveFailures % 20 == 0) {
                    Log.w(TAG, "Keep-alive failed, count=" + keepAliveFailures);
                }
            } else {
                keepAliveFailures = 0;
            }
        }, 500, 500, TimeUnit.MILLISECONDS);
    }

    public void stopKeepAlive() {
        keepAliveRunning = false;
        ScheduledExecutorService executor = keepAliveExecutor;
        keepAliveExecutor = null;
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
