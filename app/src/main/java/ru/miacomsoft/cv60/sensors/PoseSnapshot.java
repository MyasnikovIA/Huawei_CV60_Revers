package ru.miacomsoft.cv60.sensors;

import android.location.Location;

/**
 * Immutable snapshot of the phone/camera pose at the moment a photo or video
 * is started.
 */
public final class PoseSnapshot {
    public final long timestampMs;
    public final boolean headingAvailable;
    public final boolean headingTrueNorth;
    public final String headingReference;
    public final double headingDeg;
    public final double magneticHeadingDeg;
    public final double pitchDeg;
    public final double rollDeg;

    public final boolean gpsValid;
    public final double latitude;
    public final double longitude;
    public final double altitudeM;
    public final float gpsAccuracyM;
    public final String gpsProvider;
    public final long gpsTimeMs;
    public final float gpsSpeedMps;
    public final float gpsBearingDeg;

    public final long stepsSinceStart;
    public final long stepCounterTotal;
    public final boolean stepSensorAvailable;
    public final boolean stepFallbackUsed;
    public final float stepLengthM;
    public final double localEastM;
    public final double localNorthM;
    public final double travelledM;

    public PoseSnapshot(long timestampMs, boolean headingAvailable, boolean headingTrueNorth,
                        String headingReference, double headingDeg, double magneticHeadingDeg, double pitchDeg,
                        double rollDeg, boolean gpsValid, double latitude, double longitude,
                        double altitudeM, float gpsAccuracyM, String gpsProvider,
                        long gpsTimeMs, float gpsSpeedMps, float gpsBearingDeg,
                        long stepsSinceStart, long stepCounterTotal,
                        boolean stepSensorAvailable, boolean stepFallbackUsed,
                        float stepLengthM, double localEastM, double localNorthM,
                        double travelledM) {
        this.timestampMs = timestampMs;
        this.headingAvailable = headingAvailable;
        this.headingTrueNorth = headingTrueNorth;
        this.headingReference = headingReference;
        this.headingDeg = headingDeg;
        this.magneticHeadingDeg = magneticHeadingDeg;
        this.pitchDeg = pitchDeg;
        this.rollDeg = rollDeg;
        this.gpsValid = gpsValid;
        this.latitude = latitude;
        this.longitude = longitude;
        this.altitudeM = altitudeM;
        this.gpsAccuracyM = gpsAccuracyM;
        this.gpsProvider = gpsProvider;
        this.gpsTimeMs = gpsTimeMs;
        this.gpsSpeedMps = gpsSpeedMps;
        this.gpsBearingDeg = gpsBearingDeg;
        this.stepsSinceStart = stepsSinceStart;
        this.stepCounterTotal = stepCounterTotal;
        this.stepSensorAvailable = stepSensorAvailable;
        this.stepFallbackUsed = stepFallbackUsed;
        this.stepLengthM = stepLengthM;
        this.localEastM = localEastM;
        this.localNorthM = localNorthM;
        this.travelledM = travelledM;
    }

    public boolean hasFreshGps() {
        return gpsValid && gpsTimeMs > 0
                && Math.abs(timestampMs - gpsTimeMs) <= 30_000L;
    }

    public double gpsDistanceTo(PoseSnapshot other) {
        float[] result = new float[2];
        Location.distanceBetween(latitude, longitude, other.latitude, other.longitude, result);
        return result[0];
    }

    public double gpsBearingTo(PoseSnapshot other) {
        float[] result = new float[2];
        Location.distanceBetween(latitude, longitude, other.latitude, other.longitude, result);
        return result[1];
    }

    public double localDistanceTo(PoseSnapshot other) {
        double east = other.localEastM - localEastM;
        double north = other.localNorthM - localNorthM;
        return Math.hypot(east, north);
    }

    public double localBearingTo(PoseSnapshot other) {
        double east = other.localEastM - localEastM;
        double north = other.localNorthM - localNorthM;
        if (Math.hypot(east, north) < 0.05) {
            return 0.0;
        }
        return normalizeDeg(Math.toDegrees(Math.atan2(east, north)));
    }

    public static double normalizeDeg(double degrees) {
        double result = degrees % 360.0;
        if (result > 180.0) {
            result -= 360.0;
        } else if (result < -180.0) {
            result += 360.0;
        }
        return result;
    }

    public static double normalize360(double degrees) {
        double result = degrees % 360.0;
        if (result < 0.0) {
            result += 360.0;
        }
        return result;
    }
}
