package ru.miacomsoft.cv60.camera;

/**
 * Resolution codes used by the CV60 camera firmware.
 *
 * <p>These values were recovered from the decompiled HUAWEI 360 Camera
 * application.  Photo resolution is set with command 18512, live-view
 * resolution is passed in command 18449 and is also returned in every
 * live-view frame.</p>
 */
public final class CameraResolution {

    // Firmware codes: 3 = 5376x2688, 4 = 3840x1920 (verified on hardware and
    // matching the order of the original settings screen).
    public static final int PHOTO_5376x2688 = 3;
    public static final int PHOTO_3840x1920 = 4;

    public static final int LIVE_1920x960 = 9;
    public static final int LIVE_1280x640 = 10;
    public static final int LIVE_3840x1920 = 11;

    private CameraResolution() {
    }

    public static boolean isValidPhotoSetting(int setting) {
        return setting == PHOTO_3840x1920 || setting == PHOTO_5376x2688;
    }

    public static boolean isValidLiveSetting(int setting) {
        return setting == LIVE_1920x960 || setting == LIVE_1280x640
                || setting == LIVE_3840x1920;
    }

    public static String photoDimensions(int setting) {
        switch (setting) {
            case PHOTO_5376x2688:
                return "5376 x 2688";
            case PHOTO_3840x1920:
                return "3840 x 1920";
            default:
                return "unknown (" + setting + ")";
        }
    }

    public static int photoWidth(int setting) {
        switch (setting) {
            case PHOTO_5376x2688:
                return 5376;
            case PHOTO_3840x1920:
                return 3840;
            default:
                return 0;
        }
    }

    public static int photoHeight(int setting) {
        switch (setting) {
            case PHOTO_5376x2688:
                return 2688;
            case PHOTO_3840x1920:
                return 1920;
            default:
                return 0;
        }
    }

    public static String liveDimensions(int setting) {
        switch (setting) {
            case LIVE_1920x960:
                return "1920 x 960";
            case LIVE_1280x640:
                return "1280 x 640";
            case LIVE_3840x1920:
                return "3840 x 1920";
            default:
                return "unknown (" + setting + ")";
        }
    }

    public static int liveWidth(int setting) {
        switch (setting) {
            case LIVE_1920x960:
                return 1920;
            case LIVE_1280x640:
                return 1280;
            case LIVE_3840x1920:
                return 3840;
            default:
                return 1280;
        }
    }

    public static int liveHeight(int setting) {
        switch (setting) {
            case LIVE_1920x960:
                return 960;
            case LIVE_1280x640:
                return 640;
            case LIVE_3840x1920:
                return 1920;
            default:
                return 640;
        }
    }
}
