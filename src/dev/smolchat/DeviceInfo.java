package dev.smolchat;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.app.usage.UsageStatsManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import android.os.StatFs;
import android.os.UserHandle;
import android.os.storage.StorageManager;
import android.text.format.DateUtils;
import android.text.format.Formatter;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class DeviceInfo {
    private final Context context;

    DeviceInfo(Context context) {
        this.context = context.getApplicationContext();
    }

    String battery() {
        Intent state = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state == null) return "Android did not provide a battery reading.";
        int level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        String percent = level >= 0 && scale > 0 ? Math.round(100f * level / scale) + "% remaining" : "Battery percentage unavailable";
        String source;
        switch (state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            case BatteryManager.BATTERY_PLUGGED_AC: source = "AC power"; break;
            case BatteryManager.BATTERY_PLUGGED_USB: source = "USB power"; break;
            case BatteryManager.BATTERY_PLUGGED_WIRELESS: source = "Wireless power"; break;
            case BatteryManager.BATTERY_PLUGGED_DOCK: source = "Charging dock"; break;
            default: source = "Unplugged";
        }
        String charging;
        switch (state.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            case BatteryManager.BATTERY_STATUS_CHARGING: charging = "Charging"; break;
            case BatteryManager.BATTERY_STATUS_FULL: charging = "Full"; break;
            case BatteryManager.BATTERY_STATUS_DISCHARGING: charging = "Discharging"; break;
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: charging = "Charging paused"; break;
            default: charging = "Charge status unavailable";
        }
        return percent + "\n" + charging + " · " + source;
    }

    String network() {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network active = cm.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
        if (caps == null) return "No active network.";
        List<String> types = new ArrayList<>();
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) types.add("VPN");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) types.add("Wi-Fi");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) types.add("Mobile data");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) types.add("Ethernet");
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) types.add("Bluetooth");
        return (types.isEmpty() ? "Other active network" : String.join(" + ", types)) + "\n" +
            (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ? "Android verified internet access." : "Internet access is unverified.");
    }

    String wifi() {
        WifiManager manager = context.getSystemService(WifiManager.class);
        if (manager == null) return "Wi-Fi is unavailable on this device.";
        if (!manager.isWifiEnabled()) return "Wi-Fi is off.";
        WifiInfo info = manager.getConnectionInfo();
        if (info == null || !android.net.wifi.SupplicantState.COMPLETED.equals(info.getSupplicantState())) {
            return network() + "\nAndroid did not report a connected Wi-Fi network.";
        }
        String ssid = info.getSSID();
        if (ssid == null || WifiManager.UNKNOWN_SSID.equals(ssid)) {
            ssid = "Network name unavailable. Enable precise location and turn Location on to see it.";
        } else if (ssid.length() > 1 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
            ssid = ssid.substring(1, ssid.length() - 1);
        }
        return ssid + (info.getRssi() > -127 ? "\nSignal " + info.getRssi() + " dBm" : "") +
            (info.getLinkSpeed() > 0 ? "\nLink speed " + info.getLinkSpeed() + " Mbps" : "");
    }

    String storage() {
        StatFs stat = new StatFs(context.getFilesDir().getAbsolutePath());
        long ownBytes = fileBytes(context.getFilesDir()) + fileBytes(context.getCacheDir());
        return format(stat.getAvailableBytes()) + " free of " + format(stat.getTotalBytes()) + " on internal storage.\n" +
            "Smol Chat files and cache use " + format(ownBytes) + ".";
    }

    String models() {
        return "SmolLM2 chat model · " + format(ModelFiles.CHAT.size) +
            "\nSmolVLM photo model · " + format(ModelFiles.VISION.size) +
            "\nSmolVLM image encoder · " + format(ModelFiles.PROJECTOR.size) +
            "\nBoth models are included in the app.";
    }

    private static long fileBytes(File dir) {
        File[] children = dir.listFiles();
        long size = 0;
        if (children != null) {
            for (File child : children) size += child.isDirectory() ? fileBytes(child) : child.length();
        }
        return size;
    }

    String memory() {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        Debug.MemoryInfo app = new Debug.MemoryInfo();
        Debug.getMemoryInfo(app);
        return format(memory.availMem) + " available of " + format(memory.totalMem) + " RAM.\n" +
            "Android reports " + (memory.lowMemory ? "low memory" : "normal memory pressure") + ".\n" +
            "Smol Chat currently uses about " + format(app.getTotalPss() * 1024L) +
            " of RAM (PSS). Android limits live RAM readings for other apps.";
    }

    String phone() {
        return Build.MANUFACTURER + " " + Build.MODEL + "\nAndroid " + Build.VERSION.RELEASE +
            " (API " + Build.VERSION.SDK_INT + ")\nSecurity patch " + Build.VERSION.SECURITY_PATCH;
    }

    String modes() {
        PowerManager power = context.getSystemService(PowerManager.class);
        NotificationManager notification = context.getSystemService(NotificationManager.class);
        String dnd;
        switch (notification.getCurrentInterruptionFilter()) {
            case NotificationManager.INTERRUPTION_FILTER_ALL: dnd = "Off"; break;
            case NotificationManager.INTERRUPTION_FILTER_PRIORITY: dnd = "Priority only"; break;
            case NotificationManager.INTERRUPTION_FILTER_ALARMS: dnd = "Alarms only"; break;
            case NotificationManager.INTERRUPTION_FILTER_NONE: dnd = "On, no interruptions"; break;
            default: dnd = "Unavailable";
        }
        return "Battery Saver · " + (power.isPowerSaveMode() ? "On" : "Off") + "\nDo Not Disturb · " + dnd +
            "\nScreen · " + (power.isInteractive() ? "Interactive" : "Inactive");
    }

    String bluetooth() {
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return "Bluetooth is unavailable on this device.";
        if (!adapter.isEnabled()) return "Bluetooth is off.";
        List<String> devices = new ArrayList<>();
        for (BluetoothDevice device : adapter.getBondedDevices()) {
            String name = device.getName();
            devices.add(name == null || name.isEmpty() ? "Unnamed device" : name);
        }
        Collections.sort(devices);
        return "Bluetooth is on.\n" + (devices.isEmpty() ? "No paired devices." : "Paired devices\n" + String.join("\n", devices));
    }

    String sensors() {
        SensorManager manager = context.getSystemService(SensorManager.class);
        Set<String> names = new java.util.TreeSet<>();
        for (Sensor sensor : manager.getSensorList(Sensor.TYPE_ALL)) names.add(sensor.getName());
        return names.isEmpty() ? "Android did not report any sensors." : String.join("\n", names);
    }

    boolean usageAllowed() {
        AppOpsManager ops = context.getSystemService(AppOpsManager.class);
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    String apps(boolean byStorage) {
        PackageManager pm = context.getPackageManager();
        UsageStatsManager usageManager = context.getSystemService(UsageStatsManager.class);
        long now = System.currentTimeMillis();
        Calendar midnight = Calendar.getInstance();
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);
        long start = midnight.getTimeInMillis();
        Map<String, Long> today = byStorage ? Collections.emptyMap() : usageToday(usageManager, start, now);
        Set<String> visible = new HashSet<>();
        visible.add(context.getPackageName());
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo info : pm.queryIntentActivities(launcher, 0)) visible.add(info.activityInfo.packageName);
        StorageStatsManager stats = context.getSystemService(StorageStatsManager.class);
        UserHandle user = Process.myUserHandle();
        List<AppRow> rows = new ArrayList<>();
        for (String packageName : visible) {
            try {
                ApplicationInfo app = pm.getApplicationInfo(packageName, 0);
                String label = String.valueOf(pm.getApplicationLabel(app));
                if (byStorage) {
                    StorageStats value = stats.queryStatsForPackage(
                        app.storageUuid == null ? StorageManager.UUID_DEFAULT : app.storageUuid, packageName, user);
                    long bytes = value.getAppBytes() + value.getDataBytes();
                    rows.add(new AppRow(bytes, label + " · " + format(bytes) + "\n  App " + format(value.getAppBytes()) +
                        " · Data " + format(value.getDataBytes()) + " (includes " + format(value.getCacheBytes()) + " cache)"));
                } else {
                    long duration = today.getOrDefault(packageName, 0L);
                    if (duration > 0) rows.add(new AppRow(duration, label + " · " + DateUtils.formatElapsedTime(duration / 1000)));
                }
            } catch (Exception ignored) {
                // An app can be removed or become inaccessible during the query.
            }
        }
        rows.sort((a, b) -> Long.compare(b.amount, a.amount));
        StringBuilder result = new StringBuilder(byStorage ? "Largest apps Android exposes\n" : "Estimated foreground time since midnight\n");
        if (rows.isEmpty()) return result + "No results available.";
        for (int i = 0; i < Math.min(rows.size(), 12); i++) result.append('\n').append(rows.get(i).text);
        return result.toString();
    }

    private static Map<String, Long> usageToday(UsageStatsManager manager, long start, long end) {
        android.app.usage.UsageEvents events = manager.queryEvents(start, end);
        Map<String, Long> started = new java.util.HashMap<>();
        Map<String, Long> totals = new java.util.HashMap<>();
        android.app.usage.UsageEvents.Event event = new android.app.usage.UsageEvents.Event();
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(event);
            String name = event.getPackageName();
            if (name == null) continue;
            if (event.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) {
                started.putIfAbsent(name, event.getTimeStamp());
            } else if (event.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_BACKGROUND) {
                Long entered = started.remove(name);
                long since = entered == null && !totals.containsKey(name) ? start :
                    entered == null ? event.getTimeStamp() : entered;
                totals.merge(name, Math.max(0L, event.getTimeStamp() - since), Long::sum);
            }
        }
        started.forEach((name, entered) -> totals.merge(name, Math.max(0L, end - entered), Long::sum));
        return totals;
    }

    String format(long bytes) {
        return Formatter.formatFileSize(context, bytes);
    }

    static String coordinates(android.location.Location point) {
        return String.format(Locale.US, "Latitude %.5f\nLongitude %.5f\nReported accuracy ±%.0f m",
            point.getLatitude(), point.getLongitude(), point.getAccuracy());
    }

    private static final class AppRow {
        final long amount;
        final String text;

        AppRow(long amount, String text) {
            this.amount = amount;
            this.text = text;
        }
    }
}
