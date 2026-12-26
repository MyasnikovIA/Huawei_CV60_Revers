package ru.miacomsoft.cv60;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

/**
 * Persistent application settings.
 *
 * <p>Defaults are deliberately conservative: the local VLC server is enabled,
 * the external client is disabled, and the camera watermark is hidden.</p>
 */
public final class AppSettings {
    public static final String PREFS = "cv60_settings";
    public static final String KEY_HIDE_WATERMARK = "hide_watermark";
    public static final String KEY_AUDIO_ENABLED = "audio_enabled";
    public static final String KEY_STEP_LENGTH = "step_length_m";
    public static final String KEY_DEVICE_NAME = "device_name";
    public static final String KEY_AUTOSTART = "autostart";
    public static final String KEY_LOCAL_SERVER = "local_server_enabled";
    public static final String KEY_REMOTE_CLIENT = "remote_client_enabled";
    public static final String KEY_VIDEO_HOST = "video_host";
    public static final String KEY_VIDEO_PORT = "video_port";
    public static final String KEY_TELEMETRY_HOST = "telemetry_host";
    public static final String KEY_TELEMETRY_PORT = "telemetry_port";
    public static final String KEY_COMMAND_URL = "command_url";
    public static final String KEY_YAW_OFFSET = "panorama_yaw_offset";
    public static final String KEY_DEVICE_PASSWORD = "device_password";
    public static final String KEY_DEVICE_PASSWORD_SET = "device_password_set";
    public static final String KEY_DEVICE_TOKEN = "device_token";
    public static final String KEY_NETWORK_CONTROL = "network_control";
    public static final String KEY_SCRCPY_RELAY_HOST = "scrcpy_relay_host";
    public static final String KEY_SCRCPY_RELAY_PORT = "scrcpy_relay_port";
    public static final String KEY_SCRCPY_LOCAL_ADBD_PORT = "scrcpy_local_adbd_port";
    public static final String KEY_SCRCPY_AUTO_APPROVE = "scrcpy_auto_approve";
    public static final String KEY_STORAGE_MODE = "storage_mode";
    public static final String KEY_STORAGE_PATH = "storage_path";
    public static final String KEY_STORAGE_URI = "storage_uri";
    public static final String STORAGE_DIRECT = "direct";
    public static final String STORAGE_SAF = "saf";

    public final boolean hideWatermark;
    public final boolean audioEnabled;
    public final float stepLengthMeters;
    public final String deviceName;
    public final boolean autostart;
    public final boolean localServerEnabled;
    public final boolean remoteClientEnabled;
    public final String videoHost;
    public final int videoPort;
    public final String telemetryHost;
    public final int telemetryPort;
    public final String commandBaseUrl;
    /**
     * Calibration: world azimuth of the centre of the panorama minus the
     * device's true heading at capture.  0 means the camera's image centre is
     * aligned with the phone's forward direction.
     */
    public final float panoramaYawOffsetDeg;
    public final String devicePassword;
    public final String deviceToken;
    public final boolean networkControl;
    public final String storageMode;
    public final String storagePath;
    public final String storageUri;
    public final String scrcpyRelayHost;
    public final int scrcpyRelayPort;
    public final int scrcpyLocalAdbdPort;
    public final boolean scrcpyAutoApprove;

    private AppSettings(boolean hideWatermark, boolean audioEnabled,
                        float stepLengthMeters, String deviceName, boolean autostart,
                        boolean localServerEnabled, boolean remoteClientEnabled,
                        String videoHost, int videoPort, String telemetryHost,
                        int telemetryPort, String commandBaseUrl,
                        float panoramaYawOffsetDeg, String devicePassword,
                        String deviceToken, boolean networkControl,
                        String storageMode, String storagePath, String storageUri,
                        String scrcpyRelayHost, int scrcpyRelayPort,
                        int scrcpyLocalAdbdPort, boolean scrcpyAutoApprove) {
        this.hideWatermark = hideWatermark;
        this.audioEnabled = audioEnabled;
        this.stepLengthMeters = stepLengthMeters;
        this.deviceName = deviceName;
        this.autostart = autostart;
        this.localServerEnabled = localServerEnabled;
        this.remoteClientEnabled = remoteClientEnabled;
        this.videoHost = videoHost;
        this.videoPort = videoPort;
        this.telemetryHost = telemetryHost;
        this.telemetryPort = telemetryPort;
        String effectiveCommandUrl = commandBaseUrl == null ? "" : commandBaseUrl.trim();
        if (effectiveCommandUrl.isEmpty() && remoteClientEnabled
                && videoHost != null && !videoHost.trim().isEmpty()) {
            effectiveCommandUrl = "http://" + videoHost.trim() + ":8000";
        }
        this.commandBaseUrl = effectiveCommandUrl;
        this.panoramaYawOffsetDeg = panoramaYawOffsetDeg;
        this.devicePassword = devicePassword;
        this.deviceToken = deviceToken;
        this.networkControl = networkControl;
        this.storageMode = storageMode;
        this.storagePath = storagePath;
        this.storageUri = storageUri;
        this.scrcpyRelayHost = scrcpyRelayHost;
        this.scrcpyRelayPort = scrcpyRelayPort;
        this.scrcpyLocalAdbdPort = scrcpyLocalAdbdPort;
        this.scrcpyAutoApprove = scrcpyAutoApprove;
    }

