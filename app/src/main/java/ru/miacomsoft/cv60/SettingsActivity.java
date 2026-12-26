package ru.miacomsoft.cv60;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.net.InetSocketAddress;
import java.net.Socket;

import ru.miacomsoft.cv60.scrcpy.AgentPreferences;
import ru.miacomsoft.cv60.scrcpy.AgentService;

/**
 * Simple programmatic settings screen.  Settings are read by the camera
 * session when it starts, so after saving them restart the camera.
 */
public final class SettingsActivity extends android.app.Activity {
    private CheckBox hideWatermarkCheck;
    private CheckBox audioCheck;
    private CheckBox autostartCheck;
    private CheckBox localServerCheck;
    private CheckBox remoteClientCheck;
    private CheckBox networkControlCheck;
    private Button usbAutoApproveButton;
    private CheckBox scrcpyAutoApproveCheck;
    private EditText scrcpyRelayHostEdit;
    private EditText scrcpyRelayPortEdit;
    private EditText scrcpyLocalAdbdEdit;
    private TextView scrcpyStatusView;
    private EditText deviceNameEdit;
    private EditText devicePasswordEdit;
    private EditText stepLengthEdit;
    private EditText videoHostEdit;
    private EditText videoPortEdit;
    private EditText telemetryHostEdit;
    private EditText telemetryPortEdit;
    private EditText commandUrlEdit;
    private EditText yawOffsetEdit;
    private TextView storageTargetView;
    private String pendingStorageMode;
    private String pendingStoragePath;
    private String pendingStorageUri;
    private static final int REQUEST_STORAGE_PERMISSION = 7105;
    private static final int REQUEST_STORAGE_TREE = 7106;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Настройки CV60");
        AppSettings settings = AppSettings.load(this);
        pendingStorageMode = settings.storageMode;
        pendingStoragePath = settings.storagePath;
        pendingStorageUri = settings.storageUri;

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(20));
        scroll.addView(content);

        addTitle(content, "Камера");
        hideWatermarkCheck = addCheck(content,
                "Скрыть водяной знак «HUAWEI 360 CAMERA»", settings.hideWatermark);
        audioCheck = addCheck(content,
                "Передавать звук (микрофон устройства)", settings.audioEnabled);
        addHint(content,
                "Для звука потребуется разрешение микрофона. Водяной знак применяется "
                        + "после перезапуска камеры.");

        addTitle(content, "Хранение");
        storageTargetView = addText(content, "");
        Button chooseStorage = addButton(content,
                "Выбрать папку (включая microSD и USB-накопители)");
        chooseStorage.setOnClickListener(v -> chooseStorageFolder());
        Button grantStorage = addButton(content, "Разрешить доступ к памяти");
        grantStorage.setOnClickListener(v -> requestStoragePermission());
        Button resetStorage = addButton(content, "Вернуть DCIM/Huawei360");
        resetStorage.setOnClickListener(v -> resetStorageTarget());
        addHint(content,
                "По умолчанию файлы сохраняются в DCIM/Huawei360. Для другой папки "
                        + "открывается системный выбор каталога; файлы копируются в него "
                        + "автоматически. Для microSD/USB используйте именно выбор папки.");

        addTitle(content, "Положение и тур");
        deviceNameEdit = addEdit(content, "Уникальное имя устройства",
                settings.deviceName, InputType.TYPE_CLASS_TEXT);
        devicePasswordEdit = addEdit(content,
                "Пароль устройства (для подключения через сервер)",
                settings.devicePassword, InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        stepLengthEdit = addEdit(content, "Длина шага, метров (0.2–1.5)",
                String.format(Locale.US, "%.2f", settings.stepLengthMeters),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        yawOffsetEdit = addEdit(content, "Смещение центра панорамы, градусы (−180…180)",
                String.format(Locale.US, "%.2f", settings.panoramaYawOffsetDeg),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                        | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        addHint(content,
                "0° означает, что центр панорамы совпадает с направлением телефона "
                        + "в момент съёмки. Меняется только при необходимости калибровки.");
        addHint(content,
                "Пустой пароль устройства отключает проверку пароля для клиента и Scrcpy.");

        addTitle(content, "Автозапуск и режимы");
        autostartCheck = addCheck(content,
                "Автозапуск после перезагрузки устройства", settings.autostart);
        localServerCheck = addCheck(content,
                "Локальный HTTP-сервер для VLC и веб-просмотра", settings.localServerEnabled);
        remoteClientCheck = addCheck(content,
                "Клиент внешнего сервера (видео/звук + телеметрия + команды)",
                settings.remoteClientEnabled);
        networkControlCheck = addCheck(content,
                "Разрешить удалённое управление устройством через сеть",
                settings.networkControl);
        Button adbSettings = addButton(content, "Открыть системные настройки отладки");
        adbSettings.setOnClickListener(v -> openRemoteControlSettings());
        addHint(content,
                "Для удалённого управления через ADB/scrcpy включите «Отладка по Wi‑Fi» "
                        + "(или USB-отладку) в системных настройках. Пароль устройства "
                + "используется при подключении клиента к камере через сервер.");

        addTitle(content, "Автоподтверждение USB-камеры");
        usbAutoApproveButton = addButton(content,
                "Включить авто-подтверждение USB (accessibility)");
        usbAutoApproveButton.setOnClickListener(v -> openUsbAccessibilitySettings());
        addHint(content,
                "Android заново спрашивает доступ к HA CAM после перезагрузки. "
                        + "Включите службу «CV60 Java Camera» в специальных возможностях "
                        + "один раз — дальше она сама нажимает OK в системном "
                        + "подтверждении USB, в том числе в удалённой установке.");

        addTitle(content, "Scrcpy (удалённое управление)");
        scrcpyRelayHostEdit = addEdit(content, "Scrcpy relay: адрес сервера",
                settings.scrcpyRelayHost, InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI);
        scrcpyRelayPortEdit = addEdit(content, "Scrcpy relay: порт",
                String.valueOf(settings.scrcpyRelayPort), InputType.TYPE_CLASS_NUMBER);
        scrcpyLocalAdbdEdit = addEdit(content, "Локальный порт adbd (обычно 5555)",
                String.valueOf(settings.scrcpyLocalAdbdPort), InputType.TYPE_CLASS_NUMBER);
        scrcpyAutoApproveCheck = addCheck(content,
                "Автоматически разрешать подключения (пароль проверяет relay)",
                settings.scrcpyAutoApprove);
        Button enableTcp = addButton(content, "Включить ADB по сети (root)");
        enableTcp.setOnClickListener(v -> showEnableAdbDialog());
        Button battery = addButton(content, "Отключить оптимизацию батареи для агента");
        battery.setOnClickListener(v -> requestIgnoreBatteryOptimization());
        scrcpyStatusView = addText(content, "Scrcpy-агент: не запущен");
        addHint(content,
                "Сервер Huawei360 запускает relay на порту 7000. Для scrcpy демон adbd "
                        + "должен слушать TCP-порт (обычно 5555). Кнопка выше пытается "
                        + "включить его через root; без root откроются системные настройки "
                        + "отладки. Пароль и имя устройства берутся из настроек камеры.");

        addTitle(content, "Внешний сервер");
        videoHostEdit = addEdit(content, "Видео/звук: адрес сервера",
                settings.videoHost, InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI);
        videoPortEdit = addEdit(content, "Видео/звук: порт",
                String.valueOf(settings.videoPort), InputType.TYPE_CLASS_NUMBER);
        telemetryHostEdit = addEdit(content, "Телеметрия: адрес сервера",
                settings.telemetryHost, InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI);
        telemetryPortEdit = addEdit(content, "Телеметрия: порт",
                String.valueOf(settings.telemetryPort), InputType.TYPE_CLASS_NUMBER);
        commandUrlEdit = addEdit(content, "Команды: базовый URL (http://host:port)",
                settings.commandBaseUrl, InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI);
        addHint(content,
                "Видео/звук и телеметрия идут по TCP-потокам, команды — через HTTP "
                        + "описаны в README. Пустой URL команд отключает только канал команд.");

        Button save = new Button(this);
        save.setText("СОХРАНИТЬ");
        save.setTextSize(16);
        save.setOnClickListener(v -> saveSettings());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saveParams.topMargin = dp(16);
        content.addView(save, saveParams);

        setContentView(scroll);
        populate(settings);
        networkControlCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked) {
                showEnableAdbDialog();
            }
        });
        AgentService.setStatusListener((status, detail) -> runOnUiThread(() -> {
            if (scrcpyStatusView != null) {
                scrcpyStatusView.setText("Scrcpy-агент: " + status
                        + (detail == null || detail.isEmpty() ? "" : " — " + detail));
            }
        }));
    }

    private void populate(AppSettings settings) {
        deviceNameEdit.setText(settings.deviceName);
        devicePasswordEdit.setText(settings.devicePassword);
        stepLengthEdit.setText(String.format(Locale.US, "%.2f", settings.stepLengthMeters));
        videoHostEdit.setText(settings.videoHost);
        videoPortEdit.setText(String.valueOf(settings.videoPort));
        telemetryHostEdit.setText(settings.telemetryHost);
        telemetryPortEdit.setText(String.valueOf(settings.telemetryPort));
        commandUrlEdit.setText(settings.commandBaseUrl);
        yawOffsetEdit.setText(String.format(Locale.US, "%.2f", settings.panoramaYawOffsetDeg));
        scrcpyRelayHostEdit.setText(settings.scrcpyRelayHost);
        scrcpyRelayPortEdit.setText(String.valueOf(settings.scrcpyRelayPort));
        scrcpyLocalAdbdEdit.setText(String.valueOf(settings.scrcpyLocalAdbdPort));
        updateStorageTarget();
    }

    private void saveSettings() {
        String deviceName = deviceNameEdit.getText().toString().trim();
        if (deviceName.isEmpty()) {
            deviceName = AppSettings.defaultDeviceName(this);
        }
        if (deviceName.length() > 80) {
            toast("Имя устройства слишком длинное (до 80 символов)");
            return;
        }

        float stepLength;
        try {
            stepLength = Float.parseFloat(stepLengthEdit.getText().toString().trim());
        } catch (NumberFormatException e) {
            toast("Некорректная длина шага");
            return;
        }
        if (stepLength < 0.2f || stepLength > 1.5f) {
            toast("Длина шага должна быть в пределах 0.2–1.5 м");
            return;
        }

        float yawOffset;
        try {
            yawOffset = Float.parseFloat(yawOffsetEdit.getText().toString().trim());
        } catch (NumberFormatException e) {
            toast("Некорректное смещение панорамы");
            return;
        }
        if (yawOffset < -180f || yawOffset > 180f) {
            toast("Смещение должно быть в пределах −180…180°");
            return;
        }

        int videoPort = parsePort(videoPortEdit, "Порт видео/звука");
        if (videoPort < 0) {
            return;
        }
        int telemetryPort = parsePort(telemetryPortEdit, "Порт телеметрии");
        if (telemetryPort < 0) {
            return;
        }

        String videoHost = videoHostEdit.getText().toString().trim();
        String telemetryHost = telemetryHostEdit.getText().toString().trim();
        String commandUrl = commandUrlEdit.getText().toString().trim();
        String password = devicePasswordEdit.getText().toString();
        boolean remote = remoteClientCheck.isChecked();
        boolean networkControl = networkControlCheck.isChecked();
        String relayHost = scrcpyRelayHostEdit.getText().toString().trim();
        if (networkControl && relayHost.isEmpty()) {
            relayHost = videoHost;
        }
        if (networkControl && relayHost.isEmpty()) {
            toast("Для удалённого управления укажите Scrcpy relay: адрес сервера");
            return;
        }
        int relayPort = parsePort(scrcpyRelayPortEdit, "Порт Scrcpy relay");
        if (relayPort < 0) {
            return;
        }
        int localAdbdPort = parsePort(scrcpyLocalAdbdEdit, "Локальный порт adbd");
        if (localAdbdPort < 0) {
            return;
        }
        boolean autoApprove = scrcpyAutoApproveCheck.isChecked();
        if (remote && (videoHost.isEmpty() || telemetryHost.isEmpty())) {
            toast("Для клиента сервера укажите адреса видео/звука и телеметрии");
            return;
        }
        if (!commandUrl.isEmpty() && !commandUrl.startsWith("http://")
                && !commandUrl.startsWith("https://")) {
            toast("URL команд должен начинаться с http:// или https://");
            return;
        }

        SharedPreferences.Editor editor = getSharedPreferences(AppSettings.PREFS,
                MODE_PRIVATE).edit();
        editor.putBoolean(AppSettings.KEY_HIDE_WATERMARK, hideWatermarkCheck.isChecked());
        editor.putBoolean(AppSettings.KEY_AUDIO_ENABLED, audioCheck.isChecked());
        editor.putString(AppSettings.KEY_DEVICE_NAME, deviceName);
        editor.putFloat(AppSettings.KEY_STEP_LENGTH, stepLength);
        editor.putFloat(AppSettings.KEY_YAW_OFFSET, yawOffset);
        editor.putBoolean(AppSettings.KEY_AUTOSTART, autostartCheck.isChecked());
        editor.putBoolean(AppSettings.KEY_LOCAL_SERVER, localServerCheck.isChecked());
        editor.putBoolean(AppSettings.KEY_REMOTE_CLIENT, remoteClientCheck.isChecked());
        editor.putString(AppSettings.KEY_VIDEO_HOST, videoHost);
        editor.putInt(AppSettings.KEY_VIDEO_PORT, videoPort);
        editor.putString(AppSettings.KEY_TELEMETRY_HOST, telemetryHost);
        editor.putInt(AppSettings.KEY_TELEMETRY_PORT, telemetryPort);
        editor.putString(AppSettings.KEY_COMMAND_URL, commandUrl);
        editor.putString(AppSettings.KEY_DEVICE_PASSWORD, password);
        editor.putBoolean(AppSettings.KEY_DEVICE_PASSWORD_SET, true);
        editor.putBoolean(AppSettings.KEY_NETWORK_CONTROL, networkControlCheck.isChecked());
        editor.putString(AppSettings.KEY_SCRCPY_RELAY_HOST, relayHost);
        editor.putInt(AppSettings.KEY_SCRCPY_RELAY_PORT, relayPort);
        editor.putInt(AppSettings.KEY_SCRCPY_LOCAL_ADBD_PORT, localAdbdPort);
        editor.putBoolean(AppSettings.KEY_SCRCPY_AUTO_APPROVE, autoApprove);
        editor.putString(AppSettings.KEY_STORAGE_MODE,
                pendingStorageMode == null ? AppSettings.STORAGE_DIRECT : pendingStorageMode);
        editor.putString(AppSettings.KEY_STORAGE_PATH, pendingStoragePath);
        editor.putString(AppSettings.KEY_STORAGE_URI,
                pendingStorageUri == null ? "" : pendingStorageUri);
        editor.apply();
        AgentPreferences agent = AgentPreferences.of(this);
        agent.setRelayHost(relayHost);
        agent.setRelayPort(relayPort);
        agent.setDeviceName(deviceName);
        agent.setDevicePassword(password);
        agent.setLocalAdbdPort(localAdbdPort);
        agent.setAutoApprove(autoApprove);
        agent.setAutoConnect(networkControl);
        agent.setAutostart(networkControl);
        Intent stopIntent = new Intent(this, AgentService.class)
                .setAction(AgentService.ACTION_STOP);
        startService(stopIntent);
        if (networkControl) {
            Intent agentIntent = new Intent(this, AgentService.class)
                    .setAction(AgentService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(agentIntent);
            } else {
                startService(agentIntent);
            }
        }
        // Settings are read when a CameraSession is created.  Stop the current
        // foreground session so the returning MainActivity creates a fresh one
        // with the new values (including the external server and tour settings).
        CameraRuntime.get(this).stop(true);
        toast("Настройки сохранены. Камера перезапускается.");
        setResult(RESULT_OK);
        finish();
    }

    private int parsePort(EditText edit, String name) {
        try {
            int value = Integer.parseInt(edit.getText().toString().trim());
            if (value >= 1 && value <= 65535) {
                return value;
            }
        } catch (NumberFormatException ignored) {
        }
        toast(name + " должен быть числом 1–65535");
        return -1;
    }

    private void chooseStorageFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_STORAGE_TREE);
        } catch (RuntimeException e) {
            toast("Системный выбор папки недоступен: " + e.getMessage());
        }
    }

    private void requestStoragePermission() {
        boolean write = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        boolean read = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
        if (write && read) {
            toast("Доступ к памяти уже разрешён");
            return;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE
            }, REQUEST_STORAGE_PERMISSION);
        } else {
            toast("Система разрешает доступ к памяти без запроса");
        }
    }

    private void resetStorageTarget() {
        pendingStorageMode = AppSettings.STORAGE_DIRECT;
        pendingStoragePath = AppSettings.defaultStorageDirectory().getAbsolutePath();
        pendingStorageUri = "";
        updateStorageTarget();
        toast("Выбран каталог DCIM/Huawei360. Сохраните настройки.");
    }

    private void updateStorageTarget() {
        if (storageTargetView == null) {
            return;
        }
        if (AppSettings.STORAGE_SAF.equals(pendingStorageMode)
                && pendingStorageUri != null && !pendingStorageUri.isEmpty()) {
            storageTargetView.setText("Папка (системный выбор): " + pendingStorageUri);
        } else {
            storageTargetView.setText("Папка: " + pendingStoragePath);
        }
    }

    private void openRemoteControlSettings() {
        Intent intent = null;
        if (Build.VERSION.SDK_INT >= 30) {
            intent = new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS");
        }
        try {
            if (intent != null) {
                startActivity(intent);
            } else {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            }
        } catch (RuntimeException e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (RuntimeException ignored) {
                toast("Откройте настройки разработчика вручную и включите отладку");
                return;
            }
        }
        toast("Включите отладку по Wi‑Fi (или USB) для удалённого управления");
    }

    private void showEnableAdbDialog() {
        new AlertDialog.Builder(this)
                .setTitle("ADB по сети")
                .setMessage("Для scrcpy демон adbd должен слушать TCP-порт (обычно 5555). "
                        + "Попробовать включить режим через root? Если root нет, откроются "
                        + "системные настройки отладки.")
                .setPositiveButton("Включить (root)", (d, w) -> tryEnableAdbTcp())
                .setNeutralButton("Настройки отладки", (d, w) -> openRemoteControlSettings())
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void tryEnableAdbTcp() {
        String portText = scrcpyLocalAdbdEdit == null ? "5555"
                : scrcpyLocalAdbdEdit.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(portText);
            if (port < 1 || port > 65535) {
                port = 5555;
            }
        } catch (NumberFormatException e) {
            port = 5555;
        }
        final int adbdPort = port;
        new Thread(() -> {
            boolean rooted = false;
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
                rooted = p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0;
            } catch (Exception ignored) {
            }
            if (!rooted) {
                runOnUiThread(() -> {
                    toast("Root недоступен — включите отладку по Wi‑Fi в системных настройках");
                    openRemoteControlSettings();
                });
                return;
            }
            try {
                String command = "setprop service.adb.tcp.port " + adbdPort
                        + "; setprop persist.adb.tcp.port " + adbdPort
                        + "; stop adbd; start adbd";
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command});
                p.waitFor(10, TimeUnit.SECONDS);
                Thread.sleep(2000);
                boolean listening = false;
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress("127.0.0.1", adbdPort), 3000);
                    listening = true;
                } catch (Exception ignored) {
                }
                final boolean open = listening;
                runOnUiThread(() -> {
                    if (scrcpyLocalAdbdEdit != null) {
                        scrcpyLocalAdbdEdit.setText(String.valueOf(adbdPort));
                    }
                    toast(open ? "ADB TCP включён на порту " + adbdPort
                            : "ADB TCP не открылся; проверьте настройки отладки");
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Ошибка включения ADB: " + e.getMessage()));
            }
        }, "agent-enable-adb").start();
    }

    private void requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (RuntimeException e) {
            toast("Откройте настройки батареи вручную для приложения");
        }
    }

    private boolean isUsbAutoApproveEnabled() {
        String expected = getPackageName() + "/" + UsbPermissionService.class.getName();
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null || enabled.isEmpty()) {
            return false;
        }
        for (String item : enabled.split(":")) {
            if (item.equalsIgnoreCase(expected)) {
                return true;
            }
        }
        return false;
    }

    private void updateUsbAutoApproveButton() {
        if (usbAutoApproveButton == null) {
            return;
        }
        usbAutoApproveButton.setText(isUsbAutoApproveEnabled()
                ? "Авто-подтверждение USB включено"
                : "Включить авто-подтверждение USB (accessibility)");
    }

    private void openUsbAccessibilitySettings() {
        if (isUsbAutoApproveEnabled()) {
            toast("Служба авто-подтверждения USB уже включена");
            return;
        }
        toast("Найдите «CV60 Java Camera» в списке и включите службу");
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (RuntimeException e) {
            toast("Откройте «Специальные возможности» в настройках вручную");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUsbAutoApproveButton();
    }

    @Override
    protected void onDestroy() {
        AgentService.setStatusListener(null);
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_STORAGE_TREE || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (flags == 0) {
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            }
            getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (RuntimeException e) {
            toast("Не удалось сохранить разрешение на папку: " + e.getMessage());
        }
        pendingStorageMode = AppSettings.STORAGE_SAF;
        pendingStorageUri = uri.toString();
        updateStorageTarget();
        toast("Папка выбрана. Сохраните настройки.");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_STORAGE_PERMISSION) {
            return;
        }
        boolean granted = false;
        for (int result : grantResults) {
            if (result == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                break;
            }
        }
        toast(granted
                ? "Доступ к памяти разрешён"
                : "Доступ не выдан; можно выбрать папку через системный проводник");
    }

    private Button addButton(LinearLayout parent, String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(15);
        button.setAllCaps(false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(6);
        parent.addView(button, params);
        return button;
    }

    private TextView addText(LinearLayout parent, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(13);
        view.setAlpha(0.9f);
        view.setPadding(0, dp(2), 0, dp(4));
        parent.addView(view);
        return view;
    }

    private void addTitle(LinearLayout parent, String text) {
        TextView title = new TextView(this);
        title.setText(text);
        title.setTextSize(18);
        title.setPadding(0, dp(14), 0, dp(6));
        parent.addView(title);
    }

    private void addHint(LinearLayout parent, String text) {
        TextView hint = new TextView(this);
        hint.setText(text);
        hint.setTextSize(12);
        hint.setAlpha(0.75f);
        hint.setPadding(0, dp(2), 0, dp(4));
        parent.addView(hint);
    }

    private CheckBox addCheck(LinearLayout parent, String text, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(text);
        box.setTextSize(16);
        box.setChecked(checked);
        box.setPadding(0, dp(6), 0, dp(6));
        parent.addView(box);
        return box;
    }

    private EditText addEdit(LinearLayout parent, String hint, String value, int inputType) {
        TextView label = new TextView(this);
        label.setText(hint);
        label.setTextSize(14);
        label.setPadding(0, dp(8), 0, 0);
        parent.addView(label);

        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextSize(16);
        edit.setInputType(inputType);
        edit.setText(value);
        parent.addView(edit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return edit;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
