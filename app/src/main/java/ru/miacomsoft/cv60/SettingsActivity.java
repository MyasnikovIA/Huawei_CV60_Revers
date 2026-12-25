package ru.miacomsoft.cv60;

import android.Manifest;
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
                openRemoteControlSettings();
            }
        });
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
        if (password.trim().isEmpty()) {
            toast("Пароль устройства не может быть пустым");
            return;
        }
        boolean remote = remoteClientCheck.isChecked();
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
        editor.putBoolean(AppSettings.KEY_NETWORK_CONTROL, networkControlCheck.isChecked());
        editor.putString(AppSettings.KEY_STORAGE_MODE,
                pendingStorageMode == null ? AppSettings.STORAGE_DIRECT : pendingStorageMode);
        editor.putString(AppSettings.KEY_STORAGE_PATH, pendingStoragePath);
        editor.putString(AppSettings.KEY_STORAGE_URI,
                pendingStorageUri == null ? "" : pendingStorageUri);
        editor.apply();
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