    public static AppSettings load(Context context) {
        synchronized (AppSettings.class) {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String token = prefs.getString(KEY_DEVICE_TOKEN, "");
            if (token.isEmpty()) {
                token = UUID.randomUUID().toString().replace("-", "");
                prefs.edit().putString(KEY_DEVICE_TOKEN, token).apply();
            }
            String password = prefs.getString(KEY_DEVICE_PASSWORD, "");
            boolean passwordSet = prefs.getBoolean(KEY_DEVICE_PASSWORD_SET, false);
            if (!passwordSet) {
                if (password.isEmpty()) {
                    password = generatePassword();
                }
                prefs.edit()
                        .putString(KEY_DEVICE_PASSWORD, password)
                        .putBoolean(KEY_DEVICE_PASSWORD_SET, true)
                        .apply();
            }
            return new AppSettings(
                    prefs.getBoolean(KEY_HIDE_WATERMARK, true),
                    prefs.getBoolean(KEY_AUDIO_ENABLED, true),
                    prefs.getFloat(KEY_STEP_LENGTH, 0.70f),
                    prefs.getString(KEY_DEVICE_NAME, defaultDeviceName(context)),
                    prefs.getBoolean(KEY_AUTOSTART, false),
                    prefs.getBoolean(KEY_LOCAL_SERVER, true),
                    prefs.getBoolean(KEY_REMOTE_CLIENT, false),
                    prefs.getString(KEY_VIDEO_HOST, ""),
                    prefs.getInt(KEY_VIDEO_PORT, 9000),
                    prefs.getString(KEY_TELEMETRY_HOST, ""),
                    prefs.getInt(KEY_TELEMETRY_PORT, 9001),
                    prefs.getString(KEY_COMMAND_URL, ""),
                    prefs.getFloat(KEY_YAW_OFFSET, 0.0f),
                    password,
                    token,
                    prefs.getBoolean(KEY_NETWORK_CONTROL, false),
                    prefs.getString(KEY_STORAGE_MODE, STORAGE_DIRECT),
                    prefs.getString(KEY_STORAGE_PATH, defaultStorageDirectory().getAbsolutePath()),
                    prefs.getString(KEY_STORAGE_URI, ""),
                    prefs.getString(KEY_SCRCPY_RELAY_HOST,
                            prefs.getString(KEY_VIDEO_HOST, "")),
                    prefs.getInt(KEY_SCRCPY_RELAY_PORT, 7000),
                    prefs.getInt(KEY_SCRCPY_LOCAL_ADBD_PORT, 5555),
                    prefs.getBoolean(KEY_SCRCPY_AUTO_APPROVE, true));
        }
    }

    public static File defaultStorageDirectory() {
        return new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DCIM), "Huawei360");
    }

    public static String storageDisplayPath(File stagingDirectory) {
        return stagingDirectory == null ? "" : stagingDirectory.getAbsolutePath();
    }

    private static String generatePassword() {
        final String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder result = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            result.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return result.toString();
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((value == null ? "" : value)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                result.append(Character.forDigit((b >>> 4) & 0xF, 16));
                result.append(Character.forDigit(b & 0xF, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String defaultDeviceName(Context context) {
        String model = Build.MODEL == null ? "device" : Build.MODEL;
        model = model.replaceAll("[^A-Za-z0-9_-]", "_");
        String id = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ANDROID_ID);
        if (id == null || id.isEmpty()) {
            id = "0000";
        }
        String suffix = id.length() > 4 ? id.substring(id.length() - 4) : id;
        return ("CV60-" + model + "-" + suffix).toUpperCase(Locale.US);
    }
}
