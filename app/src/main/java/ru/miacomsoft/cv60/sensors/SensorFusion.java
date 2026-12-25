package ru.miacomsoft.cv60.sensors;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.GeomagneticField;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * Combines compass/rotation vector, accelerometer fallback, location, and step
 * sensors.  The phone is assumed to be rigidly attached to the camera; the
 * centre of the panorama is assumed to point along the phone's forward
 * direction.  A user-calibratable yaw offset is applied later when metadata is
 * written.
 */
public final class SensorFusion {
    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private SensorManager sensorManager;
    private LocationManager locationManager;
    private SensorEventListener sensorListener;
    private LocationListener locationListener;

    private Sensor stepCounter;
    private Sensor stepDetector;
    private boolean useStepCounter;
    private boolean useStepDetector;
    private boolean useAccelStepFallback;
    private boolean stepSensorAvailable;
    private boolean stepFallbackUsed;

    private float stepLengthM;
    private final float[] gravity = new float[3];
    private final float[] geomagnetic = new float[3];
    private final float[] rotationMatrix = new float[9];
    private final float[] orientation = new float[3];
    private boolean haveGravity;
    private boolean haveGeomagnetic;
    private boolean useMagFallback;
    private boolean useGameRotation;

    private boolean started;
    private boolean headingAvailable;
    private boolean headingTrueNorth;
    private boolean declinationKnown;
    private String headingReference = "none";
    private float declinationDeg;
    private double headingDeg;
    private double magneticHeadingDeg;
    private double pitchDeg;
    private double rollDeg;

    private Location lastLocation;
    private long lastStepCounter = -1L;
    private long stepsSinceStart;
    private long stepCounterTotal;
    private double localEastM;
    private double localNorthM;
    private double travelledM;
    private long lastFallbackStepMs;

    public SensorFusion(Context context, float stepLengthM) {
        this.context = context.getApplicationContext();
        this.stepLengthM = clampStepLength(stepLengthM);
    }

    public synchronized void setStepLength(float stepLengthM) {
        this.stepLengthM = clampStepLength(stepLengthM);
    }

