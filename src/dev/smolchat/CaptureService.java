package dev.smolchat;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

public final class CaptureService extends Service {
    static final int STARTED = 1;
    static final String CONSENT = "consent";
    static final String RECEIVER = "receiver";
    static final String PATH = "path";
    static final String ERROR = "error";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private Image pendingFrame;
    private ResultReceiver receiver;
    private long captureAfter;
    private int density, width, height;
    private boolean running;

    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            finish(null, "Android stopped screen sharing.");
        }

        @Override public void onCapturedContentResize(int newWidth, int newHeight) {
            if (!running || display == null) return;
            try {
                resize(newWidth, newHeight);
            } catch (RuntimeException error) {
                finish(null, "Could not resize the screen capture.");
            }
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_NOT_STICKY;
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        receiver = intent.getParcelableExtra(RECEIVER);
        Intent consent = intent.getParcelableExtra(CONSENT);
        running = true;
        try {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel("screen-capture", "Screen capture",
                NotificationManager.IMPORTANCE_LOW));
            Notification notification = new Notification.Builder(this, "screen-capture")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Smol Chat is capturing one image")
                .setOngoing(true).build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(1, notification);
            if (receiver == null || consent == null) throw new IllegalStateException("Screen capture needs Android consent.");
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            projection = manager.getMediaProjection(Activity.RESULT_OK, consent);
            if (projection == null) throw new IllegalStateException("Could not start the approved capture.");
            projection.registerCallback(callback, handler);

            DisplayMetrics metrics = new DisplayMetrics();
            getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
            density = metrics.densityDpi;
            captureAfter = SystemClock.uptimeMillis() + 1800;
            resize(metrics.widthPixels, metrics.heightPixels);
            display = projection.createVirtualDisplay("Smol Chat capture", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
            if (display == null) throw new IllegalStateException("Could not open the capture surface.");
            receiver.send(STARTED, Bundle.EMPTY);
            handler.postDelayed(() -> {
                Image image = pendingFrame;
                pendingFrame = null;
                if (image != null) save(image);
            }, 1800);
            handler.postDelayed(() -> finish(null, "No screen image arrived. Return to Smol Chat and try again."), 10000);
        } catch (RuntimeException error) {
            finish(null, error.getMessage() == null ? "Could not start screen capture." : error.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void resize(int requestedWidth, int requestedHeight) {
        double scale = Math.min(1, 1600.0 / Math.max(requestedWidth, requestedHeight));
        int newWidth = Math.max(1, (int)(requestedWidth * scale));
        int newHeight = Math.max(1, (int)(requestedHeight * scale));
        if (newWidth == width && newHeight == height) return;
        ImageReader old = reader;
        reader = ImageReader.newInstance(newWidth, newHeight, PixelFormat.RGBA_8888, 3);
        width = newWidth;
        height = newHeight;
        reader.setOnImageAvailableListener(this::frame, handler);
        if (display != null) {
            display.resize(width, height, density);
            display.setSurface(reader.getSurface());
        }
        if (pendingFrame != null) {
            pendingFrame.close();
            pendingFrame = null;
        }
        if (old != null) old.close();
    }

    private void frame(ImageReader source) {
        if (!running || reader != source) return;
        Image image;
        try {
            image = source.acquireLatestImage();
        } catch (RuntimeException error) {
            finish(null, "Android could not read the captured screen.");
            return;
        }
        if (image == null) return;
        if (pendingFrame != null) pendingFrame.close();
        pendingFrame = null;
        if (SystemClock.uptimeMillis() < captureAfter) {
            pendingFrame = image;
            return;
        }
        save(image);
    }

    private void save(Image frame) {
        File result = null;
        try (Image image = frame) {
            Image.Plane plane = image.getPlanes()[0];
            int paddedWidth = plane.getRowStride() / plane.getPixelStride();
            Bitmap padded = Bitmap.createBitmap(paddedWidth, image.getHeight(), Bitmap.Config.ARGB_8888);
            Bitmap cropped = padded;
            try {
                ByteBuffer bytes = plane.getBuffer();
                if (bytes.remaining() < padded.getByteCount()) {
                    ByteBuffer complete = ByteBuffer.allocate(padded.getByteCount());
                    complete.put(bytes).rewind();
                    bytes = complete;
                }
                padded.copyPixelsFromBuffer(bytes);
                cropped = Bitmap.createBitmap(padded, 0, 0, image.getWidth(), image.getHeight());
                result = File.createTempFile("capture-", ".png", getCacheDir());
                try (FileOutputStream output = new FileOutputStream(result)) {
                    if (!cropped.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IllegalStateException("Could not save the capture.");
                }
            } finally {
                if (cropped != padded) cropped.recycle();
                padded.recycle();
            }
        } catch (Exception error) {
            if (result != null) result.delete();
            finish(null, "Could not read this screen. Protected content may be blank.");
            return;
        }
        finish(result, null);
    }

    private void finish(File file, String error) {
        if (!running) return;
        running = false;
        if (receiver != null) {
            Bundle result = new Bundle();
            if (file != null) result.putString(PATH, file.getAbsolutePath());
            else result.putString(ERROR, error);
            receiver.send(file == null ? Activity.RESULT_CANCELED : Activity.RESULT_OK, result);
        }
        release();
        stopForeground(true);
        stopSelf();
    }

    private void release() {
        handler.removeCallbacksAndMessages(null);
        if (pendingFrame != null) {
            pendingFrame.close();
            pendingFrame = null;
        }
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) {
            projection.unregisterCallback(callback);
            projection.stop();
        }
        display = null;
        reader = null;
        projection = null;
        receiver = null;
    }

    @Override public void onDestroy() {
        running = false;
        release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
