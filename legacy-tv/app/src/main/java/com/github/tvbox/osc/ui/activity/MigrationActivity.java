package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.migration.MigrationCipher;
import com.github.tvbox.osc.migration.MigrationFile;
import com.github.tvbox.osc.migration.MigrationStore;
import com.github.tvbox.osc.ui.dialog.BackupDialog;
import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

public final class MigrationActivity extends BaseActivity {

    private static final int CREATE_DOCUMENT = 7301;
    private static final int OPEN_DOCUMENT = 7302;
    private TextView status;
    private char[] pendingPassword;
    private Uri pendingImport;

    public static void start(Context context) {
        context.startActivity(new Intent(context, MigrationActivity.class));
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_migration;
    }

    @Override
    protected void init() {
        status = findViewById(R.id.migrationStatus);
        findViewById(R.id.migrationExport).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (!supportsDocumentPicker()) {
                    showLegacyBackupFallback();
                    return;
                }
                requestPassword(true);
            }
        });
        findViewById(R.id.migrationImport).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (!supportsDocumentPicker()) {
                    showLegacyBackupFallback();
                    return;
                }
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/octet-stream");
                startActivityForResult(intent, OPEN_DOCUMENT);
            }
        });
        findViewById(R.id.migrationClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                finish();
            }
        });
        findViewById(R.id.migrationLegacyBackup).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                new BackupDialog(MigrationActivity.this).show();
            }
        });
        findViewById(R.id.migrationExport).requestFocus();
    }

    private static boolean supportsDocumentPicker() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT;
    }

    private void showLegacyBackupFallback() {
        Toast.makeText(this, "Android 4.2 不支持系统文件选择，已切换为旧版目录备份", Toast.LENGTH_LONG).show();
        if (status != null) status.setText("Android 4.2 请使用旧版目录备份");
        new BackupDialog(this).show();
    }

    private void requestPassword(final boolean exporting) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("至少 8 个字符");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(exporting ? "设置迁移密码" : "输入迁移密码")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            char[] password = input.getText().toString().toCharArray();
            if (password.length < 8) {
                input.setError("密码至少需要 8 个字符");
                Arrays.fill(password, '\0');
                return;
            }
            dialog.dismiss();
            if (exporting) {
                clearPassword();
                pendingPassword = password;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/octet-stream");
                String date = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
                intent.putExtra(Intent.EXTRA_TITLE, "PickTV-Legacy-" + date + ".ptvbackup");
                startActivityForResult(intent, CREATE_DOCUMENT);
            } else {
                importArchive(password);
            }
        }));
        dialog.show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == CREATE_DOCUMENT) clearPassword();
            return;
        }
        if (requestCode == CREATE_DOCUMENT) exportArchive(data.getData());
        else if (requestCode == OPEN_DOCUMENT) {
            pendingImport = data.getData();
            requestPassword(false);
        }
    }

    private void exportArchive(final Uri uri) {
        final char[] password = pendingPassword;
        pendingPassword = null;
        setBusy("正在加密并导出...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JsonObject archive = MigrationStore.capture(MigrationActivity.this);
                    byte[] bytes = MigrationFile.encode(archive, password);
                    OutputStream output = getContentResolver().openOutputStream(uri, "w");
                    if (output == null) throw new IOException("Unable to open destination");
                    output.write(bytes);
                    output.flush();
                    output.close();
                    Arrays.fill(bytes, (byte) 0);
                    done("迁移文件导出成功");
                } catch (final Exception e) {
                    failed("导出失败", e);
                } finally {
                    Arrays.fill(password, '\0');
                }
            }
        }, "legacy-migration-export").start();
    }

    private void importArchive(final char[] password) {
        final Uri uri = pendingImport;
        pendingImport = null;
        setBusy("正在验证迁移文件...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] bytes = read(uri);
                    final JsonObject archive = MigrationFile.decode(bytes, password);
                    Arrays.fill(bytes, (byte) 0);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            chooseImportMode(archive);
                        }
                    });
                } catch (final Exception e) {
                    failed("导入失败", e);
                } finally {
                    Arrays.fill(password, '\0');
                }
            }
        }, "legacy-migration-read").start();
    }

    private void chooseImportMode(final JsonObject archive) {
        new AlertDialog.Builder(this)
                .setTitle("导入方式")
                .setMessage("合并会保留本机较新的收藏和历史；替换会先清除对应本机数据。")
                .setNegativeButton("取消", null)
                .setNeutralButton("合并", (dialog, which) -> applyImport(archive, false))
                .setPositiveButton("替换", (dialog, which) -> applyImport(archive, true))
                .show();
        status.setText("迁移文件已验证");
    }

    private void applyImport(final JsonObject archive, final boolean replace) {
        setBusy("正在导入并验证数据...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    MigrationStore.restoreWithRollback(MigrationActivity.this, archive, replace);
                    done("导入成功，重新启动应用后全部生效");
                } catch (final Exception e) {
                    failed("导入失败，已尝试回滚", e);
                }
            }
        }, "legacy-migration-restore").start();
    }

    private byte[] read(Uri uri) throws IOException {
        InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) throw new IOException("Unable to open migration file");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > MigrationCipher.MAX_FILE_BYTES) throw new IOException("Migration file is too large");
            output.write(buffer, 0, count);
        }
        input.close();
        return output.toByteArray();
    }

    private void setBusy(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                status.setText(message);
                findViewById(R.id.migrationExport).setEnabled(false);
                findViewById(R.id.migrationImport).setEnabled(false);
            }
        });
    }

    private void done(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                status.setText(message);
                findViewById(R.id.migrationExport).setEnabled(true);
                findViewById(R.id.migrationImport).setEnabled(true);
                Toast.makeText(MigrationActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void failed(final String prefix, final Exception error) {
        String detail = error.getMessage();
        done(prefix + (detail == null ? "" : "：" + detail));
    }

    private void clearPassword() {
        if (pendingPassword != null) Arrays.fill(pendingPassword, '\0');
        pendingPassword = null;
    }

    @Override
    protected void onDestroy() {
        clearPassword();
        super.onDestroy();
    }
}
