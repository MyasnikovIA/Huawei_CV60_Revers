package ru.miacomsoft.cv60.camera;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

import ru.miacomsoft.cv60.usb.UsbCameraTransport;

/**
 * Synchronous, readable implementation of the HUAWEI CV60 camera protocol.
 *
 * <p>All methods are intended to be called from one worker thread.  The
 * protocol command IDs are the same numbers used in the decompiled app; they
 * are written as constants here so the code is easy to search.</p>
 */
public final class Huawei360Camera {
    private static final String TAG = "CV60-Camera";

    private static final int CMD_PREFIX_USB = 0x7A;
    private static final int CMD_PREFIX_SETTING = 0x7B;

    // Command bytes [1] and [2] of the 16-byte USB command block.
    private static final int CMD_OPEN_COMMUNICATION = 0x0001;
    private static final int CMD_CLOSE_COMMUNICATION = 0x0002;
    private static final int CMD_START_LIVE_VIEW = 0x0101;
    private static final int CMD_STOP_LIVE_VIEW = 0x0102;
    private static final int CMD_TAKE_PICTURE = 0x0105;
    private static final int CMD_GET_LIVE_FRAME = 0x0501;
    private static final int CMD_GET_PICTURE = 0x0502;
    private static final int CMD_GET_THUMBNAIL = 0x0503;
    private static final int CMD_GET_PICTURE_DONE = 0x0582;
    private static final int CMD_CHECK_START_LIVE_VIEW = 0x0201;
    private static final int CMD_CHECK_STOP_LIVE_VIEW = 0x0202;
    private static final int CMD_CHECK_PICTURE_STATUS = 0x0205;
    private static final int CMD_SET_PHOTO_RESOLUTION = 0x0403;
    private static final int CMD_SET_VIDEO_RESOLUTION = 0x0404;
    private static final int CMD_SET_LOGO_TYPE = 0x0411;

    private static final int COMMAND_TIMEOUT_MS = 15000;
    private static final int FRAME_TIMEOUT_MS = 15000;
    private static final int PICTURE_TIMEOUT_MS = 30000;
    private static final int PICTURE_DOWNLOAD_TIMEOUT_MS = 120000;
    private static final int MAX_FRAME_SIZE = 1024 * 1024;
    private static final int MAX_PHOTO_SIZE = 64 * 1024 * 1024;

    private final UsbCameraTransport transport;
    private final byte[] frameScratch = new byte[MAX_FRAME_SIZE];

    private volatile boolean liveViewRunning;

    public Huawei360Camera(Context context) {
        this.transport = new UsbCameraTransport(context);
    }

    public boolean isLiveViewRunning() {
        return liveViewRunning;
    }

    public void open(UsbDevice device) throws CameraException {
        if (!transport.open(device)) {
            throw new CameraException("Не удалось открыть USB-устройство камеры");
        }
        openCommunication();
    }

    public void close() {
        if (liveViewRunning) {
            try {
                stopLiveView();
            } catch (CameraException e) {
                Log.w(TAG, "stopLiveView during close failed", e);
            }
        }
        closeCommunicationQuietly();
        transport.close();
    }

