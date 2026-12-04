package app.stillframe.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

final class StillframeUi {
    static final int FULL = LinearLayout.LayoutParams.MATCH_PARENT;
    static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;

    enum Style {
        PRIMARY(R.color.primary, R.color.on_primary, false),
        TONAL(R.color.tonal, R.color.on_tonal, false),
        OUTLINE(R.color.surface, R.color.ink, true),
        PLAIN(0, R.color.ink, false);

        final int fill;
        final int text;
        final boolean outline;

        Style(int fill, int text, boolean outline) {
            this.fill = fill;
            this.text = text;
            this.outline = outline;
        }
    }

    private final Context context;

    StillframeUi(Context context) {
        this.context = context;
    }

    Header header(Runnable pickFrame, Runnable closeComposer) {
        LinearLayout header = column();
        header.setBackgroundColor(color(R.color.surface));
        header.setPadding(dp(16), dp(4), dp(16), dp(8));

        LinearLayout brand = new LinearLayout(context);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = iconButton(R.drawable.ic_back, "Back to frame photos", closeComposer);
        brand.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        back.setVisibility(View.GONE);
        TextView wordmark = heading(context.getString(R.string.app_name), 24);
        brand.addView(wordmark, new LinearLayout.LayoutParams(0, WRAP, 1));

        Button frame = button("", Style.OUTLINE, pickFrame);
        frame.setSingleLine(true);
        frame.setEllipsize(TextUtils.TruncateAt.END);
        frame.setCompoundDrawablePadding(dp(4));
        frame.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                icon(R.drawable.ic_chevron, R.color.muted), null);
        LinearLayout.LayoutParams frameSize = new LinearLayout.LayoutParams(WRAP, WRAP);
        frameSize.setMarginStart(dp(12));
        brand.addView(frame, frameSize);

        header.addView(brand, spaced(0));
        return new Header(header, frame, wordmark, back);
    }

    final class Header {
        final LinearLayout view;
        private final Button frame;
        private final TextView title;
        private final ImageButton back;

        Header(LinearLayout view, Button frame, TextView title, ImageButton back) {
            this.view = view;
            this.frame = frame;
            this.title = title;
            this.back = back;
        }

        void update(String destination, boolean composing, boolean senderBusy, boolean galleryBusy) {
            title.setText(composing ? R.string.send_photos : R.string.app_name);
            back.setVisibility(composing ? View.VISIBLE : View.GONE);
            back.setEnabled(!senderBusy);
            frame.setText(destination.isEmpty() ? "Choose frame" : destination);
            frame.setContentDescription(destination.isEmpty() ? "Choose frame" : "Current frame: " + destination);
            int width = context.getResources().getConfiguration().screenWidthDp;
            frame.setMaxWidth(dp(Math.min(230, Math.max(88, width / 2 - 25))));
            frame.setEnabled(!senderBusy && !galleryBusy);
        }
    }

    void setupWindow(Window window) {
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        } else {
            boolean dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            int layout = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            window.getDecorView().setSystemUiVisibility(layout | (dark ? 0 : light));
        }
    }

    void insets(View root, Consumer<Boolean> keyboardVisibility) {
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard));
                keyboardVisibility.accept(insets.isVisible(WindowInsets.Type.ime()));
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    int gutter(int contentWidth) {
        int width = context.getResources().getConfiguration().screenWidthDp;
        return dp(Math.max(16, (width - contentWidth) / 2));
    }

    Button button(String text, Style style, Runnable action) {
        Button button = new Button(context);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setPadding(dp(13), dp(7), dp(13), dp(7));
        button.setStateListAnimator(null);
        button.setTextColor(enabledColors(color(style.text)));
        button.setBackground(interactive(style, 12));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    ImageButton iconButton(int resource, String description, Runnable action) {
        ImageButton button = new ImageButton(context);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setImageResource(resource);
        button.setImageTintList(enabledColors(color(R.color.ink)));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setBackground(interactive(Style.PLAIN, 12));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    Drawable icon(int resource, int tint) {
        Drawable drawable = context.getDrawable(resource).mutate();
        drawable.setTint(color(tint));
        return drawable;
    }

    Drawable interactive(Style style, int radius) {
        int fill = style.fill == 0 ? 0 : color(style.fill);
        int border = style.outline ? color(R.color.line) : 0;
        int focus = color(style.text);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(withAlpha(fill, 0.42f), radius, border));
        states.addState(new int[]{android.R.attr.state_focused}, shape(fill, radius, focus, 2));
        states.addState(new int[0], shape(fill, radius, border));
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(focus, 0.15f)), states,
                shape(0xffffffff, radius, 0));
    }

    Drawable fieldBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},
                shape(color(R.color.surface), 12, color(R.color.primary), 2));
        states.addState(new int[0], shape(color(R.color.surface), 12, color(R.color.line)));
        return states;
    }

    GradientDrawable shape(int fill, int radius, int border) {
        return shape(fill, radius, border, 1);
    }

    private GradientDrawable shape(int fill, int radius, int border, int strokeWidth) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(strokeWidth), border);
        return shape;
    }

    private ColorStateList enabledColors(int color) {
        return new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                new int[]{withAlpha(color(R.color.ink), 0.48f), color});
    }

    private int withAlpha(int color, float opacity) {
        return (color & 0x00ffffff) | (Math.round((color >>> 24) * opacity) << 24);
    }

    TextView label(String value, int size, int textColor) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color(textColor));
        return label;
    }

    TextView heading(String value, int size) {
        TextView title = label(value, size, R.color.ink);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        return title;
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    void add(LinearLayout parent, View view, int margin) {
        parent.addView(view, spaced(margin));
    }

    LinearLayout.LayoutParams spaced(int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FULL, WRAP);
        params.topMargin = dp(margin);
        return params;
    }

    int color(int resource) {
        return context.getColor(resource);
    }

    int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }
}
