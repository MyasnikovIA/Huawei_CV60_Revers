package ru.miacomsoft.cv60;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import java.util.Locale;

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

    private AppSettings(boolean hideWatermark, boolean audioEnabled,
                        float stepLengthMeters, String deviceName, boolean autostart,
                        boolean localServerEnabled, boolean remoteClientEnabled,
                        String videoHost, int videoPort, String telemetryHost,
                        int telemetryPort, String commandBaseUrl,
                        float panoramaYawOffsetDeg) {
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
        this.commandBaseUrl = commandBaseUrl;
        this.panoramaYawOffsetDeg = panoramaYawOffsetDeg;
    }

    public static AppSettings load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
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
                prefs.getFloat(KEY_YAW_OFFSET, 0.0f));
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
