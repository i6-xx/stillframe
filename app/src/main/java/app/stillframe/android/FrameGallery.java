package app.stillframe.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import mobile.Connection;
import mobile.Mobile;

import static app.stillframe.android.StillframeUi.FULL;
import static app.stillframe.android.StillframeUi.WRAP;
import static app.stillframe.android.StillframeUi.Style;

final class FrameGallery {
    private static final int SAVE_PHOTO = 71;
    private static final int SAVE_BATCH = 72;
    private final ArrayList<Photo> photos = new ArrayList<>();
    private final Set<Long> selectedIds = new HashSet<>();
    private final Set<String> unavailablePreviews = new HashSet<>();
    private final LruCache<String, Bitmap> previews = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    private final MainActivity activity;
    private final StillframeUi ui;
    private final Sender sender;
    private final FrameDialogs frames;
    private LinearLayout body;
    private String frame;
    private PhotoPreviewCache diskPreviews;
    private final String config;
    private GridView grid;
    private TextView count;
    private TextView status;
    private TextView accessHint;
    private LinearLayout accessPanel;
    private Button permission;
    private Button pair;
    private ImageButton refresh;
    private Button select;
    private Button done;
    private LinearLayout batchActions;
    private Button batchDownload;
    private Button batchVisibility;
    private Button batchDelete;
    private PhotoAdapter adapter;
    private Dialog viewer;
    private LinearLayout viewerActions;
    private boolean loaded;
    private boolean canView;
    private boolean canManage;
    private boolean busy;
    private boolean loading;
    private boolean started;
    private boolean shown = true;
    private boolean loadingPreview;
    private int previewGeneration;
    private int cellEdge;
    private int restorePosition;
    private Long restorePhoto;
    private Long viewingPhoto;
    private SaveFile pendingSave;
    private BatchDownload pendingBatch;
    private boolean selecting;

    // Owned by the relay worker together with the sender's transport operations.
    private Connection connection;
    private String connectionFrame;

    FrameGallery(MainActivity activity, StillframeUi ui, Sender sender, FrameDialogs frames, Bundle saved) {
        this.activity = activity;
        this.ui = ui;
        this.sender = sender;
        this.frames = frames;
        frame = sender.destination;
        diskPreviews = new PhotoPreviewCache(activity.getCacheDir(), frame);
        config = Sender.configPath(activity);
        if (saved != null) {
            String staged = saved.getString("pendingSave");
            if (staged != null) pendingSave = new SaveFile(new File(activity.getCacheDir(), staged), "", "");
            String batchFrame = saved.getString("batchFrame");
            long[] batchIds = saved.getLongArray("batchIds");
            if (batchFrame != null && batchIds != null) pendingBatch = new BatchDownload(batchFrame, batchIds);
            if (frame.equals(saved.getString("frame"))) {
                restorePosition = saved.getInt("scrollPosition");
                if (saved.containsKey("viewerPhoto")) restorePhoto = saved.getLong("viewerPhoto");
                selecting = saved.getBoolean("selecting");
                long[] ids = saved.getLongArray("selectedIds");
                if (ids != null) for (long id : ids) selectedIds.add(id);
            }
        }
    }

    void onStart() {
        started = true;
        resumeGallery();
    }

    void onStop() {
        started = false;
        Sender.RELAY_WORKER.execute(this::disconnect);
    }

    void saveState(Bundle out) {
        if (pendingSave != null) out.putString("pendingSave", pendingSave.file.getName());
        if (pendingBatch != null) {
            out.putString("batchFrame", pendingBatch.frame);
            out.putLongArray("batchIds", pendingBatch.ids);
        }
        if (selecting) {
            out.putBoolean("selecting", true);
            long[] ids = new long[selectedIds.size()];
            int index = 0;
            for (long id : selectedIds) ids[index++] = id;
            out.putLongArray("selectedIds", ids);
        }
        out.putString("frame", frame);
        out.putInt("scrollPosition", loaded ? grid.getFirstVisiblePosition() : restorePosition);
        Long viewerId = viewingPhoto == null ? restorePhoto : viewingPhoto;
        if (viewerId != null) out.putLong("viewerPhoto", viewerId);
    }

    void onDestroy() {
        if (viewer != null) viewer.dismiss();
        if (pendingSave != null && !activity.isChangingConfigurations()) pendingSave.file.delete();
    }