    private static float clampStepLength(float value) {
        if (value < 0.2f || value > 1.5f) {
            return 0.70f;
        }
        return value;
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        sensorListener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                handleSensorEvent(event);
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {
            }
        };
        startSensors();
        startLocation();
    }

    private void startSensors() {
        if (sensorManager == null) {
            return;
        }
        Sensor rotationVector = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        Sensor gameRotationVector = sensorManager.getDefaultSensor(
                Sensor.TYPE_GAME_ROTATION_VECTOR);
        Sensor accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        stepCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR);

        boolean accelerometerRegistered = false;
        if (rotationVector != null) {
            register(rotationVector, SensorManager.SENSOR_DELAY_GAME);
        } else if (accelerometer != null && magnetometer != null) {
            register(accelerometer, SensorManager.SENSOR_DELAY_GAME);
            register(magnetometer, SensorManager.SENSOR_DELAY_GAME);
            accelerometerRegistered = true;
            useMagFallback = true;
        } else if (gameRotationVector != null) {
            register(gameRotationVector, SensorManager.SENSOR_DELAY_GAME);
            useGameRotation = true;
        }

        if (stepCounter != null) {
            register(stepCounter, SensorManager.SENSOR_DELAY_NORMAL);
            useStepCounter = true;
            stepSensorAvailable = true;
        } else if (stepDetector != null) {
            register(stepDetector, SensorManager.SENSOR_DELAY_NORMAL);
            useStepDetector = true;
            stepSensorAvailable = true;
        } else if (accelerometer != null) {
            if (!accelerometerRegistered) {
                register(accelerometer, SensorManager.SENSOR_DELAY_UI);
            }
            useAccelStepFallback = true;
            stepFallbackUsed = true;
            stepSensorAvailable = true;
        }
    }

    private void register(Sensor sensor, int delay) {
        if (sensorManager != null && sensor != null && sensorListener != null) {
            sensorManager.registerListener(sensorListener, sensor, delay, mainHandler);
        }
    }

    private void startLocation() {
        if (locationManager == null) {
            return;
        }
        boolean fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            return;
        }
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                updateLocation(location);
            }

            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };
        List<String> providers = locationManager.getProviders(true);
        for (String provider : providers) {
            try {
                Location last = locationManager.getLastKnownLocation(provider);
                if (last != null) {
                    updateLocation(last);
                }
                locationManager.requestLocationUpdates(provider, 1000L, 0f,
                        locationListener, Looper.getMainLooper());
            } catch (SecurityException | IllegalArgumentException ignored) {
                // A provider can require a permission or be unavailable on a
                // particular device; the remaining providers continue.
            }
        }
    }

    private synchronized void handleSensorEvent(SensorEvent event) {
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values);
            updateOrientationFromMatrix(false);
        } else if (type == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values);
            updateOrientationFromMatrix(true);
        } else if (type == Sensor.TYPE_ACCELEROMETER) {
            for (int i = 0; i < 3; i++) {
                gravity[i] = gravity[i] * 0.8f + event.values[i] * 0.2f;
            }
            haveGravity = true;
            if (useMagFallback && haveGeomagnetic) {
                updateOrientationFromMagAccel();
            }
            if (useAccelStepFallback) {
                detectFallbackStep(event.values);
            }
        } else if (type == Sensor.TYPE_MAGNETIC_FIELD) {
            System.arraycopy(event.values, 0, geomagnetic, 0, 3);
            haveGeomagnetic = true;
            if (useMagFallback && haveGravity) {
                updateOrientationFromMagAccel();
            }
        } else if (type == Sensor.TYPE_STEP_COUNTER && useStepCounter) {
            handleStepCounter(event.values[0]);
        } else if (type == Sensor.TYPE_STEP_DETECTOR && useStepDetector) {
            stepCounterTotal++;
            integrateSteps(1);
        }
    }

    private void updateOrientationFromMagAccel() {
        if (SensorManager.getRotationMatrix(rotationMatrix, null, gravity, geomagnetic)) {
            updateOrientationFromMatrix(false);
        }
    }

    private void updateOrientationFromMatrix(boolean relativeToStart) {
        SensorManager.getOrientation(rotationMatrix, orientation);
        magneticHeadingDeg = PoseSnapshot.normalize360(Math.toDegrees(orientation[0]));
        pitchDeg = Math.toDegrees(orientation[1]);
        rollDeg = Math.toDegrees(orientation[2]);
        headingAvailable = true;
        if (relativeToStart || useGameRotation) {
            headingReference = "relative";
            headingTrueNorth = false;
            headingDeg = magneticHeadingDeg;
        } else if (declinationKnown) {
            headingReference = "true";
            headingTrueNorth = true;
            headingDeg = PoseSnapshot.normalize360(magneticHeadingDeg + declinationDeg);
        } else {
            headingReference = "magnetic";
            headingTrueNorth = false;
            headingDeg = magneticHeadingDeg;
        }
    }

    private void handleStepCounter(float totalValue) {
        long total = (long) totalValue;
        if (lastStepCounter < 0L) {
            lastStepCounter = total;
            stepCounterTotal = total;
            return;
        }
        long delta = total - lastStepCounter;
        if (delta <= 0) {
            return;
        }
        lastStepCounter = total;
        stepCounterTotal = total;
        integrateSteps(delta);
    }

    private void detectFallbackStep(float[] values) {
        float magnitude = (float) Math.sqrt(
                values[0] * values[0] + values[1] * values[1] + values[2] * values[2]);
        long now = System.currentTimeMillis();
        if (magnitude > 11.5f && now - lastFallbackStepMs > 320L) {
            lastFallbackStepMs = now;
            stepCounterTotal++;
            integrateSteps(1);
        }
    }

    private void integrateSteps(long count) {
        if (count <= 0) {
            return;
        }
        stepsSinceStart += count;
        // The local frame is magnetic north.  Using true north here would make
        // the frame jump when GPS/declination appears; the yaw required for a
        // hotspot is invariant to the north reference.
        double heading = headingAvailable ? magneticHeadingDeg : 0.0;
        double rad = Math.toRadians(heading);
        double distance = count * stepLengthM;
        localEastM += distance * Math.sin(rad);
        localNorthM += distance * Math.cos(rad);
        travelledM += distance;
    }

    private void updateLocation(Location location) {
        if (location == null) {
            return;
        }
        synchronized (this) {
            if (lastLocation != null && location.getTime() < lastLocation.getTime()) {
                return;
            }
            lastLocation = location;
            float altitude = location.hasAltitude() ? (float) location.getAltitude() : 0f;
            GeomagneticField field = new GeomagneticField(
                    (float) location.getLatitude(),
                    (float) location.getLongitude(),
                    altitude,
                    System.currentTimeMillis());
            declinationDeg = field.getDeclination();
            declinationKnown = true;
            if (headingAvailable && !useGameRotation) {
                headingReference = "true";
                headingTrueNorth = true;
                headingDeg = PoseSnapshot.normalize360(magneticHeadingDeg + declinationDeg);
            }
        }
    }

    public synchronized PoseSnapshot snapshot() {
        boolean gpsValid = lastLocation != null;
        return new PoseSnapshot(
                System.currentTimeMillis(),
                headingAvailable,
                headingTrueNorth,
                headingAvailable ? headingReference : "none",
                headingDeg,
                magneticHeadingDeg,
                pitchDeg,
                rollDeg,
                gpsValid,
                gpsValid ? lastLocation.getLatitude() : 0.0,
                gpsValid ? lastLocation.getLongitude() : 0.0,
                gpsValid && lastLocation.hasAltitude() ? lastLocation.getAltitude() : 0.0,
                gpsValid ? lastLocation.getAccuracy() : 0f,
                gpsValid ? lastLocation.getProvider() : "",
                gpsValid ? lastLocation.getTime() : 0L,
                gpsValid && lastLocation.hasSpeed() ? lastLocation.getSpeed() : 0f,
                gpsValid && lastLocation.hasBearing() ? lastLocation.getBearing() : 0f,
                stepsSinceStart,
                stepCounterTotal,
                stepSensorAvailable,
                stepFallbackUsed,
                stepLengthM,
                localEastM,
                localNorthM,
                travelledM);
    }

    /**
     * Called after the user grants a location permission at runtime.
     */
    public synchronized void refreshLocation() {
        if (!started) {
            return;
        }
        if (locationManager != null && locationListener != null) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (SecurityException ignored) {
            }
        }
        locationListener = null;
        startLocation();
    }

    public synchronized void stop() {
        if (!started) {
            return;
        }
        started = false;
        if (sensorManager != null && sensorListener != null) {
            sensorManager.unregisterListener(sensorListener);
        }
        if (locationManager != null && locationListener != null) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (SecurityException ignored) {
            }
        }
        sensorListener = null;
        locationListener = null;
    }
}
