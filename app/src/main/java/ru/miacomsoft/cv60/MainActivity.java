package ru.miacomsoft.cv60;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import ru.miacomsoft.cv60.camera.CameraListener;
import ru.miacomsoft.cv60.camera.CameraResolution;
import ru.miacomsoft.cv60.camera.CameraSession;
import ru.miacomsoft.cv60.scrcpy.AgentPreferences;
import ru.miacomsoft.cv60.scrcpy.AgentService;
import ru.miacomsoft.cv60.ui.AspectRatioSurfaceView;
import ru.miacomsoft.cv60.usb.UsbCameraTransport;
import ru.miacomsoft.cv60.util.NetworkUtils;

/**
 * Main screen of the simplified Java camera.
 *
 * <p>Preview: H.264 from the USB camera decoded into a 2:1 SurfaceView.<br>
 * Photo: camera still capture at 3840x1920 or 5376x2688, saved locally.<br>
 * Video: live H.264 recorded to MP4 (with raw .h264 fallback).<br>
 * Network: HTTP raw H.264 stream and saved-file browser for VLC/PC.</p>
 */
public final class MainActivity extends Activity
        implements CameraListener, SurfaceHolder.Callback {

    private static final String TAG = "CV60-Main";
    private static final String ACTION_USB_PERMISSION =
            "ru.miacomsoft.cv60.USB_PERMISSION";

    private static final int[] PHOTO_SETTINGS = {
            CameraResolution.PHOTO_5376x2688,
            CameraResolution.PHOTO_3840x1920
    };
    private static final String[] PHOTO_LABELS = {
            "Фото 5376 x 2688",
            "Фото 3840 x 1920"
    };
    private static final int[] LIVE_SETTINGS = {
            CameraResolution.LIVE_1280x640,
            CameraResolution.LIVE_1920x960
    };
    private static final int REQUEST_LOCATION = 7101;
    private static final int REQUEST_AUDIO = 7102;
    private static final int REQUEST_NOTIFICATIONS = 7103;
    private static final int REQUEST_ACTIVITY_RECOGNITION = 7104;
    private static final int REQUEST_STORAGE = 7105;
    private static final String[] LIVE_LABELS = {
            "Поток 1280 x 640",
            "Поток 1920 x 960"
    };

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable permissionRetry = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !isStarted || !wantCamera || usbPermissionGranted
                    || cameraDevice == null) {
                return;
            }
            // Системный диалог мог быть потерян при одновременном старте
            // Activity из BOOT_COMPLETED и USB_DEVICE_ATTACHED. Повторяем
            // запрос; UsbPermissionService подтвердит его автоматически.
            permissionRequestInFlight = false;
            autoPermissionRequested = false;
            refreshUsbDevice(true, true);
        }
    };

    private UsbManager usbManager;
    private UsbDevice cameraDevice;
    private BroadcastReceiver usbReceiver;
    private boolean receiverRegistered;
    private boolean usbPermissionGranted;
    private boolean autoPermissionRequested;
    private boolean permissionRequestInFlight;

    private CameraSession session;
    private CameraRuntime runtime;
    private Surface previewSurface;
    private boolean surfaceReady;
    private boolean isStarted;
    private boolean destroyed;
    private boolean stopping;
    private boolean wantCamera = true;
    private boolean liveViewActive;
    private boolean photoInFlight;
    private boolean locationPermissionRequested;
    private boolean audioPermissionRequested;
    private boolean notificationPermissionRequested;
    private boolean activityRecognitionRequested;
    private boolean storagePermissionRequested;
    private int serverPort = -1;
    private int liveWidth;
    private int liveHeight;
    private File mediaDirectory;
    private String lastMessage = "Ожидание камеры";
    private String lastFile = "";

    private AspectRatioSurfaceView previewView;
    private Button startButton;
    private Button photoButton;
    private Button recordButton;
    private Button vlcButton;
    private Button tourButton;
    private Button settingsButton;
    private Spinner photoSpinner;
    private Spinner liveSpinner;
    private TextView statusText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setImmersive();

        usbManager = (UsbManager) getSystemService(USB_SERVICE);
        runtime = CameraRuntime.get(this);
        buildUi();
        registerUsbReceiver();
        refreshUsbDevice(false, false);
        refreshUi();
    }

    @Override
    protected void onStart() {
        super.onStart();
        isStarted = true;
        runtime = CameraRuntime.get(this);
        runtime.setListener(this);
        runtime.attachPreview(previewSurface);
        session = runtime.getSession();
        refreshUsbDevice(wantCamera, false);
        maybeStartCamera();
        requestLocationPermissionIfNeeded();
        requestAudioPermissionIfNeeded();
        requestNotificationPermissionIfNeeded();
        requestActivityRecognitionPermissionIfNeeded();
        requestStoragePermissionIfNeeded();
        ensureScrcpyAgent();
        refreshUi();
    }

    @Override
    protected void onStop() {
        isStarted = false;
        if (runtime != null) {
            runtime.setListener(null);
            runtime.detachPreview();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacks(permissionRetry);
        unregisterUsbReceiver();
        if (runtime != null) {
            runtime.setListener(null);
            runtime.detachPreview();
        }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        runtime = CameraRuntime.get(this);
        runtime.setListener(this);
        runtime.attachPreview(previewSurface);
        session = runtime.getSession();
        if (intent != null
                && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            wantCamera = true;
            autoPermissionRequested = false;
            permissionRequestInFlight = false;
            refreshUsbDevice(true, false);
        }
        maybeStartCamera();
        refreshUi();
    }

    private void setImmersive() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout previewContainer = new FrameLayout(this);
        previewContainer.setBackgroundColor(Color.BLACK);
        root.addView(previewContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        previewView = new AspectRatioSurfaceView(this);
        previewView.getHolder().addCallback(this);
        previewContainer.addView(previewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(8), dp(4), dp(8), dp(4));
        controls.setBackgroundColor(0xFF222222);

        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);

        startButton = new Button(this);
        startButton.setText("СТАРТ");
        startButton.setTextSize(16);
        startButton.setOnClickListener(v -> onStartStopClicked());
        addWeighted(buttonRow, startButton);

        photoButton = new Button(this);
        photoButton.setText("ФОТО");
        photoButton.setTextSize(16);
        photoButton.setEnabled(false);
        photoButton.setOnClickListener(v -> onPhotoClicked());
        addWeighted(buttonRow, photoButton);

        recordButton = new Button(this);
        recordButton.setText("ЗАПИСЬ");
        recordButton.setTextSize(16);
        recordButton.setEnabled(false);
        recordButton.setOnClickListener(v -> onRecordClicked());
        addWeighted(buttonRow, recordButton);

        vlcButton = new Button(this);
        vlcButton.setText("VLC URL");
        vlcButton.setTextSize(16);
        vlcButton.setOnClickListener(v -> showVlcDialog());
        addWeighted(buttonRow, vlcButton);
        controls.addView(buttonRow);

        LinearLayout tourRow = new LinearLayout(this);
        tourRow.setOrientation(LinearLayout.HORIZONTAL);

        tourButton = new Button(this);
        tourButton.setText("ТУР");
        tourButton.setTextSize(16);
        tourButton.setEnabled(false);
        tourButton.setOnClickListener(v -> onTourClicked());
        addWeighted(tourRow, tourButton);

        settingsButton = new Button(this);
        settingsButton.setText("НАСТРОЙКИ");
        settingsButton.setTextSize(16);
        settingsButton.setOnClickListener(v -> startActivity(
                new Intent(this, SettingsActivity.class)));
        addWeighted(tourRow, settingsButton);
        controls.addView(tourRow);

        LinearLayout formatRow = new LinearLayout(this);
        formatRow.setOrientation(LinearLayout.HORIZONTAL);
        formatRow.setPadding(0, dp(2), 0, 0);

        TextView photoLabel = new TextView(this);
        photoLabel.setText("Фото:");
        photoLabel.setTextColor(0xFFCCCCCC);
        photoLabel.setTextSize(14);
        photoLabel.setPadding(0, 0, dp(4), 0);
        formatRow.addView(photoLabel);

        photoSpinner = new Spinner(this);
        ArrayAdapter<String> photoAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, PHOTO_LABELS);
        photoAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        photoSpinner.setAdapter(photoAdapter);
        formatRow.addView(photoSpinner, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView liveLabel = new TextView(this);
        liveLabel.setText("Поток:");
        liveLabel.setTextColor(0xFFCCCCCC);
        liveLabel.setTextSize(14);
        liveLabel.setPadding(dp(12), 0, dp(4), 0);
        formatRow.addView(liveLabel);

        liveSpinner = new Spinner(this);
        ArrayAdapter<String> liveAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, LIVE_LABELS);
        liveAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        liveSpinner.setAdapter(liveAdapter);
        formatRow.addView(liveSpinner, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        controls.addView(formatRow);

        statusText = new TextView(this);
        statusText.setTextColor(0xFFCCCCCC);
        statusText.setTextSize(12);
        statusText.setTypeface(Typeface.MONOSPACE);
        statusText.setPadding(0, dp(3), 0, 0);
        statusText.setMinLines(5);
        statusText.setMaxLines(5);
        controls.addView(statusText);

        root.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void addWeighted(LinearLayout row, Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        params.setMargins(dp(2), 0, dp(2), 0);
        row.addView(button, params);
    }

    private void registerUsbReceiver() {
        if (receiverRegistered) {
            return;
        }
        usbReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                handleUsbBroadcast(intent);
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        registerReceiver(usbReceiver, filter);
        receiverRegistered = true;
    }

    private void unregisterUsbReceiver() {
        if (!receiverRegistered || usbReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(usbReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        receiverRegistered = false;
        usbReceiver = null;
    }

    private void handleUsbBroadcast(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (ACTION_USB_PERMISSION.equals(action)) {
            mainHandler.removeCallbacks(permissionRetry);
            permissionRequestInFlight = false;
            boolean grantedExtra = intent.getBooleanExtra(
                    UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    || intent.getBooleanExtra("permission", false);
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (device != null
                    && device.getVendorId() == UsbCameraTransport.VENDOR_ID
                    && device.getProductId() == UsbCameraTransport.PRODUCT_ID) {
                cameraDevice = device;
            }
            boolean hasPermission = cameraDevice != null
                    && usbManager != null
                    && usbManager.hasPermission(cameraDevice);
            Log.d(TAG, "USB permission broadcast: extra=" + grantedExtra
                    + " hasPermission=" + hasPermission + " device=" + device);
            if (grantedExtra || hasPermission) {
                usbPermissionGranted = true;
                lastMessage = "USB-разрешение получено";
                maybeStartCamera();
            } else {
                usbPermissionGranted = false;
                lastMessage = "USB-разрешение не выдано";
            }
            refreshUi();
        } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
            mainHandler.removeCallbacks(permissionRetry);
            autoPermissionRequested = false;
            permissionRequestInFlight = false;
            wantCamera = true;
            refreshUsbDevice(true, false);
            maybeStartCamera();
        } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
            mainHandler.removeCallbacks(permissionRetry);
            permissionRequestInFlight = false;
            cameraDevice = null;
            usbPermissionGranted = false;
            lastMessage = "Камера отключена";
            stopCameraSession();
            refreshUi();
        }
    }

    private void refreshUsbDevice(boolean requestIfNeeded, boolean forceRequest) {
        if (usbManager == null) {
            return;
        }
        UsbDevice device = UsbCameraTransport.findCamera(usbManager);
        if (device == null) {
            cameraDevice = null;
            usbPermissionGranted = false;
            permissionRequestInFlight = false;
            lastMessage = "USB-камера не найдена";
            if (session != null) {
                stopCameraSession();
            }
            refreshUi();
            return;
        }
        cameraDevice = device;
        if (usbManager.hasPermission(device)) {
            usbPermissionGranted = true;
            permissionRequestInFlight = false;
            mainHandler.removeCallbacks(permissionRetry);
            if (lastMessage == null || lastMessage.isEmpty()) {
                lastMessage = "USB-камера подключена";
            }
        } else {
            usbPermissionGranted = false;
            if (requestIfNeeded && !permissionRequestInFlight
                    && (forceRequest || !autoPermissionRequested)) {
                requestUsbPermission(device);
            } else {
                lastMessage = "Ожидается USB-разрешение";
            }
        }
        refreshUi();
    }

    private void requestUsbPermission(UsbDevice device) {
        if (permissionRequestInFlight) {
            return;
        }
        permissionRequestInFlight = true;
        autoPermissionRequested = true;
        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION);
        permissionIntent.setPackage(getPackageName());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                this, 0, permissionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        lastMessage = "Запрос USB-разрешения...";
        refreshUi();
        try {
            usbManager.requestPermission(device, pendingIntent);
            mainHandler.removeCallbacks(permissionRetry);
            mainHandler.postDelayed(permissionRetry, 5000L);
        } catch (RuntimeException e) {
            permissionRequestInFlight = false;
            mainHandler.removeCallbacks(permissionRetry);
            lastMessage = "Не удалось запросить USB-разрешение";
            refreshUi();
        }
    }

    private void maybeStartCamera() {
        if (destroyed || !isStarted || !wantCamera || stopping) {
            return;
        }
        if (runtime != null && runtime.isStopping()) {
            return;
        }
        if (runtime != null && runtime.isSessionRunning()) {
            session = runtime.getSession();
            mediaDirectory = runtime.getMediaDirectory();
            liveWidth = runtime.getLiveWidth();
            liveHeight = runtime.getLiveHeight();
            serverPort = runtime.getServerPort();
            refreshUi();
            return;
        }
        if (!usbPermissionGranted || cameraDevice == null) {
            return;
        }
        int selected = liveSpinner == null ? 0 : liveSpinner.getSelectedItemPosition();
        if (selected < 0 || selected >= LIVE_SETTINGS.length) {
            selected = 0;
        }
        boolean started = runtime.startSession(cameraDevice, LIVE_SETTINGS[selected],
                previewSurface, this, true);
        if (!started) {
            return;
        }
        session = runtime.getSession();
        mediaDirectory = runtime.getMediaDirectory();
        serverPort = -1;
        liveWidth = runtime.getLiveWidth();
        liveHeight = runtime.getLiveHeight();
        lastMessage = "Запуск камеры...";
        photoInFlight = false;
        refreshUi();
    }

    private void stopCameraSession() {
        if (stopping) {
            return;
        }
        if (runtime == null) {
            runtime = CameraRuntime.get(this);
        }
        if (runtime.getSession() == null && !runtime.isSessionRunning()
                && !runtime.isStopping()) {
            stopping = false;
            session = null;
            runtime.stop(true);
            refreshUi();
            return;
        }
        stopping = true;
        lastMessage = "Остановка камеры...";
        runtime.stop(true);
        refreshUi();
    }

    private void onStartStopClicked() {
        CameraRuntime current = CameraRuntime.get(this);
        if (current.isSessionRunning() || current.isStopping() || session != null) {
            wantCamera = false;
            stopCameraSession();
            return;
        }
        wantCamera = true;
        autoPermissionRequested = false;
        permissionRequestInFlight = false;
        refreshUsbDevice(true, true);
        maybeStartCamera();
        refreshUi();
    }

    private void onPhotoClicked() {
        if (session == null || !liveViewActive || photoInFlight) {
            return;
        }
        int selected = photoSpinner.getSelectedItemPosition();
        if (selected < 0 || selected >= PHOTO_SETTINGS.length) {
            selected = 0;
        }
        photoInFlight = true;
        lastMessage = "Запрос на съёмку...";
        refreshUi();
        session.capturePhoto(PHOTO_SETTINGS[selected]);
        mainHandler.postDelayed(() -> {
            if (photoInFlight) {
                photoInFlight = false;
                lastMessage = "Таймаут ожидания снимка";
                refreshUi();
            }
        }, 45000);
    }

    private void onRecordClicked() {
        if (session == null || !liveViewActive) {
            return;
        }
        if ("ЗАПИСЬ".contentEquals(recordButton.getText())) {
            recordButton.setText("ОСТАНОВИТЬ");
            lastMessage = "Подготовка записи...";
            session.startRecording();
        } else {
            recordButton.setText("ЗАПИСЬ");
            lastMessage = "Остановка записи...";
            session.stopRecording();
        }
        refreshUi();
    }

    private void onTourClicked() {
        if (session == null || !liveViewActive) {
            return;
        }
        if (session.isTourActive()) {
            session.stopTour();
            tourButton.setText("ТУР");
            lastMessage = "Остановка тура...";
        } else {
            session.startTour();
            tourButton.setText("СТОП ТУР");
            lastMessage = "Запуск тура...";
        }
        refreshUi();
    }

    private void requestLocationPermissionIfNeeded() {
        if (locationPermissionRequested) {
            return;
        }
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            locationPermissionRequested = true;
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQUEST_LOCATION);
        }
    }

    private void requestAudioPermissionIfNeeded() {
        if (audioPermissionRequested) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            audioPermissionRequested = true;
            requestPermissions(new String[]{
                    Manifest.permission.RECORD_AUDIO
            }, REQUEST_AUDIO);
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (notificationPermissionRequested || Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionRequested = true;
            requestPermissions(new String[]{
                    "android.permission.POST_NOTIFICATIONS"
            }, REQUEST_NOTIFICATIONS);
        }
    }

    private void requestActivityRecognitionPermissionIfNeeded() {
        if (activityRecognitionRequested || Build.VERSION.SDK_INT < 29) {
            return;
        }
        if (checkSelfPermission("android.permission.ACTIVITY_RECOGNITION")
                != PackageManager.PERMISSION_GRANTED) {
            activityRecognitionRequested = true;
            requestPermissions(new String[]{
                    "android.permission.ACTIVITY_RECOGNITION"
            }, REQUEST_ACTIVITY_RECOGNITION);
        }
    }

    private void requestStoragePermissionIfNeeded() {
        if (storagePermissionRequested) {
            return;
        }
        AppSettings settings = AppSettings.load(this);
        if (AppSettings.STORAGE_SAF.equals(settings.storageMode)
                && !settings.storageUri.isEmpty()) {
            return;
        }
        boolean write = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        boolean read = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        if (!write || !read) {
            storagePermissionRequested = true;
            requestPermissions(new String[]{
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE
            }, REQUEST_STORAGE);
        }
    }

    private void ensureScrcpyAgent() {
        AppSettings settings = AppSettings.load(this);
        if (!settings.networkControl) {
            return;
        }
        String relayHost = settings.scrcpyRelayHost == null
                ? "" : settings.scrcpyRelayHost.trim();
        if (relayHost.isEmpty()) {
            relayHost = settings.videoHost == null ? "" : settings.videoHost.trim();
        }
        if (relayHost.isEmpty()) {
            return;
        }
        AgentPreferences prefs = AgentPreferences.of(this);
        prefs.setRelayHost(relayHost);
        prefs.setRelayPort(settings.scrcpyRelayPort);
        prefs.setDeviceName(settings.deviceName);
        prefs.setDevicePassword(settings.devicePassword);
        prefs.setLocalAdbdPort(settings.scrcpyLocalAdbdPort);
        prefs.setAutoApprove(settings.scrcpyAutoApprove);
        prefs.setAutoConnect(true);
        prefs.setAutostart(true);
        if (!prefs.isConfigured() || AgentService.isRunning()) {
            return;
        }
        Intent service = new Intent(this, AgentService.class)
                .setAction(AgentService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(service);
        } else {
            startService(service);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_LOCATION) {
            CameraSession current = session;
            if (current == null && runtime != null) {
                current = runtime.getSession();
            }
            if (current != null) {
                current.refreshLocationPermissions();
            }
        } else if (requestCode == REQUEST_AUDIO) {
            if (runtime != null && runtime.isSessionRunning()) {
                // Re-enter the foreground service so its type includes the
                // microphone now that the permission is available.
                runtime.startService();
            }
        } else if (requestCode == REQUEST_STORAGE) {
            boolean write = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
            if (write && runtime != null && runtime.isSessionRunning()) {
                // Restart the session so MediaRepository switches from its
                // private fallback to the shared DCIM/Huawei360 folder.
                runtime.stop(true);
            }
        }
    }

    private void showVlcDialog() {
        if (serverPort <= 0) {
            new AlertDialog.Builder(this)
                    .setTitle("VLC / HTTP")
                    .setMessage("HTTP-сервер ещё не запущен. Запустите камеру и дождитесь live-view.")
                    .setPositiveButton("Закрыть", null)
                    .show();
            return;
        }
        String ip = NetworkUtils.getPrimaryIpv4Address();
        String liveUrl = "http://" + ip + ":" + serverPort + "/live.h264";
        String playlistUrl = "http://" + ip + ":" + serverPort + "/live.m3u";
        String filesUrl = "http://" + ip + ":" + serverPort + "/files/";
        String message = "Поток для VLC:\n" + liveUrl
                + "\n\nПлейлист:\n" + playlistUrl
                + "\n\nФайлы:\n" + filesUrl
                + "\n\nВ VLC: «Медиа → Открыть поток» и вставить ссылку.";
        new AlertDialog.Builder(this)
                .setTitle("VLC / HTTP")
                .setMessage(message)
                .setPositiveButton("Копировать поток", (dialog, which) -> {
                    ClipboardManager clipboard = (ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("CV60", liveUrl));
                        Toast.makeText(this, "Ссылка скопирована", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void refreshUi() {
        if (statusText == null) {
            return;
        }
        CameraSession activeSession = runtime != null ? runtime.getSession() : session;
        boolean hasSession = activeSession != null;
        boolean stoppingNow = stopping || (runtime != null && runtime.isStopping());
        if (startButton != null) {
            if (stoppingNow) {
                startButton.setText("ОСТАНОВКА...");
                startButton.setEnabled(false);
            } else if (hasSession) {
                startButton.setText("СТОП");
                startButton.setEnabled(true);
            } else {
                startButton.setText("СТАРТ");
                startButton.setEnabled(true);
            }
        }
        if (photoButton != null) {
            photoButton.setEnabled(hasSession && liveViewActive
                    && !photoInFlight && !stoppingNow);
        }
        if (recordButton != null) {
            recordButton.setEnabled(hasSession && liveViewActive && !stoppingNow);
        }
        if (tourButton != null) {
            tourButton.setEnabled(hasSession && liveViewActive && !stoppingNow);
        }
        if (liveSpinner != null) {
            liveSpinner.setEnabled(!hasSession || stoppingNow);
        }
        String cameraState;
        if (!hasSession && !stoppingNow) {
            cameraState = "остановлена";
        } else if (liveViewActive) {
            cameraState = "live-view " + liveWidth + " x " + liveHeight;
        } else if (stoppingNow) {
            cameraState = "остановка...";
        } else {
            cameraState = "запуск...";
        }
        String ip = NetworkUtils.getPrimaryIpv4Address();
        StringBuilder text = new StringBuilder();
        text.append("Камера: ").append(cameraState).append('\n');
        if (serverPort > 0) {
            text.append("VLC: http://").append(ip).append(':').append(serverPort)
                    .append("/live.h264\n");
        } else {
            text.append("VLC: HTTP-сервер не запущен\n");
        }
        if (mediaDirectory != null) {
            text.append("Файлы: ").append(mediaDirectory.getAbsolutePath()).append('\n');
        }
        text.append("Сообщение: ").append(lastMessage);
        if (lastFile != null && !lastFile.isEmpty()) {
            text.append('\n').append("Последний файл: ").append(lastFile);
        }
        statusText.setText(text.toString());
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        previewSurface = holder.getSurface();
        surfaceReady = true;
        if (runtime != null) {
            runtime.attachPreview(previewSurface);
        }
        maybeStartCamera();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        previewSurface = holder.getSurface();
        if (runtime != null) {
            runtime.attachPreview(previewSurface);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        previewSurface = null;
        if (runtime != null) {
            runtime.detachPreview();
        }
    }

    @Override
    public void onCameraMessage(String message) {
        if (destroyed) {
            return;
        }
        lastMessage = message;
        if (message != null && (message.startsWith("Ошибка съёмки")
                || message.startsWith("Не удалось сохранить снимок"))) {
            photoInFlight = false;
        }
        if (message != null && "Запись отменена".equals(message)) {
            recordButton.setText("ЗАПИСЬ");
        }
        if (message != null && message.startsWith("Тур начат")) {
            tourButton.setText("СТОП ТУР");
        } else if (message != null && (message.startsWith("Тур завершён")
                || message.startsWith("Тур не активен"))) {
            tourButton.setText("ТУР");
        }
        refreshUi();
    }

    @Override
    public void onCameraError(String message) {
        if (destroyed) {
            return;
        }
        wantCamera = false;
        photoInFlight = false;
        liveViewActive = false;
        lastMessage = "Ошибка: " + message;
        recordButton.setText("ЗАПИСЬ");
        tourButton.setText("ТУР");
        Toast.makeText(this, lastMessage, Toast.LENGTH_LONG).show();
        refreshUi();
    }

    @Override
    public void onLiveViewStarted(int width, int height, int port, File directory) {
        if (destroyed) {
            return;
        }
        liveViewActive = true;
        if (runtime != null) {
            session = runtime.getSession();
        }
        liveWidth = width;
        liveHeight = height;
        serverPort = port;
        mediaDirectory = directory;
        lastMessage = "Live-view запущен";
        refreshUi();
    }

    @Override
    public void onLiveViewStopped() {
        if (destroyed) {
            return;
        }
        liveViewActive = false;
        serverPort = -1;
        photoInFlight = false;
        recordButton.setText("ЗАПИСЬ");
        tourButton.setText("ТУР");
        refreshUi();
    }

    @Override
    public void onPhotoSaved(File file) {
        if (destroyed) {
            return;
        }
        photoInFlight = false;
        lastFile = file.getAbsolutePath();
        lastMessage = "Снимок сохранён: " + file.getName();
        Toast.makeText(this, lastMessage, Toast.LENGTH_SHORT).show();
        refreshUi();
    }

    @Override
    public void onRecordingStarted(File file) {
        if (destroyed) {
            return;
        }
        recordButton.setText("ОСТАНОВИТЬ");
        lastMessage = "Запись запущена: " + file.getName();
        refreshUi();
    }

    @Override
    public void onRecordingStopped(File file) {
        if (destroyed) {
            return;
        }
        recordButton.setText("ЗАПИСЬ");
        lastFile = file.getAbsolutePath();
        lastMessage = "Видео сохранено: " + file.getName();
        Toast.makeText(this, lastMessage, Toast.LENGTH_SHORT).show();
        refreshUi();
    }

    @Override
    public void onSessionStopped() {
        if (destroyed) {
            return;
        }
        session = null;
        stopping = false;
        liveViewActive = false;
        serverPort = -1;
        photoInFlight = false;
        recordButton.setText("ЗАПИСЬ");
        tourButton.setText("ТУР");
        if (!wantCamera) {
            lastMessage = "Камера остановлена";
        }
        refreshUi();
        if (isStarted && wantCamera && usbPermissionGranted
                && cameraDevice != null) {
            maybeStartCamera();
        }
    }
}