    boolean isBusy() {
        return busy || pendingSave != null || pendingBatch != null;
    }

    boolean hasPendingAction() {
        return isBusy() && !loading;
    }

    boolean isSelecting() {
        return selecting;
    }

    boolean finishSelection() {
        if (!selecting) return false;
        selecting = false;
        selectedIds.clear();
        updateSelection();
        return true;
    }

    void onConfigurationChanged() {
        updateGutter();
        updateControls();
        arrangeViewerActions();
    }

    void setShown(boolean shown) {
        if (this.shown == shown) return;
        this.shown = shown;
        if (shown) {
            resumeGallery();
        } else {
            restorePhoto = null;
            if (viewer != null) viewer.dismiss();
        }
    }

    void markForRefresh() {
        loaded = false;
    }

    private void resumeGallery() {
        if (!started || !shown || isBusy() || sender.busy) return;
        if (!frame.isEmpty() && !loaded) reload();
        else loadNextPreview();
    }

    View createView() {
        body = ui.column();
        updateGutter();

        LinearLayout summary = new LinearLayout(activity);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        count = ui.heading("", 20);
        summary.addView(count, new LinearLayout.LayoutParams(0, WRAP, 1));
        select = ui.button("Select", Style.PLAIN, () -> {
            selecting = true;
            updateSelection();
        });
        select.setContentDescription("Select photos");
        summary.addView(select);
        done = ui.button("Done", Style.PLAIN, this::finishSelection);
        summary.addView(done);
        refresh = ui.iconButton(R.drawable.ic_refresh, "Refresh gallery", this::reload);
        summary.addView(refresh, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        ui.add(body, summary, 1);

        accessPanel = ui.column();
        accessPanel.setBackground(ui.shape(ui.color(R.color.tonal), 16, 0));
        accessPanel.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        accessHint = ui.label("", 14, R.color.on_tonal);
        ui.add(accessPanel, accessHint, 0);
        permission = ui.button("", Style.OUTLINE, () -> askAccess(canView));
        ui.add(accessPanel, permission, 6);
        ui.add(body, accessPanel, 3);

        status = ui.label("", 14, R.color.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(body, status, 6);
        status.setVisibility(View.GONE);

        pair = ui.button("Pair a frame", Style.PRIMARY, frames::pair);
        ui.add(body, pair, 12);

        grid = new GridView(activity);
        grid.setHorizontalSpacing(ui.dp(6));
        grid.setVerticalSpacing(ui.dp(6));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, ui.dp(8));
        grid.setDrawSelectorOnTop(true);
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed}, ui.shape(0x26000000, 8, 0));
        selector.addState(new int[]{android.R.attr.state_focused}, ui.shape(0, 8, ui.color(R.color.primary)));
        selector.addState(new int[0], ui.shape(0, 8, 0));
        grid.setSelector(selector);
        adapter = new PhotoAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (isBusy() || sender.busy) return;
            Photo photo = photos.get(position);
            if (selecting) toggleSelected(photo);
            else openPhoto(photo);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (isBusy() || sender.busy) return false;
            toggleSelected(photos.get(position));
            return true;
        });
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {}
            @Override public void onScroll(AbsListView view, int first, int count, int total) {
                grid.post(FrameGallery.this::loadNextPreview);
            }
        });
        grid.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL && r > l) resizeGrid(r - l);
        });
        LinearLayout.LayoutParams gridSize = new LinearLayout.LayoutParams(FULL, 0, 1);
        gridSize.topMargin = ui.dp(8);
        body.addView(grid, gridSize);

        batchActions = new LinearLayout(activity);
        batchActions.setPadding(0, ui.dp(4), 0, ui.dp(10));
        batchDownload = ui.button("Download", Style.PRIMARY, this::chooseBatchFolder);
        batchVisibility = ui.button("Hide", Style.OUTLINE, () -> {
            List<Photo> batch = selectedPhotos();
            setVisibility(batch, batch.stream().noneMatch(photo -> photo.visible));
        });
        batchDelete = ui.button("Delete", Style.OUTLINE, () -> confirmDelete(selectedPhotos(), null));
        batchActions.addView(batchDownload);
        batchActions.addView(batchVisibility);
        batchActions.addView(batchDelete);
        ui.add(body, batchActions, 0);
        updateControls();
        return body;
    }

    private void updateGutter() {
        int gutter = ui.gutter(940);
        body.setPadding(gutter, ui.dp(5), gutter, 0);
    }

    private void resizeGrid(int width) {
        int gap = ui.dp(6);
        int columns = Math.max(1, (width + gap) / ui.dp(104));
        int edge = (width - (columns - 1) * gap) / columns;
        if (edge == cellEdge && columns == grid.getNumColumns()) return;
        int first = grid.getFirstVisiblePosition();
        cellEdge = edge;
        grid.setNumColumns(columns);
        adapter.notifyDataSetChanged();
        if (first > 0) grid.setSelection(first);
    }

    void onSenderChanged() {
        if (!frame.equals(sender.destination)) {
            frame = sender.destination;
            diskPreviews = new PhotoPreviewCache(activity.getCacheDir(), frame);
            restorePosition = 0;
            restorePhoto = null;
            previewGeneration++;
            loaded = false;
            canView = false;
            canManage = false;
            selecting = false;
            selectedIds.clear();
            photos.clear();
            previews.evictAll();
            unavailablePreviews.clear();
            adapter.notifyDataSetChanged();
            grid.setSelection(0);
            showStatus("", false);
            resumeGallery();
        }
        updateControls();
    }

    private void toggleSelected(Photo photo) {
        selecting = true;
        if (!selectedIds.add(photo.id)) selectedIds.remove(photo.id);
        updateSelection();
    }

    private List<Photo> selectedPhotos() {
        List<Photo> selected = new ArrayList<>();
        for (Photo photo : photos) if (selectedIds.contains(photo.id)) selected.add(photo);
        return selected;
    }

    private void updateSelection() {
        adapter.notifyDataSetChanged();
        updateControls();
        activity.onGalleryWorkChanged();
    }

    private void updateControls() {
        boolean working = isBusy() || sender.busy;
        boolean paired = !frame.isEmpty();
        refresh.setEnabled(!working && paired);
        refresh.setVisibility(paired && !selecting ? View.VISIBLE : View.GONE);
        select.setVisibility(!selecting && canView && !photos.isEmpty() ? View.VISIBLE : View.GONE);
        select.setEnabled(!working);
        done.setVisibility(selecting ? View.VISIBLE : View.GONE);
        done.setEnabled(!working);
        pair.setVisibility(paired ? View.GONE : View.VISIBLE);
        pair.setEnabled(!working);
        if (selecting) count.setText(activity.getString(R.string.selected_photo_count, selectedIds.size()));
        else count.setText(!paired ? "No frame paired" : !loaded || !canView ? "Frame photos" : photoCount());
        accessPanel.setVisibility(!selecting && loaded && !canManage ? View.VISIBLE : View.GONE);
        accessHint.setText(canView ? "Display, hide, or delete photos with management access."
                : "Approve photo access on the frame to see its gallery.");
        accessHint.setVisibility(canView && activity.getResources().getConfiguration().screenHeightDp < 450
                ? View.GONE : View.VISIBLE);
        permission.setText(canView ? "Request management access" : "Request photo access");
        permission.setEnabled(!working);
        updateBatchActions(working);
    }

    private void updateBatchActions(boolean working) {
        batchActions.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (!selecting) return;
        boolean enabled = !working && canView && !selectedIds.isEmpty();
        batchDownload.setEnabled(enabled);
        batchVisibility.setEnabled(enabled && canManage);
        batchDelete.setEnabled(enabled && canManage);
        batchVisibility.setVisibility(canManage ? View.VISIBLE : View.GONE);
        batchDelete.setVisibility(canManage ? View.VISIBLE : View.GONE);
        boolean show = !selectedIds.isEmpty() && photos.stream()
                .noneMatch(photo -> photo.visible && selectedIds.contains(photo.id));
        batchVisibility.setText(show ? "Show" : "Hide");
        batchVisibility.setContentDescription(show ? "Show selected in slideshow" : "Hide selected from slideshow");
        batchDelete.setContentDescription("Delete selected photos");
        batchDownload.setContentDescription("Download selected photos");
        Button[] actions = {batchDownload, batchVisibility, batchDelete};
        int widest = 0;
        int visibleActions = 0;
        for (Button action : actions) {
            if (action.getVisibility() == View.GONE) continue;
            int width = (int) Math.ceil(action.getPaint().measureText(action.getText().toString())) + ui.dp(34);
            widest = Math.max(widest, width);
            visibleActions++;
        }
        int screenWidth = activity.getResources().getConfiguration().screenWidthDp;
        boolean row = widest * visibleActions <= ui.dp(screenWidth) - ui.gutter(940) * 2;
        batchActions.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        for (int i = 0; i < actions.length; i++) {
            LinearLayout.LayoutParams size = row ? new LinearLayout.LayoutParams(0, WRAP, 1)
                    : new LinearLayout.LayoutParams(FULL, WRAP);
            if (i > 0 && row) size.setMarginStart(ui.dp(8));
            if (i > 0 && !row) size.topMargin = ui.dp(6);
            actions[i].setLayoutParams(size);
        }
    }

    private void showStatus(String message, boolean error) {
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(message);
        status.setTextColor(ui.color(error ? R.color.error : R.color.muted));
    }

    private void reload() {
        if (frame.isEmpty() || isBusy() || sender.busy) return;
        String target = frame;
        loading = true;
        submit("Loading frame photos…", () -> {
            disconnect();
            return connected(target).listPhotos();
        }, this::applyListing);
    }

    private void askAccess(boolean manage) {
        String target = frame;
        submit("Tap Allow on the frame to grant " + (manage ? "photo management." : "photo access."), () -> {
            Connection active = connected(target);
            active.requestPhotoAccess(manage);
            return active.listPhotos();
        }, this::applyListing);
    }

    private void applyListing(String data) {
        try {
            JSONObject listing = new JSONObject(data);
            JSONArray entries = listing.getJSONArray("photos");
            ArrayList<Photo> updated = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.getJSONObject(i);
                updated.add(new Photo(item.getLong("id"), item.getLong("date"), item.getBoolean("visible")));
            }
            canView = listing.getBoolean("canView");
            canManage = listing.getBoolean("canManage");
            loaded = true;
            previewGeneration++;
            photos.clear();
            if (canView) photos.addAll(updated);
            Set<String> listedPreviews = new HashSet<>();
            Set<Long> listedIds = new HashSet<>();
            for (Photo photo : photos) {
                listedPreviews.add(photo.previewKey);
                listedIds.add(photo.id);
            }
            selectedIds.retainAll(listedIds);
            if (!canView) selecting = false;
            PhotoPreviewCache cache = diskPreviews;
            Sender.RELAY_WORKER.execute(() -> cache.retain(listedPreviews));
            unavailablePreviews.clear();
            if (!canView) previews.evictAll();
            adapter.notifyDataSetChanged();
            updateControls();
            activity.onGalleryWorkChanged();
            showStatus(canView && photos.isEmpty() ? "This frame has no photos." : "", false);
            if (restorePosition > 0 && !photos.isEmpty()) {
                grid.setSelection(Math.min(restorePosition, photos.size() - 1));
                restorePosition = 0;
            }
            if (restorePhoto != null) {
                long id = restorePhoto;
                restorePhoto = null;
                for (Photo photo : photos) {
                    if (photo.id == id) {
                        openPhoto(photo);
                        break;
                    }
                }
            }
        } catch (Exception error) {
            showStatus("Could not read the frame’s gallery.", true);
        }
    }

    private String photoCount() {
        return photos.size() == 1 ? "1 photo" : photos.size() + " photos";
    }

    private void openPhoto(Photo photo) {
        String target = frame;
        PhotoPreviewCache cache = diskPreviews;
        Dialog dialog = new Dialog(activity, R.style.AppTheme);
        viewer = dialog;
        viewingPhoto = photo.id;
        LinearLayout content = ui.column();
        content.setBackgroundColor(ui.color(R.color.background));
        ui.insets(content, keyboard -> {});
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        ImageButton back = ui.iconButton(R.drawable.ic_back, "Back to gallery", dialog::dismiss);
        top.addView(back, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        TextView title = ui.heading(photo.label(), 18);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        if (canManage) {
            ImageButton more = ui.iconButton(R.drawable.ic_more, "More photo actions", () -> {});
            more.setOnClickListener(anchor -> {
                PopupMenu menu = new PopupMenu(activity, anchor);
                menu.getMenu().add(0, 1, 0, photo.visible ? "Hide from slideshow" : "Show in slideshow");
                menu.getMenu().add("Delete photo");
                menu.setOnMenuItemClickListener(item -> {
                    if (item.getItemId() == 1) {
                        dialog.dismiss();
                        setVisibility(List.of(photo), !photo.visible);
                    } else {
                        confirmDelete(List.of(photo), dialog);
                    }
                    return true;
                });
                menu.show();
            });
            top.addView(more, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        }
        content.addView(top);

        ImageView image = new ImageView(activity);
        image.setBackgroundColor(ui.color(R.color.surface));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(photo.label());
        content.addView(image, new LinearLayout.LayoutParams(FULL, 0, 1));
        Bitmap preview = previews.get(photo.previewKey);
        if (preview == null) {
            image.setScaleType(ImageView.ScaleType.CENTER);
            image.setImageDrawable(ui.icon(R.drawable.ic_photos, R.color.muted));
        } else {
            image.setImageBitmap(preview);
        }

        if (!photo.visible) {
            TextView hidden = ui.label("Hidden from slideshow", 14, R.color.muted);
            hidden.setPadding(ui.dp(16), ui.dp(5), ui.dp(16), 0);
            ui.add(content, hidden, 0);
        }
        viewerActions = ui.column();
        viewerActions.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(10));
        if (canManage && photo.visible) {
            viewerActions.addView(ui.button("Display on frame", Style.PRIMARY, () -> {
                dialog.dismiss();
                display(target, photo);
            }));
        }
        viewerActions.addView(ui.button("Download", Style.OUTLINE, () -> {
            dialog.dismiss();
            download(target, photo);
        }));
        arrangeViewerActions();
        content.addView(viewerActions);
        dialog.setOnDismissListener(ignored -> {
            if (viewer != dialog) return;
            viewer = null;
            viewingPhoto = null;
            viewerActions = null;
        });
        Window window = dialog.getWindow();
        ui.setupWindow(window);
        dialog.setContentView(content);
        dialog.show();
        window.setLayout(FULL, FULL);
        content.requestApplyInsets();

        Sender.RELAY_WORKER.execute(() -> {
            try {
                Bitmap bitmap = readPreview(cache, target, photo, 1400);
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    image.setImageBitmap(bitmap);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (dialog.isShowing() && image.getScaleType() == ImageView.ScaleType.CENTER) {
                        image.setContentDescription("Preview unavailable. Download to open the photo.");
                    }
                });
            }
        });
    }

    private void arrangeViewerActions() {
        if (viewerActions == null) return;
        boolean landscape = activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        viewerActions.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        for (int i = 0; i < viewerActions.getChildCount(); i++) {
            LinearLayout.LayoutParams size = landscape
                    ? new LinearLayout.LayoutParams(0, WRAP, 1)
                    : new LinearLayout.LayoutParams(FULL, WRAP);
            if (i > 0 && landscape) size.setMarginStart(ui.dp(8));
            if (i > 0 && !landscape) size.topMargin = ui.dp(8);
            viewerActions.getChildAt(i).setLayoutParams(size);
        }
    }

    private void display(String target, Photo photo) {
        submit("Sending display request…", () -> {
            readyConnection(target).displayPhoto(photo.id);
            return photo;
        }, displayed -> showStatus("Display request sent to " + target + ".", false));
    }

    private void confirmDelete(List<Photo> batch, Dialog viewer) {
        if (!canManage || batch.isEmpty() || isBusy() || sender.busy) return;
        String target = frame;
        PhotoPreviewCache cache = diskPreviews;
        boolean single = batch.size() == 1;
        String noun = single ? "this photo" : "these " + batch.size() + " photos";
        new AlertDialog.Builder(activity).setTitle(single ? "Delete photo from frame?" : "Delete " + batch.size() + " photos?")
                .setMessage("This permanently removes " + noun + " from " + target + ".")
                .setNegativeButton("Cancel", null)
                .setPositiveButton(single ? "Delete photo" : "Delete " + batch.size() + " photos", (dialog, which) -> {
                    if (viewer != null) viewer.dismiss();
                    submit(single ? "Deleting photo…" : "Deleting photos…", () -> {
                        readyConnection(target).deletePhotos(photoIds(batch));
                        for (Photo photo : batch) cache.remove(photo.previewKey);
                        return batch;
                    }, deleted -> {
                        photos.removeAll(deleted);
                        for (Photo photo : deleted) {
                            selectedIds.remove(photo.id);
                            previews.remove(photo.previewKey);
                        }
                        if (selectedIds.isEmpty()) selecting = false;
                        updateSelection();
                        showStatus(single ? "Photo deleted from the frame." : deleted.size() + " photos deleted.", false);
                    });
                }).show();
    }

    private void setVisibility(List<Photo> batch, boolean visible) {
        if (!canManage || batch.isEmpty()) return;
        String target = frame;
        submit(visible ? "Showing photos in slideshow…" : "Hiding photos from slideshow…", () -> {
            readyConnection(target).setPhotosVisible(photoIds(batch), visible);
            Set<Long> changed = new HashSet<>();
            for (Photo photo : batch) changed.add(photo.id);
            return changed;
        }, changed -> {
            for (int i = 0; i < photos.size(); i++) {
                Photo photo = photos.get(i);
                if (changed.contains(photo.id)) photos.set(i, new Photo(photo.id, photo.date, visible));
            }
            updateSelection();
            String result = changed.size() == 1 ? "Photo " : changed.size() + " photos ";
            showStatus(result + (visible ? "shown in slideshow." : "hidden from slideshow."), false);
        });
    }

    private String photoIds(List<Photo> batch) {
        JSONArray ids = new JSONArray();
        for (Photo photo : batch) ids.put(photo.id);
        return ids.toString();
    }

    private void download(String target, Photo photo) {
        submit("Downloading original photo…", () -> fetchOriginal(readyConnection(target), photo.id), file -> {
            pendingSave = file;
            updateControls();
            activity.onGalleryWorkChanged();
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(file.type).putExtra(Intent.EXTRA_TITLE, file.name);
            try {
                activity.startActivityForResult(save, SAVE_PHOTO);
            } catch (ActivityNotFoundException error) {
                pendingSave = null;
                file.file.delete();
                updateControls();
                activity.onGalleryWorkChanged();
                showStatus("Android's file picker is unavailable.", true);
            }
        });
    }

    private void chooseBatchFolder() {
        List<Photo> batch = selectedPhotos();
        if (batch.isEmpty() || isBusy() || sender.busy) return;
        long[] ids = new long[batch.size()];
        for (int i = 0; i < batch.size(); i++) ids[i] = batch.get(i).id;
        pendingBatch = new BatchDownload(frame, ids);
        updateControls();
        activity.onGalleryWorkChanged();
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), SAVE_BATCH);
        } catch (ActivityNotFoundException error) {
            pendingBatch = null;
            updateControls();
            activity.onGalleryWorkChanged();
            showStatus("Android's folder picker is unavailable.", true);
        }
    }

    void onActivityResult(int request, int result, Intent data) {
        Uri destination = data == null || result != Activity.RESULT_OK ? null : data.getData();
        if (request == SAVE_BATCH && pendingBatch != null) {
            BatchDownload batch = pendingBatch;
            pendingBatch = null;
            if (destination == null) {
                updateControls();
                activity.onGalleryWorkChanged();
                showStatus("Download canceled.", false);
                resumeGallery();
            } else {
                downloadBatch(batch, destination);
            }
            return;
        }
        if (request != SAVE_PHOTO || pendingSave == null) return;
        File staged = pendingSave.file;
        pendingSave = null;
        if (destination == null) {
            staged.delete();
            updateControls();
            activity.onGalleryWorkChanged();
            showStatus("Download canceled.", false);
            return;
        }
        submit("Saving photo…", () -> {
            try {
                saveOriginal(staged, destination);
            } finally {
                staged.delete();
            }
            return destination;
        }, saved -> showStatus("Photo saved.", false));
    }

    private void downloadBatch(BatchDownload batch, Uri folder) {
        submit("Preparing originals…", () -> saveBatch(batch, folder), result -> {
            for (int i = 0; i < result.saved; i++) selectedIds.remove(batch.ids[i]);
            if (selectedIds.isEmpty()) selecting = false;
            updateSelection();
            int total = batch.ids.length;
            if (result.error == null) {
                showStatus(total == 1 ? "Photo saved." : total + " photos saved.", false);
            } else {
                showStatus("Saved " + result.saved + " of " + total + ". " + result.error, true);
            }
            if (!loaded) resumeGallery();
        });
    }

    private BatchResult saveBatch(BatchDownload batch, Uri folder) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
        Connection active = readyConnection(batch.frame);
        int saved = 0;
        for (long id : batch.ids) {
            int number = saved + 1;
            activity.runOnUiThread(() -> {
                if (!activity.isDestroyed()) showStatus("Saving photo " + number + " of " + batch.ids.length + "…", false);
            });
            try {
                SaveFile original = fetchOriginal(active, id);
                try {
                    Uri document;
                    try {
                        document = DocumentsContract.createDocument(activity.getContentResolver(),
                                parent, original.type, original.name);
                    } catch (Exception error) {
                        throw new IOException("Could not create a file in the selected folder.", error);
                    }
                    if (document == null) throw new IOException("Could not create a file in the selected folder.");
                    saveOriginal(original.file, document);
                } finally {
                    original.file.delete();
                }
                saved++;
            } catch (Exception error) {
                disconnect();
                return new BatchResult(saved, error.getMessage() == null ? "Could not save the next photo." : error.getMessage());
            }
        }
        return new BatchResult(saved, null);
    }

    private SaveFile fetchOriginal(Connection active, long id) throws Exception {
        File staged = File.createTempFile("frame-save-", ".tmp", activity.getCacheDir());
        try {
            String type = active.fetchPhoto(id, false, staged.getAbsolutePath());
            String extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
            String name = "Stillframe-" + Long.toUnsignedString(id) + "." + (extension == null ? "bin" : extension);
            return new SaveFile(staged, type, name);
        } catch (Exception error) {
            staged.delete();
            throw error;
        }
    }

    private void saveOriginal(File staged, Uri destination) throws IOException {
        try (OutputStream output = activity.getContentResolver().openOutputStream(destination)) {
            if (output == null) throw new IOException("Could not open the save location.");
            Files.copy(staged.toPath(), output);
        } catch (IOException | RuntimeException error) {
            try { DocumentsContract.deleteDocument(activity.getContentResolver(), destination); }
            catch (Exception ignored) { }
            throw new IOException("Could not save the photo in that location.", error);
        }
    }

    private void loadNextPreview() {
        if (!started || !shown || isBusy() || sender.busy || loadingPreview || grid == null) return;
        int first = Math.max(0, grid.getFirstVisiblePosition());
        int last = Math.min(photos.size() - 1, grid.getLastVisiblePosition());
        for (int i = first; i <= last; i++) {
            Photo photo = photos.get(i);
            if (previews.get(photo.previewKey) == null && !unavailablePreviews.contains(photo.previewKey)) {
                loadingPreview = true;
                String target = frame;
                PhotoPreviewCache cache = diskPreviews;
                int generation = previewGeneration;
                Sender.RELAY_WORKER.execute(() -> {
                    Bitmap bitmap = null;
                    try { bitmap = readPreview(cache, target, photo, 360); }
                    catch (Exception ignored) { }
                    Bitmap result = bitmap;
                    activity.runOnUiThread(() -> {
                        loadingPreview = false;
                        if (activity.isDestroyed()) return;
                        if (generation != previewGeneration) {
                            loadNextPreview();
                            return;
                        }
                        if (result == null) unavailablePreviews.add(photo.previewKey);
                        else {
                            previews.put(photo.previewKey, result);
                            for (int child = 0; child < grid.getChildCount(); child++) {
                                PhotoCell cell = (PhotoCell) grid.getChildAt(child);
                                if (photo.previewKey.equals(cell.getTag())) {
                                    cell.showImage(result);
                                }
                            }
                        }
                        loadNextPreview();
                    });
                });
                return;
            }
        }
    }

    private Bitmap readPreview(PhotoPreviewCache cache, String target, Photo photo, int edge) throws Exception {
        return cache.load(photo.previewKey, edge,
                destination -> readyConnection(target).fetchPhoto(photo.id, true, destination.getAbsolutePath()));
    }

    private Connection connected(String target) throws Exception {
        if (!target.equals(connectionFrame)) disconnect();
        if (connection == null) {
            connection = Mobile.connect(config, target);
            connectionFrame = target;
        }
        return connection;
    }

    private Connection readyConnection(String target) throws Exception {
        if (connection == null || !target.equals(connectionFrame)) connected(target).listPhotos();
        return connection;
    }

    private void disconnect() {
        if (connection != null) {
            connection.close();
            connection = null;
        }
    }

    private <T> void submit(String working, Work<T> task, Consumer<T> success) {
        if (isBusy() || sender.busy) return;
        busy = true;
        updateControls();
        activity.onGalleryWorkChanged();
        showStatus(working, false);
        Sender.RELAY_WORKER.execute(() -> {
            try {
                T result = task.run();
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) {
                        if (result instanceof SaveFile staged) staged.file.delete();
                        return;
                    }
                    endWork();
                    success.accept(result);
                    loadNextPreview();
                });
            } catch (Exception | LinkageError error) {
                disconnect();
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    endWork();
                    showStatus(error instanceof LinkageError || error.getMessage() == null
                            ? "Could not complete the operation." : error.getMessage(), true);
                    loadNextPreview();
                });
            }
        });
    }

    private void endWork() {
        busy = false;
        loading = false;
        updateControls();
        activity.onGalleryWorkChanged();
    }

    private final class PhotoAdapter extends BaseAdapter {
        @Override public int getCount() { return photos.size(); }
        @Override public Photo getItem(int position) { return photos.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View reused, ViewGroup parent) {
            PhotoCell cell = reused == null ? new PhotoCell() : (PhotoCell) reused;
            int height = cellEdge > 0 ? cellEdge : ui.dp(104);
            if (cell.getLayoutParams() == null || cell.getLayoutParams().height != height) {
                cell.setLayoutParams(new AbsListView.LayoutParams(FULL, height));
            }
            Photo photo = getItem(position);
            cell.bind(photo, previews.get(photo.previewKey));
            return cell;
        }
    }

    private final class PhotoCell extends FrameLayout {
        private final ImageView image;
        private final TextView check;
        private final TextView hidden;

        PhotoCell() {
            super(activity);
            setBackground(ui.shape(ui.color(R.color.tonal), 8, 0));
            setClipToOutline(true);
            image = new ImageView(activity);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image, new FrameLayout.LayoutParams(FULL, FULL));

            hidden = ui.label("Hidden", 12, R.color.ink);
            hidden.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            hidden.setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1));
            hidden.setBackground(ui.shape(ui.color(R.color.surface), 6, 0));
            FrameLayout.LayoutParams labelSize = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START | Gravity.BOTTOM);
            labelSize.setMarginStart(ui.dp(5));
            labelSize.bottomMargin = ui.dp(5);
            addView(hidden, labelSize);

            check = ui.label("✓", 16, R.color.on_primary);
            check.setGravity(Gravity.CENTER);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            check.setBackground(ui.shape(ui.color(R.color.primary), 20, 0));
            FrameLayout.LayoutParams checkSize = new FrameLayout.LayoutParams(ui.dp(30), ui.dp(30), Gravity.TOP | Gravity.END);
            checkSize.setMarginEnd(ui.dp(5));
            checkSize.topMargin = ui.dp(5);
            addView(check, checkSize);
        }

        void bind(Photo photo, Bitmap bitmap) {
            setTag(photo.previewKey);
            boolean selected = selectedIds.contains(photo.id);
            setSelected(selected);
            check.setVisibility(selected ? View.VISIBLE : View.GONE);
            hidden.setVisibility(photo.visible ? View.GONE : View.VISIBLE);
            String action = !selecting ? "Open " : selected ? "Deselect " : "Select ";
            setContentDescription(action + photo.label() + (photo.visible ? "" : ", hidden from slideshow"));
            setForeground(selected ? ui.shape(0, 8, ui.color(R.color.primary)) : null);
            showImage(bitmap);
        }

        void showImage(Bitmap bitmap) {
            image.setScaleType(bitmap == null ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            if (bitmap == null) image.setImageDrawable(ui.icon(R.drawable.ic_photos, R.color.on_tonal));
            else image.setImageBitmap(bitmap);
        }
    }

    private static final class Photo {
        final long id;
        final long date;
        final boolean visible;
        final String previewKey;

        Photo(long id, long date, boolean visible) {
            this.id = id;
            this.date = date;
            this.visible = visible;
            previewKey = Long.toUnsignedString(id) + "-" + date;
        }

        String label() {
            return date > 0 ? "Photo from " + DateFormat.getDateInstance().format(new Date(date)) : "Frame photo";
        }
    }

    private static final class SaveFile {
        final File file;
        final String type;
        final String name;
        SaveFile(File file, String type, String name) { this.file = file; this.type = type; this.name = name; }
    }

    private static final class BatchDownload {
        final String frame;
        final long[] ids;
        BatchDownload(String frame, long[] ids) { this.frame = frame; this.ids = ids; }
    }

    private static final class BatchResult {
        final int saved;
        final String error;
        BatchResult(int saved, String error) { this.saved = saved; this.error = error; }
    }

    private interface Work<T> { T run() throws Exception; }
}
