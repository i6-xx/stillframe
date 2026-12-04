package app.stillframe.android;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import org.json.JSONArray;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mobile.Connection;
import mobile.Mobile;

final class Sender {
    static final int MAX_PHOTOS = 30;
    static final ExecutorService RELAY_WORKER = Executors.newSingleThreadExecutor();

    private final Context context;
    private final String config;
    private final Handler main = new Handler(Looper.getMainLooper());

    final ArrayList<Uri> photos = new ArrayList<>();
    List<String> frames = Collections.emptyList();
    String destination;
    String caption = "";
    boolean fit = true;
    boolean busy;
    boolean failed;
    String status = "";
    Runnable onChange;

    Sender(Context context) {
        this.context = context.getApplicationContext();
        config = configPath(context);
        destination = preferences().getString("destination", "");
        fit = preferences().getBoolean("fit", true);
    }

    String senderName() {
        String saved = preferences().getString("sender", "").trim();
        if (!saved.isEmpty()) return saved;
        try {
            String deviceName = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
            if (deviceName != null && !deviceName.trim().isEmpty()) return deviceName.trim();
        } catch (SecurityException ignored) {
            // Some devices restrict access to the phone name.
        }
        return context.getString(R.string.app_name);
    }

    static String configPath(Context context) {
        return new File(context.getFilesDir(), "frameo/config.json").getAbsolutePath();
    }

    void select(String frame) {
        destination = frame;
        preferences().edit().putString("destination", frame).apply();
        update("", false);
    }

    void setFit(boolean fit) {
        this.fit = fit;
        preferences().edit().putBoolean("fit", fit).apply();
    }

    void load() {
        try {
            String previousDestination = destination;
            String preferred = preferences().getString("destination", "");
            frames = readFrames();
            destination = frames.contains(preferred) ? preferred : frames.isEmpty() ? "" : frames.get(0);
            if (!previousDestination.equals(destination)) update("", false);
        } catch (Exception | LinkageError error) {
            update(error instanceof LinkageError ? "Photo delivery could not start on this device."
                    : "Could not load your paired frames.", true);
        }
    }

    void addPhotos(List<Uri> incoming) {
        boolean overLimit = false;
        for (Uri uri : incoming) {
            if (uri == null || !"content".equals(uri.getScheme()) || photos.contains(uri)) continue;
            if (photos.size() == MAX_PHOTOS) {
                overLimit = true;
                break;
            }
            photos.add(uri);
        }
        update(overLimit ? "You can select up to 30 photos at a time." : "", overLimit);
    }

    void removePhoto(Uri uri) {
        photos.remove(uri);
        update("", false);
    }

    void pair(String code, String name, String sender) {
        String author = sender.isEmpty() ? senderName() : sender;
        run("Pairing with your frame…", () -> {
            String paired = Mobile.pairWithNames(config, code, name, author);
            new PhotoPreviewCache(context.getCacheDir(), paired).clear();
            List<String> savedFrames = readFrames();
            main.post(() -> {
                frames = savedFrames;
                destination = paired;
                preferences().edit().putString("destination", paired).putString("sender", author).apply();
                complete("Paired with " + paired + ".", false);
            });
        });
    }

    void updateNames(String current, String name, String sender) {
        String updated = name.isEmpty() ? current : name;
        String author = sender.isEmpty() ? senderName() : sender;
        run("Saving names…", () -> {
            Mobile.updateNames(config, current, updated, author);
            if (!current.equals(updated)) {
                new PhotoPreviewCache(context.getCacheDir(), current).clear();
                new PhotoPreviewCache(context.getCacheDir(), updated).clear();
            }
            List<String> savedFrames = readFrames();
            main.post(() -> {
                frames = savedFrames;
                if (destination.equals(current)) destination = updated;
                preferences().edit().putString("destination", destination).putString("sender", author).apply();
                complete("Names saved.", false);
            });
        });
    }

    void forget(String name) {
        run("Forgetting the frame…", () -> {
            Mobile.forget(config, name);
            new PhotoPreviewCache(context.getCacheDir(), name).clear();
            List<String> savedFrames = readFrames();
            main.post(() -> {
                frames = savedFrames;
                destination = frames.isEmpty() ? "" : frames.get(0);
                preferences().edit().putString("destination", destination).apply();
                complete("Forgot " + name + ".", false);
            });
        });
    }

    void send() {
        if (photos.isEmpty() || !frames.contains(destination)) return;
        List<Uri> batch = new ArrayList<>(photos);
        String frame = destination;
        String message = caption.trim();
        boolean scaleToFit = fit;
        run("Preparing your photos…", () -> sendBatch(batch, frame, message, scaleToFit));
    }

    private void sendBatch(List<Uri> batch, String frame, String caption, boolean fit) {
        Connection connection = null;
        int sent = 0;
        try {
            for (Uri uri : batch) {
                int number = sent + 1;
                File jpeg = File.createTempFile("outgoing-", ".jpg", context.getCacheDir());
                try {
                    try {
                        PhotoFiles.writeJpeg(context.getContentResolver(), uri, jpeg);
                    } catch (IOException | RuntimeException error) {
                        throw new IOException("Photo " + number + " could not be opened. Remove it or select it again.");
                    }
                    if (connection == null) {
                        main.post(() -> update("Connecting to " + frame + "…", false));
                        connection = Mobile.connect(config, frame);
                    }
                    main.post(() -> update("Sending photo " + number + " of " + batch.size() + "…", false));
                    connection.send(jpeg.getAbsolutePath(), caption, fit);
                    sent++;
                    main.post(() -> photos.remove(uri));
                } finally {
                    jpeg.delete();
                }
            }
            String summary = sent == 1 ? "Sent one photo to " : "Sent " + sent + " photos to ";
            main.post(() -> {
                this.caption = "";
                complete(summary + frame + ".", false);
            });
        } catch (Exception error) {
            String prefix = sent == 0 ? "" : sent + " of " + batch.size() + " sent. ";
            main.post(() -> complete(prefix + message(error), true));
        } finally {
            if (connection != null) connection.close();
        }
    }

    private List<String> readFrames() throws Exception {
        JSONArray entries = new JSONArray(Mobile.frames(config));
        List<String> names = new ArrayList<>();
        for (int index = 0; index < entries.length(); index++) names.add(entries.getString(index));
        return names;
    }

    private android.content.SharedPreferences preferences() {
        return context.getSharedPreferences("sender", Context.MODE_PRIVATE);
    }

    private void run(String pending, Operation action) {
        if (busy) return;
        busy = true;
        update(pending, false);
        RELAY_WORKER.execute(() -> {
            try {
                action.run();
            } catch (Exception | LinkageError error) {
                main.post(() -> complete(error instanceof LinkageError ? "Photo delivery could not start on this device."
                        : message(error), true));
            }
        });
    }

    private String message(Throwable error) {
        return error.getMessage() == null ? "Something went wrong. Try again." : error.getMessage();
    }

    private void complete(String value, boolean failed) {
        busy = false;
        update(value, failed);
    }

    private void update(String value, boolean failed) {
        status = value;
        this.failed = failed;
        if (onChange != null) onChange.run();
    }

    private interface Operation {
        void run() throws Exception;
    }
}
