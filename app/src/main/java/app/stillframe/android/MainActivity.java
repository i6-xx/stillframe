package app.stillframe.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.stillframe.android.StillframeUi.FULL;
import static app.stillframe.android.StillframeUi.WRAP;
import static app.stillframe.android.StillframeUi.Style;

public final class MainActivity extends Activity {
    private static final int PICK_PHOTOS = 41;
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private final LruCache<Uri, Bitmap> thumbnails = new LruCache<>(Sender.MAX_PHOTOS);
    private Sender sender;
    private StillframeUi ui;
    private FrameDialogs frames;
    private FrameGallery gallery;
    private LinearLayout root;
    private StillframeUi.Header header;
    private LinearLayout home;
    private LinearLayout composer;
    private LinearLayout homeFooter;
    private Button addPhotos;
    private Button sendButton;
    private TextView homeStatus;
    private ScrollView scroll;
    private View footer;
    private TextView liveStatus;
    private ProgressBar progress;
    private FrameLayout preview;
    private List<Button> photoChoices;
    private Button remove;
    private Uri selectedPhoto;
    private List<Uri> shownPhotos = List.of();
    private String shownDestination = "";
    private boolean shownBusy;
    private boolean composing;
    private int scrollPosition;
    private int thumbnailPosition;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new StillframeUi(this);
        sender = (Sender) getLastNonConfigurationInstance();
        if (sender == null) {
            sender = new Sender(this);
            sender.load();
            if (saved != null) {
                ArrayList<Uri> restored = saved.getParcelableArrayList("photos");
                if (restored != null) sender.photos.addAll(restored);
                sender.caption = saved.getString("caption", "");
            }
        }
        if (saved != null) {
            selectedPhoto = saved.getParcelable("selectedPhoto");
            scrollPosition = saved.getInt("draftScrollPosition");
            thumbnailPosition = saved.getInt("thumbnailPosition");
        }
        frames = new FrameDialogs(this, ui, sender);
        gallery = new FrameGallery(this, ui, sender, frames, saved);
        sender.onChange = this::onSenderChanged;
        ui.setupWindow(getWindow());
        createScreen();
        if (saved != null && saved.getBoolean("composing", !sender.photos.isEmpty()) && !sender.photos.isEmpty()) {
            setComposing(true);
        }
        onSenderChanged();
        frames.restoreState(saved);
        if (saved == null) receiveShare(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        gallery.onStart();
    }