    public void openCommunication() throws CameraException {
        if (!transport.isOpen()) {
            throw new CameraException("USB-транспорт не открыт");
        }
        // The original core resets the SCSI transport before the first open
        // command.  If the reset fails it reopens the USB connection.
        if (transport.resetScsi() != 0) {
            if (transport.reconnect() != 0) {
                throw new CameraException("Не удалось переинициализировать USB-соединение");
            }
        }

        byte[] command = usbCommand(CMD_OPEN_COMMUNICATION);
        command[8] = 0x00;

        long deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        int lastStatus = -1;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(command);
            if (dataLength >= 0) {
                lastStatus = statusByte();
                if (lastStatus == 0) {
                    transport.startKeepAlive();
                    Log.i(TAG, "Communication opened");
                    return;
                }
                if (isBusyStatus(lastStatus)) {
                    sleep(50);
                    continue;
                }
            }
            sleep(50);
        }
        throw new CameraException("Камера не открыла канал связи (status=" + lastStatus + ")");
    }

    public void closeCommunication() {
        if (!transport.isOpen()) {
            transport.stopKeepAlive();
            return;
        }
        byte[] command = usbCommand(CMD_CLOSE_COMMUNICATION);
        command[8] = 0x01;
        command[9] = 0x00;
        putIntLE(command, 12, 300);

        for (int attempt = 0; attempt < 30; attempt++) {
            int dataLength = transport.sendCommand(command);
            if (dataLength >= 0 && statusByte() == 0) {
                break;
            }
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        transport.stopKeepAlive();
    }

    private void closeCommunicationQuietly() {
        try {
            closeCommunication();
        } catch (RuntimeException e) {
            Log.w(TAG, "closeCommunication failed", e);
        }
    }

    public void setPhotoResolution(int setting) throws CameraException {
        if (!CameraResolution.isValidPhotoSetting(setting)) {
            throw new CameraException("Недопустимое разрешение фото: " + setting);
        }
        byte[] command = settingCommand(CMD_SET_PHOTO_RESOLUTION);
        command[4] = 0x01;
        if (transport.sendData(command, new byte[]{(byte) setting}, 1) != 0) {
            throw new CameraException("Камера не приняла разрешение фото");
        }
    }

    public void setVideoResolution(int setting) throws CameraException {
        if (!CameraResolution.isValidLiveSetting(setting)) {
            throw new CameraException("Недопустимое разрешение видео: " + setting);
        }
        byte[] command = settingCommand(CMD_SET_VIDEO_RESOLUTION);
        command[4] = 0x01;
        if (transport.sendData(command, new byte[]{(byte) setting}, 1) != 0) {
            throw new CameraException("Камера не приняла разрешение видео");
        }
    }

    /**
     * Camera OSD/watermark setting.  Firmware value 0 hides the "HUAWEI 360
     * CAMERA" watermark, value 1 shows it.  These values are the inverse of
     * the UI spinner index used by the original application
     * (`a.c.b.h()` maps UI 0=On -> firmware 1, UI 1=Off -> firmware 0).
     */
    public void setLogoType(int logoType) throws CameraException {
        if (logoType != 0 && logoType != 1) {
            throw new CameraException("Недопустимый режим логотипа: " + logoType);
        }
        byte[] command = settingCommand(CMD_SET_LOGO_TYPE);
        command[4] = 0x01;
        if (transport.sendData(command, new byte[]{(byte) logoType}, 1) != 0) {
            throw new CameraException("Камера не приняла настройку водяного знака");
        }
    }

    public void startLiveView(int resolutionSetting) throws CameraException {
        if (!CameraResolution.isValidLiveSetting(resolutionSetting)) {
            throw new CameraException("Недопустимое разрешение live-view: " + resolutionSetting);
        }
        byte[] command = usbCommand(CMD_START_LIVE_VIEW);
        command[8] = 0x00;
        command[9] = (byte) resolutionSetting;
        command[10] = 0x00;

        long deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        int lastStatus = -1;
        boolean startAccepted = false;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(command);
            if (dataLength >= 0) {
                lastStatus = statusByte();
                if (lastStatus == 0 || lastStatus == 2) {
                    startAccepted = true;
                    break;
                }
                if (isBusyStatus(lastStatus)) {
                    sleep(50);
                    continue;
                }
            }
            sleep(50);
        }
        if (!startAccepted) {
            throw new CameraException("Не удалось запустить live-view (status=" + lastStatus + ")");
        }

        byte[] check = usbCommand(CMD_CHECK_START_LIVE_VIEW);
        deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(check);
            if (dataLength >= 0) {
                int status = statusByte();
                if (status == 0) {
                    liveViewRunning = true;
                    Log.i(TAG, "Live view started: " + CameraResolution.liveDimensions(resolutionSetting));
                    return;
                }
                if (isBusyStatus(status) || status == 2) {
                    sleep(5);
                    continue;
                }
            }
            sleep(5);
        }
        throw new CameraException("Камера не подтвердила запуск live-view");
    }

    public void stopLiveView() throws CameraException {
        if (!liveViewRunning) {
            return;
        }
        byte[] command = usbCommand(CMD_STOP_LIVE_VIEW);

        long deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        boolean stopAccepted = false;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(command);
            if (dataLength >= 0) {
                int status = statusByte();
                if (status == 0) {
                    stopAccepted = true;
                    break;
                }
                if (isBusyStatus(status) || status == 2) {
                    sleep(50);
                    continue;
                }
            }
            sleep(50);
        }
        if (!stopAccepted) {
            throw new CameraException("Не удалось остановить live-view");
        }

        byte[] check = usbCommand(CMD_CHECK_STOP_LIVE_VIEW);
        deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(check);
            if (dataLength >= 0) {
                int status = statusByte();
                if (status == 0) {
                    liveViewRunning = false;
                    Log.i(TAG, "Live view stopped");
                    return;
                }
                if (isBusyStatus(status) || status == 2) {
                    sleep(5);
                    continue;
                }
            }
            sleep(5);
        }
        throw new CameraException("Камера не подтвердила остановку live-view");
    }

    /**
     * Reads one complete H.264 access unit from the live-view stream.
     */
    public LiveFrame readLiveViewFrame() throws CameraException {
        if (!liveViewRunning) {
            throw new CameraException("Live-view не запущен");
        }
        byte[] command = usbCommand(CMD_GET_LIVE_FRAME);

        int total = 0;
        int resolutionCode = -1;
        long deadline = System.currentTimeMillis() + FRAME_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(command);
            if (dataLength < 0) {
                total = 0;
                sleep(5);
                continue;
            }
            int status = statusByte();
            if (isBusyStatus(status)) {
                total = 0;
                sleep(5);
                continue;
            }
            if (status != 0) {
                throw new CameraException("Ошибка получения кадра live-view: " + status);
            }
            if (dataLength < 32) {
                total = 0;
                sleep(5);
                continue;
            }
            int chunkLength = transport.readIntLE(28, 4);
            if (chunkLength < 0 || chunkLength > dataLength - 32) {
                throw new CameraException("Некорректная длина фрагмента кадра: " + chunkLength);
            }
            if (total + chunkLength > frameScratch.length) {
                throw new CameraException("Кадр больше допустимого размера");
            }
            if (chunkLength > 0) {
                byte[] chunk = transport.readBytes(32, chunkLength);
                System.arraycopy(chunk, 0, frameScratch, total, chunkLength);
                total += chunkLength;
            }
            resolutionCode = transport.readByte(4) & 0xFF;
            int transferType = transport.readByte(1) & 0xFF;
            if (transferType == 1) {
                break;
            }
            if (transferType == 0) {
                continue;
            }
            throw new CameraException("Некорректный признак конца кадра: " + transferType);
        }
        if (total == 0) {
            throw new CameraException("Камера не прислала данных live-view");
        }
        byte[] frame = Arrays.copyOf(frameScratch, total);
        int width = CameraResolution.liveWidth(resolutionCode);
        int height = CameraResolution.liveHeight(resolutionCode);
        return new LiveFrame(frame, width, height, resolutionCode, System.currentTimeMillis());
    }

    /**
     * Captures one still image and writes the JPEG bytes to {@code out}.
     *
     * <p>The live-view stream is temporarily not polled while this method is
     * running.  The camera itself keeps the stream endpoint active.</p>
     */
    public void capturePhoto(OutputStream out, int orientation, int photoResolution)
            throws CameraException, IOException {
        setPhotoResolution(photoResolution);
        takePicture(orientation);
        waitForPictureDone();
        downloadPicture(out);
    }

    private void takePicture(int orientation) throws CameraException {
        byte[] command = usbCommand(CMD_TAKE_PICTURE);
        command[8] = (byte) (orientation & 0x03);
        // The original application sends the shutter command once and (only
        // when the camera explicitly answers "busy") resends it a single time.
        // Repeatedly resending it while the camera is still handling the first
        // shot makes the firmware queue extra pictures, which is why a single
        // button press could produce two files.
        int dataLength = transport.sendCommand(command);
        if (dataLength < 0) {
            throw new CameraException("Камера не приняла команду съёмки");
        }
        int status = statusByte();
        if (status == 3) {
            Log.i(TAG, "Take picture busy, retry once");
            dataLength = transport.sendCommand(command);
            if (dataLength < 0) {
                throw new CameraException("Повторная команда съёмки не принята");
            }
            status = statusByte();
            if (status != 0) {
                throw new CameraException("Камера не приняла команду съёмки (status="
                        + status + ")");
            }
        }
    }

    private void waitForPictureDone() throws CameraException {
        byte[] command = usbCommand(CMD_CHECK_PICTURE_STATUS);

        long deadline = System.currentTimeMillis() + PICTURE_TIMEOUT_MS;
        boolean thumbnailRequested = false;
        while (System.currentTimeMillis() < deadline) {
            int dataLength = transport.sendCommand(command);
            if (dataLength < 0) {
                sleep(100);
                continue;
            }
            int status = statusByte();
            if (status == 3) {
                return;
            }
            if (status == 0) {
                if (!thumbnailRequested) {
                    requestThumbnailQuietly();
                    thumbnailRequested = true;
                }
                sleep(100);
                continue;
            }
            if (status == 1 || status == 0xFF) {
                sleep(100);
                continue;
            }
            throw new CameraException("Ошибка статуса съёмки: " + status);
        }
        throw new CameraException("Таймаут ожидания готовности снимка");
    }

    /**
     * The original application reads the thumbnail as soon as capture status 0
     * appears.  It is not needed for the saved JPEG, but it is part of the
     * camera's capture state sequence and makes the polling deterministic.
     */
    private void requestThumbnailQuietly() {
        byte[] command = usbCommand(CMD_GET_THUMBNAIL);
        for (int attempt = 0; attempt < 20; attempt++) {
            int dataLength = transport.sendCommand(command);
            if (dataLength >= 0) {
                int status = statusByte();
                if (status == 0) {
                    return;
                }
                if (status == 1 || status == 0xFF) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    continue;
                }
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void downloadPicture(OutputStream out) throws CameraException, IOException {
        long deadline = System.currentTimeMillis() + PICTURE_DOWNLOAD_TIMEOUT_MS;
        int offset = 0;
        int emptyChunks = 0;
        while (System.currentTimeMillis() < deadline && offset <= MAX_PHOTO_SIZE) {
            byte[] command = usbCommand(CMD_GET_PICTURE);
            putIntLE(command, 8, offset);

            int dataLength = transport.sendCommand(command);
            if (dataLength < 0) {
                sleep(20);
                continue;
            }
            int status = statusByte();
            if (isBusyStatus(status)) {
                sleep(20);
                continue;
            }
            if (status != 0) {
                throw new CameraException("Ошибка скачивания снимка: " + status);
            }
            if (dataLength < 20) {
                throw new CameraException("Короткий ответ камеры при скачивании снимка");
            }
            int chunkLength = transport.readIntLE(16, 4);
            if (chunkLength < 0 || chunkLength > dataLength - 20) {
                throw new CameraException("Некорректная длина снимка: " + chunkLength);
            }
            if (chunkLength > 0) {
                byte[] chunk = transport.readBytes(20, chunkLength);
                out.write(chunk);
                offset += chunkLength;
                emptyChunks = 0;
            } else {
                emptyChunks++;
                if (emptyChunks > 100) {
                    throw new CameraException("Камера не передаёт данные снимка");
                }
            }
            int transferType = transport.readByte(1) & 0xFF;
            if (transferType == 1) {
                sendPictureDone(offset);
                out.flush();
                Log.i(TAG, "Picture downloaded, bytes=" + offset);
                return;
            }
            if (transferType != 0) {
                throw new CameraException("Некорректный признак конца снимка: " + transferType);
            }
        }
        throw new CameraException("Таймаут или превышен размер при скачивании снимка");
    }

    private void sendPictureDone(int offset) {
        byte[] done = usbCommand(CMD_GET_PICTURE_DONE);
        putIntLE(done, 8, offset);
        transport.sendCommand(done);
    }

    private int statusByte() {
        return transport.readByte(0) & 0xFF;
    }

    private static boolean isBusyStatus(int status) {
        return status == 1 || status == 3 || status == 0xFF;
    }

    private static void sleep(long millis) throws CameraException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CameraException("Операция прервана", e);
        }
    }

    private static void putIntLE(byte[] buffer, int offset, int value) {
        buffer[offset] = (byte) value;
        buffer[offset + 1] = (byte) (value >> 8);
        buffer[offset + 2] = (byte) (value >> 16);
        buffer[offset + 3] = (byte) (value >> 24);
    }

    private static byte[] usbCommand(int commandCode) {
        byte[] command = new byte[16];
        command[0] = (byte) CMD_PREFIX_USB;
        command[1] = (byte) (commandCode >> 8);
        command[2] = (byte) commandCode;
        return command;
    }

    private static byte[] settingCommand(int commandCode) {
        byte[] command = new byte[16];
        command[0] = (byte) CMD_PREFIX_SETTING;
        command[1] = (byte) (commandCode >> 8);
        command[2] = (byte) commandCode;
        return command;
    }
}
