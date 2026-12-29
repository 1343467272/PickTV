package com.fongmi.android.tv.ui.activity;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.event.MigrationEvent;
import com.fongmi.android.tv.migration.MigrationArchiveV2;
import com.fongmi.android.tv.migration.MigrationCipher;
import com.fongmi.android.tv.migration.MigrationFile;
import com.fongmi.android.tv.migration.MigrationImporter;
import com.fongmi.android.tv.migration.MigrationSelection;
import com.fongmi.android.tv.migration.MigrationStore;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;

public final class MigrationActivity extends AppCompatActivity {

    private static final String MODE = "mode";
    private static final String EXPORT = "export";
    private Uri selectedFile;
    private static volatile byte[] pendingBytes;
    private MigrationArchiveV2 decodedArchive;
    private char[] password;
    private boolean importing;

    private final ActivityResultLauncher<String> createDocument = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/octet-stream"), this::writeExport);
    private final ActivityResultLauncher<String[]> openDocument = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::readImport);

    public static void export(Context context) {
        context.startActivity(new Intent(context, MigrationActivity.class).putExtra(MODE, EXPORT));
    }

    public static void importFile(Context context) {
        context.startActivity(new Intent(context, MigrationActivity.class).putExtra(MODE, "import"));
    }

    public static void importBytes(Context context, byte[] bytes, String sourceName) {
        pendingBytes = bytes;
        context.startActivity(new Intent(context, MigrationActivity.class).putExtra(MODE, "bytes").putExtra("source", sourceName));
    }

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        if (state != null) return;
        if (EXPORT.equals(getIntent().getStringExtra(MODE))) showSelection(true, null, false);
        else if ("bytes".equals(getIntent().getStringExtra(MODE))) readImportBytes(pendingBytes);
        else openDocument.launch(new String[]{"application/octet-stream", "application/gzip", "application/x-gzip", "*/*"});
    }

    private void readImportBytes(byte[] bytes) {
        pendingBytes = null;
        if (bytes == null) { fail(new IllegalArgumentException("备份内容为空")); return; }
        Task.execute(() -> {
            try {
                if (MigrationFile.isLegacy(bytes)) {
                    decodedArchive = MigrationFile.decode(bytes, new char[0]).archive();
                    App.post(() -> showSelection(false, decodedArchive, true));
                } else {
                    App.post(this::showPassword);
                }
            } catch (Exception e) { App.post(() -> fail(e)); }
        });
        selectedFile = null;
        inMemoryBytes = bytes;
    }

    private byte[] inMemoryBytes;

    private void showPassword() {
        EditText input = new EditText(this);
        input.setHint(R.string.migration_password_hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        int padding = dp(24);
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setPadding(padding, 0, padding, 0);
        wrapper.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.migration_import)
                .setMessage(R.string.migration_password_message)
                .setView(wrapper)
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setPositiveButton(android.R.string.ok, null)
                .setOnCancelListener(d -> finish())
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            char[] value = input.getText().toString().toCharArray();
            if (value.length < 8) {
                input.setError(getString(R.string.migration_password_short));
                return;
            }
            password = value;
            dialog.dismiss();
            decodeImport();
        }));
        dialog.show();
    }

    private void showSelection(boolean exporting, MigrationArchiveV2 archive, boolean legacy) {
        String[] labels = getResources().getStringArray(R.array.migration_categories);
        boolean[] available = available(archive);
        CheckBox[] boxes = new CheckBox[labels.length];
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int side = dp(20);
        list.setPadding(side, dp(8), side, dp(8));
        for (int i = 0; i < labels.length; i++) {
            boxes[i] = new CheckBox(this);
            boxes[i].setText(labels[i]);
            boxes[i].setEnabled(exporting || available[i]);
            boxes[i].setChecked(exporting ? i == 0 || i == 1 || i == 3 : available[i]);
            list.addView(boxes[i]);
        }
        EditText passwordInput = new EditText(this);
        if (exporting) {
            passwordInput.setHint(R.string.migration_password_hint);
            passwordInput.setSingleLine(true);
            passwordInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            list.addView(passwordInput);
        }
        CheckBox replace = new CheckBox(this);
        if (!exporting) {
            replace.setText(R.string.migration_replace);
            list.addView(replace);
            replace.setOnCheckedChangeListener((button, checked) -> {
                if (checked && boxes[0].isChecked()) {
                    boxes[1].setChecked(true);
                    boxes[2].setChecked(true);
                }
            });
            boxes[0].setOnCheckedChangeListener((button, checked) -> {
                if (checked && replace.isChecked()) {
                    boxes[1].setChecked(true);
                    boxes[2].setChecked(true);
                }
            });
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        String message = legacy ? getString(R.string.migration_legacy_warning) : null;
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(exporting ? R.string.migration_export : R.string.migration_import)
                .setMessage(message)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setPositiveButton(exporting ? R.string.migration_choose_file : R.string.migration_start_import, null)
                .setOnCancelListener(d -> finish())
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            MigrationSelection selection = selection(boxes);
            if (!any(selection)) {
                Notify.show(R.string.migration_select_one);
                return;
            }
            if (exporting) {
                char[] value = passwordInput.getText().toString().toCharArray();
                if (value.length < 8) {
                    passwordInput.setError(getString(R.string.migration_password_short));
                    return;
                }
                password = value;
                dialog.dismiss();
                String name = "PickTV-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".ptvbackup";
                createDocument.launch(name);
            } else {
                dialog.dismiss();
                importArchive(selection, replace.isChecked());
            }
        }));
        dialog.show();
    }

    private void writeExport(Uri uri) {
        if (uri == null) {
            clearPassword();
            finish();
            return;
        }
        MigrationSelection selection = pendingSelection;
        if (selection == null) {
            clearPassword();
            finish();
            return;
        }
        Notify.progress(this);
        Task.execute(() -> {
            try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IllegalStateException("Unable to open destination file");
                MigrationArchiveV2 archive = MigrationStore.capture(this, selection);
                output.write(MigrationFile.encode(archive, password));
                output.flush();
                App.post(() -> exportComplete(uri));
            } catch (Exception e) {
                App.post(() -> fail(e));
            } finally {
                clearPassword();
            }
        });
    }

    private MigrationSelection pendingSelection;

    private void readImport(Uri uri) {
        if (uri == null) {
            finish();
            return;
        }
        selectedFile = uri;
        Task.execute(() -> {
            try {
                byte[] bytes = read(uri);
                if (MigrationFile.isLegacy(bytes)) {
                    MigrationFile.Decoded decoded = MigrationFile.decode(bytes, new char[0]);
                    decodedArchive = decoded.archive();
                    App.post(() -> showSelection(false, decodedArchive, true));
                } else {
                    App.post(this::showPassword);
                }
            } catch (Exception e) {
                App.post(() -> fail(e));
            }
        });
    }

    private void decodeImport() {
        Notify.progress(this);
        Task.execute(() -> {
            try {
                byte[] source = inMemoryBytes != null ? inMemoryBytes : read(selectedFile);
                inMemoryBytes = null;
                MigrationFile.Decoded decoded = MigrationFile.decode(source, password);
                decodedArchive = decoded.archive();
                App.post(() -> {
                    Notify.dismiss();
                    showSelection(false, decodedArchive, decoded.legacy());
                });
            } catch (Exception e) {
                App.post(() -> fail(e));
            } finally {
                clearPassword();
            }
        });
    }

    private void importArchive(MigrationSelection selection, boolean replace) {
        if (importing) return;
        importing = true;
        Notify.progress(this);
        Task.execute(() -> {
            try {
                MigrationImporter.restoreWithRollback(this, decodedArchive, selection, replace);
                try {
                    refreshAfterImport(selection, replace);
                } catch (Throwable ignored) {
                    // Import is already committed; a refresh failure must not report it as failed.
                }
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.migration_import_success);
                    finish();
                });
            } catch (Exception e) {
                importing = false;
                App.post(() -> fail(e));
            }
        });
    }

    private void refreshAfterImport(MigrationSelection selection, boolean replace) {
        // Restore the in-memory config objects without interrupting an active player.
        if (selection.sources) {
            VodConfig.get().init().load(new Callback());
            LiveConfig.get().init().load();
            WallConfig.get().init().load();
            ConfigEvent.vod();
            ConfigEvent.live();
            ConfigEvent.wall();
            RefreshEvent.home();
            RefreshEvent.live();
        }
        if (selection.favorites) RefreshEvent.keep();
        if (selection.history) RefreshEvent.history();
        if (selection.preferences || selection.unknownPreferences) {
            RefreshEvent.theme();
            ConfigEvent.common();
        }
        // Event delivery is intentionally last: all selected data and settings are durable.
        try {
            MigrationEvent.imported(selection, replace);
        } catch (Throwable ignored) {
            // A completed import must remain successful even if a transient subscriber fails.
        }
    }

    private void exportComplete(Uri uri) {
        Notify.dismiss();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.migration_export_success)
                .setNegativeButton(android.R.string.ok, (d, w) -> finish())
                .setPositiveButton(R.string.migration_share, (d, w) -> share(uri))
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void share(Uri uri) {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, getString(R.string.migration_share)));
        finish();
    }

    private byte[] read(Uri uri) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IllegalStateException("Unable to open migration file");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MigrationCipher.MAX_FILE_BYTES) throw new IllegalArgumentException("Migration file is too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private void fail(Exception error) {
        Notify.dismiss();
        Notify.show(getString(R.string.migration_failed) + ": " + safeMessage(error));
        finish();
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message.substring(0, Math.min(message.length(), 240));
    }

    private MigrationSelection selection(CheckBox[] boxes) {
        MigrationSelection value = new MigrationSelection();
        value.sources = boxes[0].isChecked();
        value.favorites = boxes[1].isChecked();
        value.history = boxes[2].isChecked();
        value.preferences = boxes[3].isChecked();
        value.credentials = boxes[4].isChecked();
        value.cookies = boxes[5].isChecked();
        value.watchParty = boxes[6].isChecked();
        value.devices = boxes[7].isChecked();
        value.unknownPreferences = boxes[8].isChecked();
        pendingSelection = value;
        return value;
    }

    private boolean[] available(MigrationArchiveV2 value) {
        if (value == null) return new boolean[9];
        return new boolean[]{!value.configs.isEmpty(), !value.favorites.isEmpty(), !value.history.isEmpty(), !value.preferences.isEmpty(),
                !value.credentials.isEmpty(), !value.cookies.isEmpty(), value.watchParty != null, !value.devices.isEmpty(), !value.unknownPreferences.isEmpty()};
    }

    private boolean any(MigrationSelection value) {
        return value.sources || value.favorites || value.history || value.preferences || value.credentials || value.cookies || value.watchParty || value.devices || value.unknownPreferences;
    }

    private void clearPassword() {
        if (password != null) Arrays.fill(password, '\0');
        password = null;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