    @Override
    protected void onStop() {
        gallery.onStop();
        super.onStop();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        gallery.onConfigurationChanged();
        int gutter = ui.gutter(660);
        homeFooter.setPadding(gutter, ui.dp(9), gutter, ui.dp(10));
        if (composing) renderComposer();
        updateControls();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return sender;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        out.putParcelableArrayList("photos", new ArrayList<>(sender.photos));
        out.putParcelable("selectedPhoto", selectedPhoto);
        out.putString("caption", sender.caption);
        out.putBoolean("composing", composing);
        out.putInt("draftScrollPosition", scroll == null ? scrollPosition : scroll.getScrollY());
        out.putInt("thumbnailPosition", thumbnailPosition);
        gallery.saveState(out);
        frames.saveState(out);
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onDestroy() {
        sender.onChange = null;
        previews.shutdownNow();
        frames.dismissPairing();
        gallery.onDestroy();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receiveShare(intent);
    }

    @Override
    public void onBackPressed() {
        if (sender.busy || (!composing && gallery.hasPendingAction())) {
            Toast.makeText(this, "Your frame is still working. Please wait a moment.", Toast.LENGTH_SHORT).show();
        } else if (composing) {
            closeComposer();
        } else if (!gallery.finishSelection()) {
            super.onBackPressed();
        }
    }

    private void onSenderChanged() {
        boolean updateDraft = shownBusy != sender.busy || !sender.photos.equals(shownPhotos)
                || !sender.destination.equals(shownDestination);
        if (shownBusy && !sender.busy && sender.photos.size() < shownPhotos.size()) {
            gallery.markForRefresh();
        }
        if (!sender.busy || !shownBusy) {
            shownPhotos = new ArrayList<>(sender.photos);
            if (composing && sender.photos.isEmpty()) closeComposer();
            else if (composing && updateDraft) renderComposer();
        }
        shownBusy = sender.busy;
        shownDestination = sender.destination;
        gallery.onSenderChanged();
        updateControls();
    }

    private void createScreen() {
        root = ui.column();
        root.setBackgroundColor(ui.color(R.color.background));
        header = ui.header(() -> {
            hideKeyboard();
            frames.choose();
        }, this::closeComposer);
        root.addView(header.view);

        home = ui.column();
        root.addView(home, new LinearLayout.LayoutParams(FULL, 0, 1));
        home.addView(gallery.createView(), new LinearLayout.LayoutParams(FULL, 0, 1));
        homeFooter = createActions(ui.gutter(660));
        homeStatus = statusLabel();
        ui.add(homeFooter, homeStatus, 0);
        addPhotos = ui.button("Add photos", Style.PRIMARY, () -> {
            if (sender.photos.isEmpty()) pickPhotos();
            else setComposing(true);
        });
        ui.add(homeFooter, addPhotos, 6);
        home.addView(homeFooter, new LinearLayout.LayoutParams(FULL, WRAP));

        composer = ui.column();
        composer.setVisibility(View.GONE);
        root.addView(composer, new LinearLayout.LayoutParams(FULL, 0, 1));
        ui.insets(root, keyboard -> {
            header.view.setVisibility(composing && keyboard ? View.GONE : View.VISIBLE);
            if (footer != null) footer.setVisibility(keyboard ? View.GONE : View.VISIBLE);
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    private void setComposing(boolean composing) {
        this.composing = composing;
        home.setVisibility(composing ? View.GONE : View.VISIBLE);
        composer.setVisibility(composing ? View.VISIBLE : View.GONE);
        gallery.setShown(!composing);
        if (composing) {
            renderComposer();
        } else {
            if (scroll != null) scrollPosition = scroll.getScrollY();
            if (sender.photos.isEmpty()) {
                scrollPosition = 0;
                thumbnailPosition = 0;
                selectedPhoto = null;
            }
            composer.removeAllViews();
            scroll = null;
            footer = null;
            liveStatus = null;
            progress = null;
            sendButton = null;
            header.view.setVisibility(View.VISIBLE);
        }
        updateControls();
    }

    private void closeComposer() {
        if (sender.busy) return;
        hideKeyboard();
        setComposing(false);
    }

    private void renderComposer() {
        if (scroll != null) scrollPosition = scroll.getScrollY();
        composer.removeAllViews();
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        composer.addView(scroll, new LinearLayout.LayoutParams(FULL, 0, 1));

        int gutter = ui.gutter(660);
        LinearLayout content = ui.column();
        content.setFocusableInTouchMode(true);
        content.setPadding(gutter, ui.dp(9), gutter, ui.dp(18));
        scroll.addView(content, new ScrollView.LayoutParams(FULL, WRAP));
        if (!sender.photos.contains(selectedPhoto)) selectedPhoto = sender.photos.get(0);
        showDraft(content);

        footer = buildFooter(gutter);
        composer.addView(footer, new LinearLayout.LayoutParams(FULL, WRAP));
        content.requestFocus();
        ScrollView currentScroll = scroll;
        int position = scrollPosition;
        currentScroll.post(() -> currentScroll.scrollTo(0, position));
        root.requestApplyInsets();
    }

    private void showDraft(LinearLayout content) {
        LinearLayout selection = new LinearLayout(this);
        selection.setGravity(Gravity.CENTER_VERTICAL);
        int count = sender.photos.size();
        TextView title = ui.heading(count == 1 ? "1 photo selected" : count + " photos selected", 20);
        selection.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        remove = ui.button("Remove", Style.PLAIN, () -> sender.removePhoto(selectedPhoto));
        remove.setEnabled(!sender.busy);
        selection.addView(remove);
        ui.add(content, selection, 0);

        preview = new FrameLayout(this);
        preview.setBackground(ui.shape(ui.color(R.color.surface), 20, ui.color(R.color.line)));
        preview.setClipToOutline(true);
        Configuration config = getResources().getConfiguration();
        int width = Math.min(660, config.screenWidthDp - 32);
        int height = Math.max(128, Math.min(width * 9 / 16, config.screenHeightDp * 2 / 5));
        LinearLayout.LayoutParams previewSize = new LinearLayout.LayoutParams(FULL, ui.dp(height));
        previewSize.topMargin = ui.dp(4);
        content.addView(preview, previewSize);

        addPhotoStrip(content);
        showPreview(selectedPhoto);

        Button add = ui.button("Add photos", Style.OUTLINE, this::pickPhotos);
        add.setEnabled(!sender.busy && count < Sender.MAX_PHOTOS);
        ui.add(content, add, 12);

        TextView captionLabel = ui.heading(count == 1 ? "Caption" : "Caption for all photos", 16);
        ui.add(content, captionLabel, 20);
        EditText caption = FrameDialogs.input(this, ui, "Optional", sender.caption, 200);
        caption.setSingleLine(true);
        captionLabel.setLabelFor(caption.getId());
        caption.setEnabled(!sender.busy);
        caption.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                sender.caption = s.toString();
            }
            @Override public void afterTextChanged(Editable editable) {}
        });
        ui.add(content, caption, 6);

        Switch fit = new Switch(this);
        fit.setText("Fit whole photo on frame");
        fit.setTextColor(ui.color(R.color.ink));
        fit.setTextSize(16);
        fit.setMinHeight(ui.dp(48));
        fit.setSwitchPadding(ui.dp(12));
        fit.setChecked(sender.fit);
        fit.setEnabled(!sender.busy);
        fit.setOnCheckedChangeListener((button, checked) -> sender.setFit(checked));
        ui.add(content, fit, 8);
    }

    private void addPhotoStrip(LinearLayout content) {
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setClipToPadding(false);
        LinearLayout tiles = new LinearLayout(this);
        photoChoices = new ArrayList<>();
        for (int index = 0; index < sender.photos.size(); index++) {
            Uri photo = sender.photos.get(index);
            FrameLayout tile = new FrameLayout(this);
            LinearLayout.LayoutParams tileSize = new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64));
            tileSize.setMarginEnd(ui.dp(8));
            tiles.addView(tile, tileSize);
            ImageView thumb = photoView(photo, true, null);
            FrameLayout.LayoutParams imageSize = new FrameLayout.LayoutParams(FULL, FULL);
            imageSize.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
            tile.addView(thumb, imageSize);
            Button choice = ui.button("", Style.PLAIN, () -> showPreview(photo));
            choice.setContentDescription("Preview photo " + (index + 1) + " of " + sender.photos.size());
            choice.setEnabled(!sender.busy);
            tile.addView(choice, new FrameLayout.LayoutParams(FULL, FULL));
            photoChoices.add(choice);
        }
        strip.addView(tiles, new HorizontalScrollView.LayoutParams(WRAP, WRAP));
        ui.add(content, strip, 8);
        int position = thumbnailPosition;
        strip.post(() -> strip.scrollTo(position, 0));
        strip.setOnScrollChangeListener((view, x, y, oldX, oldY) -> thumbnailPosition = x);
    }

    private void showPreview(Uri photo) {
        selectedPhoto = photo;
        int index = sender.photos.indexOf(photo);
        preview.removeAllViews();
        preview.addView(photoView(photo, false, "Preview of photo " + (index + 1)), new FrameLayout.LayoutParams(FULL, FULL));
        remove.setContentDescription("Remove photo " + (index + 1));
        for (int i = 0; i < photoChoices.size(); i++) {
            Button choice = photoChoices.get(i);
            choice.setSelected(i == index);
            choice.setBackground(ui.interactive(Style.PLAIN, 10));
            choice.setForeground(i == index ? ui.shape(0, 10, ui.color(R.color.primary)) : null);
        }
    }

    private ImageView photoView(Uri uri, boolean small, String description) {
        ImageView image = new ImageView(this);
        image.setBackground(ui.shape(ui.color(R.color.tonal), small ? 8 : 20, 0));
        image.setClipToOutline(true);
        image.setContentDescription(description);
        image.setImportantForAccessibility(description == null ? View.IMPORTANT_FOR_ACCESSIBILITY_NO
                : View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Bitmap cached = thumbnails.get(uri);
        if (cached == null) {
            image.setScaleType(ImageView.ScaleType.CENTER);
            image.setImageDrawable(ui.icon(R.drawable.ic_photos, R.color.on_tonal));
        } else {
            setPhotoBitmap(image, cached, small);
        }
        if (small && cached != null) return image;
        previews.execute(() -> {
            try {
                Bitmap bitmap = PhotoFiles.decode(getContentResolver(), uri, small ? 168 : 1200);
                if (small) thumbnails.put(uri, bitmap);
                runOnUiThread(() -> {
                    if (!isDestroyed()) setPhotoBitmap(image, bitmap, small);
                });
            } catch (IOException | RuntimeException ignored) {
                // Sending reports an unreadable photo with instructions to select it again.
            }
        });
        return image;
    }

    private void setPhotoBitmap(ImageView view, Bitmap bitmap, boolean small) {
        view.setScaleType(small ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        view.setImageBitmap(bitmap);
        if (!small) view.setBackgroundColor(ui.color(R.color.surface));
    }

    private LinearLayout createActions(int gutter) {
        LinearLayout actions = ui.column();
        actions.setBackgroundColor(ui.color(R.color.surface));
        actions.setPadding(gutter, ui.dp(9), gutter, ui.dp(10));
        return actions;
    }

    private TextView statusLabel() {
        TextView label = ui.label("", 14, R.color.ink);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return label;
    }

    private View buildFooter(int gutter) {
        LinearLayout actions = createActions(gutter);
        liveStatus = statusLabel();
        ui.add(actions, liveStatus, 0);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        actions.addView(progress, new LinearLayout.LayoutParams(FULL, ui.dp(4)));

        int count = sender.photos.size();
        boolean paired = !sender.destination.isEmpty();
        String label = paired ? (count == 1 ? "Send photo" : "Send " + count + " photos") : "Pair a frame";
        sendButton = ui.button(label, Style.PRIMARY, () -> {
            hideKeyboard();
            if (paired) sender.send();
            else frames.pair();
        });
        ui.add(actions, sendButton, 6);
        return actions;
    }

    void onGalleryWorkChanged() {
        updateControls();
    }

    private void updateControls() {
        boolean galleryBusy = gallery.isBusy();
        header.update(sender.destination, composing, sender.busy, galleryBusy);
        homeFooter.setVisibility(gallery.isSelecting() ? View.GONE : View.VISIBLE);
        int count = sender.photos.size();
        addPhotos.setText(count == 0 ? "Add photos" : count == 1 ? "Review 1 photo" : "Review " + count + " photos");
        addPhotos.setEnabled(!sender.busy);
        showStatus(homeStatus, sender.status, sender.failed);
        if (composing && sendButton != null) {
            boolean galleryAction = gallery.hasPendingAction();
            sendButton.setEnabled(!sender.busy && !galleryAction);
            boolean waiting = galleryAction && !sender.busy && sender.status.isEmpty();
            showStatus(liveStatus, waiting ? "Waiting for the frame…" : sender.status, sender.failed);
            progress.setVisibility(sender.busy || waiting ? View.VISIBLE : View.GONE);
            WindowInsets insets = root.getRootWindowInsets();
            boolean keyboard = Build.VERSION.SDK_INT >= 30 && insets != null
                    && insets.isVisible(WindowInsets.Type.ime());
            footer.setVisibility(keyboard ? View.GONE : View.VISIBLE);
        }
    }

    private void showStatus(TextView label, String status, boolean failed) {
        label.setText(status);
        label.setTextColor(ui.color(failed ? R.color.error : R.color.ink));
        label.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        View focus = getCurrentFocus();
        if (focus instanceof EditText) focus.clearFocus();
    }

    private void pickPhotos() {
        if (Build.VERSION.SDK_INT >= 33) {
            Intent picker = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");
            int remaining = Sender.MAX_PHOTOS - sender.photos.size();
            if (remaining > 1) picker.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, remaining);
            try {
                startActivityForResult(picker, PICK_PHOTOS);
                return;
            } catch (ActivityNotFoundException ignored) {
                // Devices without the system photo picker can use the file picker.
            }
        }
        Intent documents = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(documents, PICK_PHOTOS);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_PHOTOS) {
            if (result == RESULT_OK && data != null) {
                ArrayList<Uri> photos = clipUris(data);
                if (data.getData() != null) photos.add(data.getData());
                queuePhotos(photos);
            }
        } else if (!frames.onActivityResult(request, result, data)) {
            gallery.onActivityResult(request, result, data);
        }
    }

    @SuppressWarnings("deprecation")
    private void receiveShare(Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        if (Intent.ACTION_SEND.equals(action) && "text/plain".equals(Intent.normalizeMimeType(intent.getType()))) {
            receiveInvitation(intent);
            return;
        }
        if (sender.busy) {
            Toast.makeText(this, "Wait for the current transfer, then share those photos again.", Toast.LENGTH_LONG).show();
            return;
        }
        ArrayList<Uri> photos = clipUris(intent);
        if (Intent.ACTION_SEND.equals(action)) {
            Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri uri) photos.add(uri);
        } else {
            ArrayList<?> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) {
                for (Object stream : streams) if (stream instanceof Uri uri) photos.add(uri);
            }
        }
        queuePhotos(photos);
    }

    private void receiveInvitation(Intent intent) {
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        ClipData clip = intent.getClipData();
        if (text == null && clip != null && clip.getItemCount() == 1) {
            text = clip.getItemAt(0).getText();
        }
        String code = FrameoInvite.readFriendCode(text);
        if (code == null) {
            Toast.makeText(this, R.string.import_frameo_invalid, Toast.LENGTH_LONG).show();
        } else if (sender.busy || gallery.hasPendingAction()) {
            Toast.makeText(this, R.string.import_frameo_busy, Toast.LENGTH_LONG).show();
        } else {
            frames.acceptCode(code);
        }
    }

    private void queuePhotos(List<Uri> photos) {
        sender.addPhotos(photos);
        if (!composing && !sender.photos.isEmpty()) setComposing(true);
    }

    private ArrayList<Uri> clipUris(Intent intent) {
        ArrayList<Uri> photos = new ArrayList<>();
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int index = 0; index < clip.getItemCount(); index++) photos.add(clip.getItemAt(index).getUri());
        }
        return photos;
    }
}
