package dev.smolchat;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class PhoneTools {
    private static final int USAGE = 11, CAPTURE = 12, PERMISSIONS = 13;
    enum Action {
        BATTERY("Battery and charging"), NETWORK("Internet connection"), WIFI("Wi-Fi details"), STORAGE("Phone storage"),
        MEMORY("RAM use"), PHONE("Phone and Android version"), MODES("Battery Saver and Do Not Disturb"),
        BLUETOOTH("Bluetooth and paired devices"), LOCATION("Current location"), SENSORS("Sensors and live readings"),
        MODELS("Downloaded model sizes"), APP_STORAGE("Apps using the most storage"), APP_USAGE("App use today"),
        SHARED_FILE("File open in another app"), CAPTURE_SCREEN("Attach a screen capture");

        final String label;
        Action(String label) { this.label = label; }
    }

    private final MainActivity activity;
    private final DeviceInfo device;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Action pending;
    private LocationManager activeLocationManager;
    private LocationListener activeLocationListener;
    private SensorManager activeSensors;
    private SensorEventListener activeSensorListener;

    PhoneTools(MainActivity activity) {
        this.activity = activity;
        device = new DeviceInfo(activity);
    }

    void menu() {
        Action[] actions = Action.values();
        String[] labels = new String[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = actions[i].label;
        new AlertDialog.Builder(activity).setTitle("Phone tools")
            .setItems(labels, (dialog, index) -> run(actions[index])).setNegativeButton("Close", null).show();
    }

    String readModelTool(String tool) throws java.io.IOException {
        switch (tool) {
            case "battery": return device.battery();
            case "storage": return device.storage();
            case "network": return device.network();
            default: throw new java.io.IOException("SmolLM2 did not choose a supported tool.");
        }
    }

    void run(Action action) {
        switch (action) {
            case BATTERY: activity.runPhoneTool(action, device::battery); break;
            case NETWORK: activity.runPhoneTool(action, device::network); break;
            case STORAGE: activity.runPhoneTool(action, device::storage); break;
            case MEMORY: activity.runPhoneTool(action, device::memory); break;
            case PHONE: activity.runPhoneTool(action, device::phone); break;
            case MODES: activity.runPhoneTool(action, device::modes); break;
            case MODELS: activity.runPhoneTool(action, device::models); break;
            case WIFI:
                if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) activity.runPhoneTool(action, device::wifi);
                else ask(action, "Allow location to reveal the Wi-Fi network name. Location must also be on.",
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
                break;
            case BLUETOOTH:
                if (Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)) {
                    activity.runPhoneTool(action, device::bluetooth);
                } else ask(action, "Allow Nearby devices to check Bluetooth and list paired devices.", Manifest.permission.BLUETOOTH_CONNECT);
                break;
            case LOCATION:
                if (granted(Manifest.permission.ACCESS_COARSE_LOCATION) || granted(Manifest.permission.ACCESS_FINE_LOCATION)) locate();
                else ask(action, "Allow approximate or precise location for a one-time reading.",
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
                break;
            case SENSORS: sensors(); break;
            case APP_STORAGE: case APP_USAGE:
                if (device.usageAllowed()) activity.runPhoneTool(action, () -> device.apps(action == Action.APP_STORAGE));
                else new AlertDialog.Builder(activity).setTitle("Usage Access")
                    .setMessage("Android requires Usage Access for app storage totals and foreground use. Enable it for Smol Chat in Settings.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Open Settings", (dialog, clicked) -> launch(action,
                        new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), USAGE)).show();
                break;
            case SHARED_FILE:
                activity.toolAnswer(action.label, "Open the photo or document in its app and choose Share → Smol Chat. Android only exposes files you share or select. Use Attach a screen capture for an approved snapshot of what’s visible.");
                break;
            case CAPTURE_SCREEN:
                new AlertDialog.Builder(activity).setTitle("Attach a screen capture")
                    .setMessage("Approve Android’s screen-sharing prompt. Smol Chat will move to the background, capture one frame, and stop sharing. Reopen this app to see the attachment. Protected screens can appear blank.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Continue", (dialog, clicked) -> {
                        MediaProjectionManager manager = activity.getSystemService(MediaProjectionManager.class);
                        launch(action, manager.createScreenCaptureIntent(), CAPTURE);
                    }).show();
                break;
        }
    }

    private void launch(Action action, Intent intent, int request) {
        pending = action;
        try {
            activity.startActivityForResult(intent, request);
        } catch (RuntimeException error) {
            pending = null;
            activity.toolAnswer(action.label, "This Android device cannot open the required screen.");
        }
    }

    boolean activityResult(int request, int result, Intent intent) {
        if (request != USAGE && request != CAPTURE) return false;
        Action action = pending;
        pending = null;
        if (action == null) return true;
        if (request == USAGE) {
            if (device.usageAllowed()) run(action);
            else activity.toolAnswer(action.label, "Usage Access is off.");
        } else if (result == Activity.RESULT_OK && intent != null && request == CAPTURE) {
            capture(intent);
        }
        return true;
    }

    void save(Bundle state) {
        if (pending != null) state.putString("pendingPhoneTool", pending.name());
    }

    void restore(Bundle state) {
        String saved = state == null ? null : state.getString("pendingPhoneTool");
        if (saved != null) pending = Action.valueOf(saved);
    }

    private void ask(Action action, String message, String... permissions) {
        new AlertDialog.Builder(activity).setTitle(action.label).setMessage(message).setNegativeButton("Cancel", null)
            .setPositiveButton("Continue", (dialog, clicked) -> {
                pending = action;
                activity.requestPermissions(permissions, PERMISSIONS);
            }).show();
    }

    void permissionResult(int request) {
        if (request != PERMISSIONS || pending == null) return;
        Action action = pending;
        pending = null;
        switch (action) {
            case WIFI: activity.runPhoneTool(action, device::wifi); break;
            case BLUETOOTH:
                if (granted(Manifest.permission.BLUETOOTH_CONNECT)) run(action);
                else activity.toolAnswer(action.label, "Nearby devices permission was declined.");
                break;
            case LOCATION:
                if (granted(Manifest.permission.ACCESS_COARSE_LOCATION) || granted(Manifest.permission.ACCESS_FINE_LOCATION)) locate();
                else activity.toolAnswer(action.label, "Location permission was declined.");
                break;
        }
    }

    private boolean granted(String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void locate() {
        Action action = Action.LOCATION;
        LocationManager manager = activity.getSystemService(LocationManager.class);
        if (!manager.isLocationEnabled()) {
            activity.toolAnswer(action.label, "Location is off in Android Settings.");
            return;
        }
        List<String> providers = new ArrayList<>();
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) providers.add(LocationManager.GPS_PROVIDER);
        providers.add(LocationManager.NETWORK_PROVIDER);
        providers.add(LocationManager.PASSIVE_PROVIDER);
        activity.beginTool("Waiting for a location reading…");
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) {
                endLocation(DeviceInfo.coordinates(location));
            }
            @Override public void onProviderEnabled(String provider) {}
            @Override public void onProviderDisabled(String provider) {}
            @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        };
        activeLocationManager = manager;
        activeLocationListener = listener;
        Location last = null;
        boolean registered = false;
        for (String provider : providers) {
            try {
                if (!manager.isProviderEnabled(provider)) continue;
                Location cached = manager.getLastKnownLocation(provider);
                if (cached != null && (last == null || cached.getElapsedRealtimeNanos() > last.getElapsedRealtimeNanos())) last = cached;
                manager.requestLocationUpdates(provider, 0L, 0.0f, listener, Looper.getMainLooper());
                registered = true;
            } catch (IllegalArgumentException | SecurityException ignored) {
                // Enabled providers and precise access vary across Android builds.
            }
        }
        final Location fallback = last;
        Runnable timedOut = () -> {
            if (activeLocationListener != listener) return;
            if (fallback == null) endLocation("No location reading arrived.");
            else {
                long minutes = Math.max(0, (SystemClock.elapsedRealtimeNanos() - fallback.getElapsedRealtimeNanos()) / 60_000_000_000L);
                endLocation("Last known location · " + minutes + " min old\n" + DeviceInfo.coordinates(fallback));
            }
        };
        if (registered) main.postDelayed(timedOut, 12000);
        else timedOut.run();
    }

    private void endLocation(String message) {
        if (activeLocationListener == null) return;
        activeLocationManager.removeUpdates(activeLocationListener);
        activeLocationListener = null;
        activeLocationManager = null;
        activity.toolAnswer(Action.LOCATION.label, message);
    }

    private void sensors() {
        SensorManager sensors = activity.getSystemService(SensorManager.class);
        int[] types = {Sensor.TYPE_LIGHT, Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_ROTATION_VECTOR};
        Map<Integer, String> readings = new LinkedHashMap<>();
        activeSensors = sensors;
        activity.beginTool("Checking device sensors…");
        SensorEventListener listener = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent event) {
                int type = event.sensor.getType();
                if (readings.containsKey(type)) return;
                float[] v = event.values;
                String text;
                if (type == Sensor.TYPE_LIGHT) {
                    text = String.format(Locale.US, "Ambient light · %.1f lux", v[0]);
                } else if (type == Sensor.TYPE_ROTATION_VECTOR) {
                    float[] matrix = new float[9];
                    float[] angles = new float[3];
                    SensorManager.getRotationMatrixFromVector(matrix, v);
                    SensorManager.getOrientation(matrix, angles);
                    text = String.format(Locale.US, "Orientation · azimuth %.0f°, pitch %.0f°, roll %.0f°",
                        Math.toDegrees(angles[0]), Math.toDegrees(angles[1]), Math.toDegrees(angles[2]));
                } else {
                    text = String.format(Locale.US, "%s · x %.2f, y %.2f, z %.2f %s",
                        type == Sensor.TYPE_GYROSCOPE ? "Gyroscope" : "Acceleration", v[0], v[1], v[2],
                        type == Sensor.TYPE_GYROSCOPE ? "rad/s" : "m/s²");
                }
                readings.put(type, text);
            }
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        activeSensorListener = listener;
        for (int type : types) {
            Sensor sensor = sensors.getDefaultSensor(type);
            if (sensor != null) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, main);
        }
        main.postDelayed(() -> {
            if (activeSensorListener != listener) return;
            sensors.unregisterListener(listener);
            activeSensors = null;
            activeSensorListener = null;
            String found = readings.isEmpty() ? "No live readings arrived." : String.join("\n", readings.values());
            activity.toolAnswer(Action.SENSORS.label, found + "\n\nAvailable sensors\n" + device.sensors());
        }, 800);
    }

    private void capture(Intent consent) {
        activity.beginTool("Capturing one frame. Reopen Smol Chat to see it.");
        ResultReceiver receiver = new ResultReceiver(main) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                String path = data.getString(CaptureService.PATH);
                if (activity.isDestroyed()) {
                    if (path != null) new File(path).delete();
                } else if (code == CaptureService.STARTED) {
                    activity.moveTaskToBack(true);
                } else if (code == Activity.RESULT_OK && path != null) {
                    activity.readCapture(new File(path));
                } else {
                    activity.toolAnswer(Action.CAPTURE_SCREEN.label, data.getString(CaptureService.ERROR));
                }
            }
        };
        try {
            activity.startForegroundService(new Intent(activity, CaptureService.class)
                .putExtra(CaptureService.CONSENT, consent).putExtra(CaptureService.RECEIVER, receiver));
        } catch (RuntimeException error) {
            activity.toolAnswer(Action.CAPTURE_SCREEN.label, "Android could not start the approved screen capture.");
        }
    }

    void close() {
        if (activeLocationListener != null) activeLocationManager.removeUpdates(activeLocationListener);
        if (activeSensorListener != null) activeSensors.unregisterListener(activeSensorListener);
        activeLocationListener = null;
        activeSensorListener = null;
        main.removeCallbacksAndMessages(null);
    }
}
