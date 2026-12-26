package ru.miacomsoft.cv60;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * Automatically confirms Android permission dialogs for the CV60 camera:
 * the USB permission for HA CAM and the runtime permissions (microphone,
 * location, notifications, activity recognition, storage).  When this
 * accessibility service is enabled once by the user, the dialogs are
 * confirmed automatically, including for headless/remote installations.
 */
public final class UsbPermissionService extends AccessibilityService {
    private static final String TAG = "UsbPermissionService";
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getEventType() != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return;
        }
        scanAndClick();
    }

    private void scanAndClick() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        if (root.findAccessibilityNodeInfosByText("CV60 Java Camera").isEmpty()) {
            return;
        }
        if (!root.findAccessibilityNodeInfosByText("HA CAM").isEmpty()
                || !root.findAccessibilityNodeInfosByText("USB").isEmpty()) {
            // System USB-permission dialog for HA CAM.
            clickButtonByText(root, "OK");
            clickButtonByText(root, "Allow");
            clickButtonByText(root, "Разрешить");
            clickButtonByText(root, "ОК");
            return;
        }
        // Runtime-permission dialog of this app. Prefer "While using the
        // app" so Android remembers the choice; do not choose "Only this
        // time".
        clickButtonByText(root, "While using the app");
        clickButtonByText(root, "Allow only while using the app");
        clickButtonByText(root, "При использовании приложения");
        clickButtonByText(root, "Allow");
        clickButtonByText(root, "Разрешить");
    }

    private void clickButtonByText(AccessibilityNodeInfo root, String text) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        for (AccessibilityNodeInfo node : nodes) {
            CharSequence label = node.getText();
            if (label == null || !text.equalsIgnoreCase(label.toString().trim())) {
                continue;
            }
            if (node.isClickable()) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                Log.i(TAG, "Confirmed permission: " + text);
                return;
            }
            AccessibilityNodeInfo parent = node.getParent();
            if (parent != null && parent.isClickable()) {
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                Log.i(TAG, "Confirmed permission (parent): " + text);
                return;
            }
        }
    }

    @Override
    public void onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted");
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        setServiceInfo(info);
        Log.i(TAG, "Accessibility service connected");
        // Диалог USB-разрешения может уже быть на экране к моменту
        // подключения службы; проверяем его несколько раз без события.
        handler.postDelayed(this::scanAndClick, 300L);
        handler.postDelayed(this::scanAndClick, 1200L);
        handler.postDelayed(this::scanAndClick, 3000L);
    }
}
