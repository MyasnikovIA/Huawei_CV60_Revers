package ru.miacomsoft.cv60.sensors;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import ru.miacomsoft.cv60.AppSettings;

/**
 * Builds the JSON sidecar that is also embedded as XMP into the JPEG.
 *
 * <p>The top-level fields {@code pitchCam}, {@code yawCam} and
 * {@code hotSpots} are compatible with Pano360's viewer.  Extra fields carry
 * the full sensor/telemetry metadata.</p>
 */
public final class PanoMetadata {
    private PanoMetadata() {
    }

    public static JSONObject buildPhoto(String fileName, int width, int height,
                                        PoseSnapshot pose, AppSettings settings)
            throws JSONException {
        JSONObject root = new JSONObject();
        root.put("version", 2);
        root.put("type", "photo");
        root.put("file", fileName);
        root.put("width", width);
        root.put("height", height);
        root.put("deviceName", settings.deviceName);
        root.put("capturedAt", iso(pose.timestampMs));
        root.put("createdAt", iso(System.currentTimeMillis()));
        root.put("app", "CV60 Java Camera");

        // Pano360 compatibility fields.
        root.put("pitchCam", 0.0);
        root.put("yawCam", PoseSnapshot.normalizeDeg(-settings.panoramaYawOffsetDeg));
        root.put("hotSpots", new JSONArray());

        // Flat convenience fields for tools that do not know the nested
        // structure.
        root.put("heading", pose.headingDeg);
        root.put("magneticHeading", pose.magneticHeadingDeg);
        root.put("headingTrueNorth", pose.headingTrueNorth);
        root.put("headingReference", pose.headingReference);
        root.put("headingAvailable", pose.headingAvailable);
        root.put("pitch", pose.pitchDeg);
        root.put("roll", pose.rollDeg);
        root.put("panoramaYawOffsetDeg", settings.panoramaYawOffsetDeg);
        root.put("gpsValid", pose.gpsValid);
        root.put("gpsFresh", pose.hasFreshGps());
        root.put("latitude", pose.gpsValid ? pose.latitude : JSONObject.NULL);
        root.put("longitude", pose.gpsValid ? pose.longitude : JSONObject.NULL);
        root.put("altitudeM", pose.gpsValid ? pose.altitudeM : JSONObject.NULL);
        root.put("steps", pose.stepsSinceStart);

        root.put("orientation", orientation(pose));
        root.put("gps", gps(pose));
        root.put("position", position(pose, settings));
        root.put("inertial", inertial(pose));
        return root;
    }

    public static JSONObject buildVideo(String fileName, PoseSnapshot startPose,
                                        PoseSnapshot endPose, long startTimeMs, long endTimeMs,
                                        AppSettings settings) throws JSONException {
        JSONObject root = new JSONObject();
        root.put("version", 2);
        root.put("type", "video");
        root.put("file", fileName);
        root.put("deviceName", settings.deviceName);
        root.put("startedAt", iso(startTimeMs));
        root.put("endedAt", iso(endTimeMs));
        root.put("createdAt", iso(System.currentTimeMillis()));
        root.put("app", "CV60 Java Camera");
        root.put("heading", startPose.headingDeg);
        root.put("magneticHeading", startPose.magneticHeadingDeg);
        root.put("headingTrueNorth", startPose.headingTrueNorth);
        root.put("headingReference", startPose.headingReference);
        root.put("headingAvailable", startPose.headingAvailable);
        root.put("pitch", startPose.pitchDeg);
        root.put("roll", startPose.rollDeg);
        root.put("gpsValid", startPose.gpsValid);
        root.put("latitude", startPose.gpsValid ? startPose.latitude : JSONObject.NULL);
        root.put("longitude", startPose.gpsValid ? startPose.longitude : JSONObject.NULL);
        root.put("steps", startPose.stepsSinceStart);
        root.put("start", poseObject(startPose));
        root.put("end", poseObject(endPose));
        return root;
    }

    public static JSONObject orientation(PoseSnapshot pose) throws JSONException {
        JSONObject object = new JSONObject();
        object.put("headingDeg", pose.headingDeg);
        object.put("magneticHeadingDeg", pose.magneticHeadingDeg);
        object.put("pitchDeg", pose.pitchDeg);
        object.put("rollDeg", pose.rollDeg);
        object.put("available", pose.headingAvailable);
        object.put("trueNorth", pose.headingTrueNorth);
        object.put("reference", pose.headingReference);
        return object;
    }

