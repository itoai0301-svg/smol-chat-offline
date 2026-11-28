package dev.smolchat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BG = 0xfff5f6ef, INK = 0xff18291f, MUTED = 0xff4c6559, GREEN = 0xff195a48;
    private static final int PICK = 1;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private final ArrayDeque<String> history = new ArrayDeque<>();
    private EditText composer;
    private TextView status, attached;
    private Button send, attach, clear, remove, phone;
    private ProgressBar progress;
    private LinearLayout messages, attachmentRow;
    private ScrollView scroll;
    private String fileName, fileText;
    private boolean busy;
    private Attachments.Photo photo;
    private Intent pendingShare;
    private PhoneTools phoneTools;

    private static native void nativeLoad(byte[] path) throws IOException;
    private static native byte[] nativeChat(byte[] prompt) throws IOException;
    private static native byte[] nativeToolFlow(byte[] prompt, boolean route) throws IOException;
    private static native void nativeLoadVision(byte[] model, byte[] projector) throws IOException;
    private static native byte[] nativeImage(byte[] prompt, byte[] image) throws IOException;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        phoneTools = new PhoneTools(this);
        phoneTools.restore(state);
        getWindow().setStatusBarColor(GREEN);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        LinearLayout root = column();
        root.setBackgroundColor(BG);
        setContentView(root);
        LinearLayout header = row();
        header.setPadding(dp(20), dp(12), dp(16), dp(12));
        header.setBackgroundColor(GREEN);
        LinearLayout title = column();
        TextView name = label("Smol Chat Offline", 24, Color.WHITE);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.addView(name);
        title.addView(label("On-device · Tool-calling test", 13, 0xffd8eee3));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        clear = button("New chat", 0xffd8eee3, GREEN);
        clear.setOnClickListener(v -> resetChat());
        header.addView(clear);
        root.addView(header);

        LinearLayout modelBar = column();
        modelBar.setPadding(dp(18), dp(10), dp(18), dp(6));
        status = label("", 14, MUTED);
        modelBar.addView(status);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(GREEN));
        progress.setVisibility(View.GONE);
        modelBar.addView(progress, new LinearLayout.LayoutParams(-1, dp(8)));
        root.addView(modelBar);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        messages = column();
        messages.setPadding(dp(16), dp(8), dp(16), dp(8));
        scroll.addView(messages);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = column();
        bottom.setPadding(dp(12), dp(6), dp(12), dp(10));
        attachmentRow = row();
        attached = label("", 14, GREEN);
        attached.setMaxLines(2);
        attached.setOnClickListener(v -> previewAttachment());
        attachmentRow.addView(attached, new LinearLayout.LayoutParams(0, -2, 1));
        remove = button("Remove", 0xffdbe8dd, GREEN);
        remove.setOnClickListener(v -> setAttachment(null, null));
        attachmentRow.addView(remove);
        attachmentRow.setVisibility(View.GONE);
        bottom.addView(attachmentRow);
        composer = new EditText(this);
        composer.setTextColor(INK);
        composer.setHintTextColor(MUTED);
        composer.setTextSize(16);
        composer.setHint("Message Smol Chat");
        composer.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(1000) });
        composer.setMaxLines(4);
        composer.setPadding(dp(14), dp(10), dp(14), dp(10));
        composer.setBackground(shape(Color.WHITE, 16));
        bottom.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = row();
        actions.setPadding(0, dp(6), 0, 0);
        attach = button("Attach", 0xffdbe8dd, GREEN);
        attach.setOnClickListener(v -> pickFile());
        actions.addView(attach);
        phone = button("Phone tools", 0xffdbe8dd, GREEN);
        phone.setOnClickListener(v -> phoneTools.menu());
        LinearLayout.LayoutParams phoneParams = new LinearLayout.LayoutParams(-2, -2);
        phoneParams.leftMargin = dp(6);
        actions.addView(phone, phoneParams);
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        send = button("Send", GREEN, Color.WHITE);
        send.setOnClickListener(v -> send());
        actions.addView(send);
        bottom.addView(actions);
        root.addView(bottom);
        resetChat();

        restoreStatus();
        setBusy(false);
        if (state == null) handleShare(getIntent());
    }

    private File prepareModel(ModelFiles.Spec spec, String message) throws IOException {
        File model = spec.installed(this);
        if (model.length() == spec.size) return model;
        runOnUiThread(() -> {
            status.setText(message);
            progress.setProgress(0);
            progress.setVisibility(View.VISIBLE);
        });
        return ModelFiles.prepare(this, spec, completed -> runOnUiThread(() -> progress.setProgress(completed)));
    }

    private void restoreStatus() {
        status.setText("Ready · On-device");
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShare(intent);
    }

    private void handleShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        if (busy) {
            pendingShare = intent;
            return;
        }
        Uri uri;
        try {
            uri = android.os.Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                : intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } catch (RuntimeException error) {
            status.setText("This app did not share a readable attachment.");
            return;
        }
        if (uri != null && "content".equals(uri.getScheme())) {
            readAttachment(uri, null);
        } else if (uri == null) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                setAttachment("Shared text", text.subSequence(0, Math.min(3200, text.length())).toString());
                status.setText("Shared text attached. Tap Send to summarize.");
            }
        }
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/*"});
        startActivityForResult(intent, PICK);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (phoneTools.activityResult(request, result, data)) return;
        if (request == PICK && result == RESULT_OK && data != null && data.getData() != null) {
            readAttachment(data.getData(), null);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        phoneTools.permissionResult(request);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        phoneTools.save(state);
    }

    @Override protected void onDestroy() {
        phoneTools.close();
        super.onDestroy();
    }

    void readCapture(File file) {
        readAttachment(Uri.fromFile(file), file);
    }

    private void readAttachment(Uri uri, File capture) {
        beginTool("Reading attachment…");
        WORK.execute(() -> {
            try {
                String name = capture == null ? displayName(uri) : "Screen capture.png";
                String mime = capture == null ? getContentResolver().getType(uri) : "image/png";
                Attachments reader = new Attachments(this);
                if (Attachments.isImage(name, mime)) {
                    Attachments.Photo image = reader.readPhoto(uri);
                    runOnUiThread(() -> {
                        setAttachment(name, image.text);
                        photo = image;
                        String message = image.warning != null ? image.warning : image.text.isEmpty()
                            ? "No readable English text found." : "English text detected. Tap the attachment to see it.";
                        status.setText(message + " Ask about the photo or tap Send.");
                        setBusy(false);
                    });
                } else {
                    String text = reader.read(uri, name, mime);
                    runOnUiThread(() -> {
                        setAttachment(name, text);
                        status.setText("Document ready. Tap the attachment to see extracted text.");
                        setBusy(false);
                    });
                }
            } catch (Exception | LinkageError error) {
                runOnUiThread(() -> toolAnswer("Attachment failed", detail(error)));
            } finally {
                if (capture != null) capture.delete();
            }
        });
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        }
        return "Attachment";
    }

    private void send() {
        if (busy) return;
        String question = composer.getText().toString().trim();
        if (photo != null) {
            answerPhoto(question);
            return;
        }
        if (fileText == null && question.isEmpty()) return;
        if (question.isEmpty()) question = "Summarize this attachment.";
        sendText(question);
    }

    private void answerPhoto(String question) {
        String normalized = question.toLowerCase(java.util.Locale.ROOT);
        boolean read = (question.isEmpty() && !photo.text.isEmpty()) ||
            normalized.matches(".*\\b(ocr|transcribe|extract text|read the text|read this image|read this photo|what does it say|what does the image say|what does this say|what is written|show the text)\\b.*");
        if (read) {
            composer.setText("");
            bubble("You", question.isEmpty() ? "Read the text in this image" : question, true);
            bubble("Image text", photo.text.isEmpty()
                ? (photo.warning == null ? "No readable English text found." : photo.warning) : photo.text, false);
            return;
        }
        generatePhoto(question.isEmpty() ? "Describe this image briefly." : question);
    }

    private void generatePhoto(String question) {
        Attachments.Photo image = photo;
        String name = fileName;
        composer.setText("");
        hideKeyboard();
        bubble("You", question + "\nAttached · " + name, true);
        beginTool("Analyzing the image on this device…");
        WORK.execute(() -> {
            try {
                File model = prepareModel(ModelFiles.VISION, "Preparing bundled photo model (1 of 2)…");
                File encoder = prepareModel(ModelFiles.PROJECTOR, "Preparing bundled image encoder (2 of 2)…");
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    status.setText("Analyzing the image on this device…");
                });
                System.loadLibrary("smolchat");
                nativeLoadVision(bytes(model.getAbsolutePath()), bytes(encoder.getAbsolutePath()));
                String prompt = clean(question).replace("<__media__>", "image").replace("<end_of_utterance>", " ");
                if (!image.text.isEmpty()) {
                    prompt += "\nRecognized text, if relevant:\n" + clean(image.text.substring(0, Math.min(1200, image.text.length())))
                        .replace("<__media__>", "image").replace("<end_of_utterance>", " ");
                }
                String answer = new String(nativeImage(bytes(prompt), image.jpeg), StandardCharsets.UTF_8).trim();
                if (answer.isEmpty()) throw new IOException("No answer was generated. Try a more specific image question.");
                runOnUiThread(() -> toolAnswer("SmolVLM", answer));
            } catch (Exception | LinkageError error) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    composer.setText(question);
                    toolAnswer("Photo analysis failed", detail(error));
                });
            }
        });
    }

    private static String routePrompt(String question) {
        StringBuilder prompt = new StringBuilder(turn("system",
            "Return one tool name for questions about this device. For general knowledge, return none.\n"
            + "Battery level or charger: battery\n"
            + "Available disk space or file size: storage\n"
            + "Internet connection or web access: network\n"
            + "A question unrelated to device readings: none"));
        prompt.append(turn("user", "Explain how photosynthesis works.")).append(turn("assistant", "none"));
        prompt.append(turn("user", "What is the capital of Canada?")).append(turn("assistant", "none"));
        prompt.append(turn("user", "Is my tablet connected to the internet?")).append(turn("assistant", "network"));
        prompt.append(turn("user", "How much battery is left?")).append(turn("assistant", "battery"));
        prompt.append(turn("user", "Will this new app fit on my phone?")).append(turn("assistant", "storage"));
        return prompt.append(turn("user", clean(question))).append("<|im_start|>assistant\n").toString();
    }

    private static String toolReplyPrompt(String question, String tool, String reading) {
        return turn("system", "You are Smol Chat, an Android assistant.\n"
            + "For general questions, answer from your own knowledge.\n"
            + "For questions about this phone, use only the live Android tool result. Read it before you answer. Do not guess or contradict it.\n"
            + "If network status says \"No active network\", the phone is offline and cannot browse the web. "
            + "If asked for battery level and charging status, state both.\n"
            + "Answer the question in one short sentence. Preserve relevant numbers and units.")
            + turn("user", "Android tool result for " + tool + ":\n" + clean(reading)
                + "\n\nUser question: " + clean(question)) + "<|im_start|>assistant\n";
    }

    private String answerText(String question, String generalPrompt, boolean route) throws IOException {
        if (!route) return decode(nativeChat(bytes(generalPrompt)));
        String tool = decode(nativeToolFlow(bytes(routePrompt(question)), true));
        if ("none".equals(tool)) {
            runOnUiThread(() -> {
                bubble("Model chose no tool", "Answering from general knowledge.", false);
                status.setText("Generating on this device…");
            });
            return decode(nativeChat(bytes(generalPrompt)));
        }
        String reading = phoneTools.readModelTool(tool);
        runOnUiThread(() -> {
            bubble("Android reading · " + tool, reading, false);
            status.setText("SmolLM2 is interpreting the reading…");
        });
        return decode(nativeToolFlow(bytes(toolReplyPrompt(question, tool, reading)), false));
    }

    private static String decode(byte[] value) {
        return new String(value, StandardCharsets.UTF_8).trim();
    }

    private void sendText(String question) {
        boolean route = fileText == null;
        String displayed = question + (fileName == null ? "" : "\nAttached · " + fileName);
        String promptText = clean(question);
        if (fileText != null) promptText += "\n\nAttachment text:\n" + clean(fileText);
        String turn = turn("user", promptText);
        StringBuilder prompt = new StringBuilder(turn("system", "Answer clearly and briefly. Use your general knowledge and any attached text. If a live Android reading is needed but unavailable, say so."));
        for (String previous : history) prompt.append(previous);
        prompt.append(turn).append("<|im_start|>assistant\n");
        composer.setText("");
        hideKeyboard();
        bubble("You", displayed, true);
        setBusy(true);
        status.setText(route ? "SmolLM2 is choosing a tool…" : "Generating on this device…");
        WORK.execute(() -> {
            try {
                File model = prepareModel(ModelFiles.CHAT, "Preparing bundled chat model…");
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    status.setText(route ? "SmolLM2 is choosing a tool…" : "Generating on this device…");
                });
                System.loadLibrary("smolchat");
                nativeLoad(bytes(model.getAbsolutePath()));
                String reply = answerText(question, prompt.toString(), route);
                if (reply.isEmpty()) throw new IOException("The model returned an empty reply. Try rephrasing your message.");
                runOnUiThread(() -> {
                    setAttachment(null, null);
                    history.add(turn + turn("assistant", clean(reply)));
                    while (history.size() > 2 || history.stream().mapToInt(String::length).sum() > 3600) history.removeFirst();
                    bubble("SmolLM2", reply, false);
                    status.setText("Ready · On-device");
                    setBusy(false);
                });
            } catch (Exception | LinkageError error) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    composer.setText(question);
                    toolAnswer("Generation failed", detail(error));
                });
            }
        });
    }

    private static String turn(String role, String text) {
        return "<|im_start|>" + role + "\n" + text + "<|im_end|>\n";
    }

    private static String clean(String text) {
        return text.replace("<|", "< |");
    }

    private void setAttachment(String name, String text) {
        fileName = name;
        fileText = text;
        photo = null;
        attached.setText(name == null ? "" : "Attached · " + name);
        attached.setContentDescription(name == null ? null : "Review attachment " + name);
        attachmentRow.setVisibility(name == null ? View.GONE : View.VISIBLE);
    }

    private void resetChat() {
        history.clear();
        messages.removeAllViews();
        composer.setText("");
        setAttachment(null, null);
        bubble("Start a chat", "Ask about your phone, attach a document or photo, or open Phone tools to see the available checks.", false);
    }

    private void setBusy(boolean value) {
        busy = value;
        send.setEnabled(!busy);
        attach.setEnabled(!busy);
        phone.setEnabled(!busy);
        clear.setEnabled(!busy);
        remove.setEnabled(!busy);
        if (!busy && pendingShare != null && !isDestroyed()) {
            Intent intent = pendingShare;
            pendingShare = null;
            handleShare(intent);
        }
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(), 0);
    }

    private void previewAttachment() {
        if (fileName == null) return;
        String text = fileText == null || fileText.isEmpty()
            ? (photo != null && photo.warning != null ? photo.warning : "No readable English text found.") : fileText;
        new AlertDialog.Builder(this).setTitle(fileName).setMessage(text)
            .setPositiveButton("Close", null).show();
    }

    void beginTool(String message) {
        setBusy(true);
        status.setText(message);
    }

    void toolAnswer(String title, String answer) {
        if (isDestroyed()) return;
        bubble(title, answer == null ? "No result." : answer, false);
        restoreStatus();
        setBusy(false);
    }

    void runPhoneTool(PhoneTools.Action action, Callable<String> run) {
        beginTool("Checking " + action.label.toLowerCase(java.util.Locale.ROOT) + "…");
        WORK.execute(() -> {
            try {
                String answer = run.call();
                runOnUiThread(() -> toolAnswer(action.label, answer));
            } catch (Exception error) {
                runOnUiThread(() -> toolAnswer(action.label, "Could not complete this check. " + detail(error)));
            }
        });
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private void bubble(String who, String body, boolean mine) {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(10), dp(14), dp(11));
        card.setBackground(shape(mine ? 0xffdcece1 : Color.WHITE, 16));
        TextView author = label(who, 13, GREEN);
        author.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(author);
        TextView text = label(body, 16, INK);
        text.setPadding(0, dp(4), 0, 0);
        text.setTextIsSelectable(true);
        text.setMaxWidth(Math.min(dp(520), (int)(getResources().getDisplayMetrics().widthPixels * 0.72)));
        card.addView(text);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.gravity = mine ? Gravity.END : Gravity.START;
        params.bottomMargin = dp(8);
        messages.addView(card, params);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private Button button(String value, int bg, int fg) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
            new int[]{0xff627069, fg}));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000),
            shape(bg, 14), null));
        return button;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String detail(Throwable error) {
        return error.getMessage() == null ? "Try again." : error.getMessage();
    }
}
