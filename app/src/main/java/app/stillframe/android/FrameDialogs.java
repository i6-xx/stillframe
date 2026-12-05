package app.stillframe.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class FrameDialogs {
    private static final int SCAN_FRAME = 43;
    private final Activity activity;
    private final StillframeUi ui;
    private final Sender sender;
    private AlertDialog pairing;
    private AlertDialog importing;
    private EditText friendCode;
    private EditText frameName;
    private EditText authorName;
    private EditText invitation;

    FrameDialogs(Activity activity, StillframeUi ui, Sender sender) {
        this.activity = activity;
        this.ui = ui;
        this.sender = sender;
    }

    void choose() {
        if (sender.frames.isEmpty()) {
            pair();
            return;
        }
        String[] choices = sender.frames.toArray(new String[0]);
        String selected = sender.destination;
        new AlertDialog.Builder(activity).setTitle("Choose frame")
                .setSingleChoiceItems(choices, sender.frames.indexOf(selected), (dialog, which) -> {
                    dialog.dismiss();
                    if (!selected.equals(choices[which])) sender.select(choices[which]);
                })
                .setPositiveButton("Pair a frame", (dialog, which) -> pair())
                .setNeutralButton("Frame settings", (dialog, which) -> editNames(selected))
                .setNegativeButton("Close", null).show();
    }

    private void confirmForget(String name) {
        new AlertDialog.Builder(activity).setTitle("Forget " + name + "?")
                .setMessage("You’ll need a new friend code to pair it here again.")
                .setPositiveButton("Forget frame", (dialog, which) -> sender.forget(name))
                .setNegativeButton("Cancel", null).show();
    }

    void pair() {
        showPairing("", "", sender.senderName());
    }

    private void editNames(String current) {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = ui.column();
        form.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(12));
        scroll.addView(form);
        EditText name = field(form, "Frame name", current,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 120);
        EditText author = field(form, "Your sender name", sender.senderName(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 60);
        ui.add(form, ui.label("This sender name is used for all your paired frames.", 14, R.color.muted), 8);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Frame settings")
                .setView(scroll)
                .setNeutralButton("Forget frame", (ignored, which) -> confirmForget(current))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null)
                .create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String updated = name.getText().toString().trim();
            if (!current.equals(updated) && sender.frames.contains(updated)) {
                name.setError("This frame name is already in use.");
                return;
            }
            dialog.dismiss();
            sender.updateNames(current, updated, author.getText().toString().trim());
        }));
        dialog.show();
    }

    void restoreState(Bundle saved) {
        if (saved == null) return;
        Bundle draft = saved.getBundle("pairingDraft");
        if (draft != null) {
            showPairing(draft.getString("code"), draft.getString("frameName"), draft.getString("authorName"));
            if (draft.containsKey("invitation")) showImport(draft.getString("invitation"));
        }
    }

    void saveState(Bundle out) {
        if (pairing == null || !pairing.isShowing()) return;
        Bundle draft = new Bundle();
        draft.putString("code", friendCode.getText().toString());
        draft.putString("frameName", frameName.getText().toString());
        draft.putString("authorName", authorName.getText().toString());
        if (importing != null && importing.isShowing()) {
            draft.putString("invitation", invitation.getText().toString());
        }
        out.putBundle("pairingDraft", draft);
    }

    void dismissPairing() {
        if (importing != null) importing.dismiss();
        if (pairing != null) pairing.dismiss();
    }

    boolean onActivityResult(int request, int result, Intent data) {
        if (request != SCAN_FRAME) return false;
        if (result == Activity.RESULT_OK && data != null && pairing != null) {
            String code = data.getStringExtra(FrameQrScannerActivity.FRIEND_CODE);
            if (FrameoQr.isFriendCode(code)) {
                acceptCode(code);
            }
        }
        return true;
    }

    void acceptCode(String code) {
        if (importing != null) importing.dismiss();
        if (pairing == null) {
            showPairing(code, "", sender.senderName());
        } else {
            friendCode.setError(null);
            friendCode.setText(code);
            frameName.requestFocus();
        }
    }

    private void showImport(String draft) {
        if (importing != null) return;
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = ui.column();
        form.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(12));
        scroll.addView(form);
        ui.add(form, ui.label(activity.getString(R.string.import_frameo_instructions), 16, R.color.muted), 0);
        invitation = input(activity, ui, activity.getString(R.string.import_frameo_hint), draft, FrameoInvite.MAX_LENGTH);
        invitation.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        invitation.setMaxLines(5);
        ui.add(form, invitation, 12);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.import_frameo)
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton(R.string.use_invitation, null).create();
        importing = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (importing == dialog) importing = null;
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String code = FrameoInvite.readFriendCode(invitation.getText());
            if (code == null) invitation.setError(activity.getString(R.string.import_frameo_invalid));
            else acceptCode(code);
        }));
        dialog.show();
    }

    private void showPairing(String initialCode, String initialFrame, String initialAuthor) {
        if (pairing != null || sender.busy) return;
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = ui.column();
        form.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(12));
        scroll.addView(form);
        ui.add(form, ui.label("On the frame, tap Add friend to show its QR code and friend code.",
                16, R.color.muted), 0);
        ui.add(form, ui.button(activity.getString(R.string.scan_frame_qr),
                StillframeUi.Style.TONAL, () -> activity.startActivityForResult(
                new Intent(activity, FrameQrScannerActivity.class), SCAN_FRAME)), 12);
        ui.add(form, ui.button(activity.getString(R.string.import_frameo),
                StillframeUi.Style.OUTLINE, () -> showImport("")), 6);

        friendCode = field(form, "Friend code", initialCode, InputType.TYPE_CLASS_PHONE, 40);
        frameName = field(form, "Frame name (optional)", initialFrame,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 120);
        frameName.setHint("Use the name on the frame");
        authorName = field(form, "Your sender name (optional)", initialAuthor,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 60);
        authorName.setHint("Use the default sender name");
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Pair a Frameo frame")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Pair frame", null).create();
        pairing = dialog;
        dialog.setOnDismissListener(ignored -> pairing = null);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String digits = friendCode.getText().toString().replaceAll("[\\s-]", "");
            String frame = frameName.getText().toString().trim();
            String author = authorName.getText().toString().trim();
            if (!FrameoQr.isFriendCode(digits)) {
                friendCode.setError("Enter the digits shown on your frame.");
            } else if (sender.frames.contains(frame)) {
                frameName.setError("This frame name is already in use.");
            } else {
                dialog.dismiss();
                sender.pair(digits, frame, author);
            }
        }));
        dialog.show();
    }

    private EditText field(LinearLayout form, String label, String initial, int type, int max) {
        TextView title = ui.label(label, 16, R.color.ink);
        ui.add(form, title, 12);
        EditText edit = input(activity, ui, "", initial, max);
        edit.setInputType(type);
        edit.setSingleLine(true);
        title.setLabelFor(edit.getId());
        ui.add(form, edit, 4);
        return edit;
    }

    static EditText input(Activity activity, StillframeUi ui, String hint, String initial, int maximum) {
        EditText input = new EditText(activity);
        input.setId(View.generateViewId());
        input.setTextSize(16);
        input.setTextColor(ui.color(R.color.ink));
        input.setHintTextColor(ui.color(R.color.muted));
        input.setHint(hint);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maximum)});
        input.setText(initial);
        input.setPadding(ui.dp(14), ui.dp(9), ui.dp(14), ui.dp(9));
        input.setMinHeight(ui.dp(48));
        input.setBackground(ui.fieldBackground());
        return input;
    }
}