    public static JSONObject gps(PoseSnapshot pose) throws JSONException {
        JSONObject object = new JSONObject();
        object.put("valid", pose.gpsValid);
        object.put("fresh", pose.hasFreshGps());
        object.put("latitude", pose.gpsValid ? pose.latitude : JSONObject.NULL);
        object.put("longitude", pose.gpsValid ? pose.longitude : JSONObject.NULL);
        object.put("altitudeM", pose.gpsValid ? pose.altitudeM : JSONObject.NULL);
        object.put("accuracyM", pose.gpsValid ? pose.gpsAccuracyM : JSONObject.NULL);
        object.put("provider", pose.gpsValid ? pose.gpsProvider : JSONObject.NULL);
        object.put("timeMs", pose.gpsValid ? pose.gpsTimeMs : JSONObject.NULL);
        object.put("timeIso", pose.gpsValid ? iso(pose.gpsTimeMs) : JSONObject.NULL);
        object.put("speedMps", pose.gpsValid ? pose.gpsSpeedMps : JSONObject.NULL);
        object.put("bearingDeg", pose.gpsValid ? pose.gpsBearingDeg : JSONObject.NULL);
        return object;
    }

    public static JSONObject position(PoseSnapshot pose, AppSettings settings)
            throws JSONException {
        boolean fresh = pose.hasFreshGps();
        boolean moved = pose.stepsSinceStart > 0
                || Math.hypot(pose.localEastM, pose.localNorthM) > 0.05;
        String source = fresh ? "gps" : (moved ? "dead_reckoning" : "none");
        JSONObject object = new JSONObject();
        object.put("source", source);
        object.put("latitude", fresh ? pose.latitude : JSONObject.NULL);
        object.put("longitude", fresh ? pose.longitude : JSONObject.NULL);
        object.put("gpsValid", pose.gpsValid);
        object.put("localFrame", "relative".equals(pose.headingReference)
                || !pose.headingAvailable ? "relative" : "magnetic");
        object.put("eastM", pose.localEastM);
        object.put("northM", pose.localNorthM);
        object.put("steps", pose.stepsSinceStart);
        object.put("stepLengthM", pose.stepLengthM);
        object.put("stepSensorAvailable", pose.stepSensorAvailable);
        object.put("stepFallbackUsed", pose.stepFallbackUsed);
        object.put("travelledM", pose.travelledM);
        object.put("timestampMs", pose.timestampMs);
        object.put("timestampIso", iso(pose.timestampMs));
        object.put("deviceName", settings.deviceName);
        return object;
    }

    public static JSONObject inertial(PoseSnapshot pose) throws JSONException {
        JSONObject object = new JSONObject();
        object.put("stepsSinceStart", pose.stepsSinceStart);
        object.put("stepCounterTotal", pose.stepCounterTotal);
        object.put("stepLengthM", pose.stepLengthM);
        object.put("travelledM", pose.travelledM);
        object.put("localEastM", pose.localEastM);
        object.put("localNorthM", pose.localNorthM);
        object.put("stepSensorAvailable", pose.stepSensorAvailable);
        object.put("stepFallbackUsed", pose.stepFallbackUsed);
        return object;
    }

    public static JSONObject poseObject(PoseSnapshot pose) throws JSONException {
        JSONObject object = new JSONObject();
        object.put("timestampMs", pose.timestampMs);
        object.put("timestampIso", iso(pose.timestampMs));
        object.put("orientationAvailable", pose.headingAvailable);
        object.put("headingDeg", pose.headingDeg);
        object.put("magneticHeadingDeg", pose.magneticHeadingDeg);
        object.put("headingTrueNorth", pose.headingTrueNorth);
        object.put("headingReference", pose.headingReference);
        object.put("pitchDeg", pose.pitchDeg);
        object.put("rollDeg", pose.rollDeg);
        object.put("gpsValid", pose.gpsValid);
        object.put("latitude", pose.gpsValid ? pose.latitude : JSONObject.NULL);
        object.put("longitude", pose.gpsValid ? pose.longitude : JSONObject.NULL);
        object.put("altitudeM", pose.gpsValid ? pose.altitudeM : JSONObject.NULL);
        object.put("accuracyM", pose.gpsValid ? pose.gpsAccuracyM : JSONObject.NULL);
        object.put("provider", pose.gpsValid ? pose.gpsProvider : JSONObject.NULL);
        object.put("stepsSinceStart", pose.stepsSinceStart);
        object.put("stepCounterTotal", pose.stepCounterTotal);
        object.put("stepLengthM", pose.stepLengthM);
        object.put("localEastM", pose.localEastM);
        object.put("localNorthM", pose.localNorthM);
        object.put("travelledM", pose.travelledM);
        return object;
    }

    public static JSONObject tour(String id, int index, String previous, String next)
            throws JSONException {
        JSONObject object = new JSONObject();
        object.put("id", id);
        object.put("index", index);
        object.put("previous", previous == null ? JSONObject.NULL : previous);
        object.put("next", next == null ? JSONObject.NULL : next);
        return object;
    }

    public static void addTourLinks(JSONObject root, String tourId, int index,
                                    String previous, String next) throws JSONException {
        root.put("tour", tour(tourId, index, previous, next));
    }

    public static String toJson(JSONObject object) {
        try {
            return object.toString(2);
        } catch (JSONException e) {
            return object.toString();
        }
    }

    public static String iso(long timeMs) {
        if (timeMs <= 0L) {
            return "";
        }
        SimpleDateFormat format = new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(timeMs));
    }
}
