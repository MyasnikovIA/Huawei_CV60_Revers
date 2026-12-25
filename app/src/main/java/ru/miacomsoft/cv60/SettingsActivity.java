package ru.miacomsoft.cv60;

import android.content.SharedPreferences;
import android.os.Bundle;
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
    private EditText deviceNameEdit;
    private EditText stepLengthEdit;
    private EditText videoHostEdit;
    private EditText videoPortEdit;
    private EditText telemetryHostEdit;
    private EditText telemetryPortEdit;
    private EditText commandUrlEdit;
    private EditText yawOffsetEdit;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Настройки CV60");
        AppSettings settings = AppSettings.load(this);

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

        addTitle(content, "Положение и тур");
        deviceNameEdit = addEdit(content, "Уникальное имя устройства",
                settings.deviceName, InputType.TYPE_CLASS_TEXT);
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
    }

    private void populate(AppSettings settings) {
        deviceNameEdit.setText(settings.deviceName);
        stepLengthEdit.setText(String.format(Locale.US, "%.2f", settings.stepLengthMeters));
        videoHostEdit.setText(settings.videoHost);
        videoPortEdit.setText(String.valueOf(settings.videoPort));
        telemetryHostEdit.setText(settings.telemetryHost);
        telemetryPortEdit.setText(String.valueOf(settings.telemetryPort));
        commandUrlEdit.setText(settings.commandBaseUrl);
        yawOffsetEdit.setText(String.format(Locale.US, "%.2f", settings.panoramaYawOffsetDeg));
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
