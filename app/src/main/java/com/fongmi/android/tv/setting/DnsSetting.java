package com.fongmi.android.tv.setting;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.github.catvod.bean.Doh;
import com.github.catvod.net.DnsServer;
import com.github.catvod.net.OkHttp;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

import okhttp3.HttpUrl;

/**
 * The DNS row shows one list that mixes the config supplied DoH presets with two manual entries.
 * A DoH endpoint and a plain DNS server are mutually exclusive: picking one clears the other, so
 * the label always states exactly which resolver is in use.
 */
public class DnsSetting {

    public static final int PRESET = 0;
    public static final int CUSTOM_DOH = 1;
    public static final int CUSTOM_SERVER = 2;

    public record Entry(String name, Doh doh, int kind) {
    }

    public static List<Entry> entries(Context context) {
        List<Entry> list = new ArrayList<>();
        for (Doh item : VodConfig.get().getDoh()) list.add(new Entry(item.getName(), item, PRESET));
        list.add(new Entry(context.getString(R.string.dns_custom_doh), null, CUSTOM_DOH));
        list.add(new Entry(context.getString(R.string.dns_custom_server), null, CUSTOM_SERVER));
        return list;
    }

    public static String[] names(List<Entry> entries) {
        String[] names = new String[entries.size()];
        for (int i = 0; i < names.length; i++) names[i] = entries.get(i).name();
        return names;
    }

    public static int index(List<Entry> entries) {
        String server = Setting.getDnsServer();
        if (!server.isEmpty()) for (int i = 0; i < entries.size(); i++) if (entries.get(i).kind() == CUSTOM_SERVER) return i;
        Doh current = current();
        if (!current.getUrl().isEmpty()) {
            for (int i = 0; i < entries.size(); i++) {
                Entry entry = entries.get(i);
                if (entry.kind() == PRESET && current.equals(entry.doh())) return i;
            }
            for (int i = 0; i < entries.size(); i++) if (entries.get(i).kind() == CUSTOM_DOH) return i;
        }
        return 0;
    }

    public static String label(Context context) {
        String server = Setting.getDnsServer();
        if (!server.isEmpty()) return server;
        Doh current = current();
        if (!current.getUrl().isEmpty()) return current.getName();
        List<Doh> presets = VodConfig.get().getDoh();
        return presets.isEmpty() ? context.getString(R.string.dns_system) : presets.get(0).getName();
    }

    private static Doh current() {
        try {
            return Doh.objectFrom(Setting.getDoh());
        } catch (Throwable e) {
            return new Doh();
        }
    }

    public static void applyDoh(Doh doh) {
        boolean empty = doh == null || doh.getUrl().isEmpty();
        Setting.putDoh(empty ? "" : doh.toString());
        Setting.putDnsServer("");
        OkHttp.dns().setServer("");
        OkHttp.dns().setDoh(empty ? null : doh);
    }

    public static boolean applyCustomDoh(String input) {
        String text = input == null ? "" : input.trim();
        if (text.isEmpty()) return false;
        String[] parts = text.split("[\\s,，]+");
        HttpUrl url = HttpUrl.parse(parts[0]);
        if (url == null || !(url.isHttps() || "http".equals(url.scheme()))) return false;
        List<String> ips = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            if (!DnsServer.isLiteral(parts[i])) return false;
            ips.add(parts[i]);
        }
        Doh doh = new Doh().name(url.host()).url(url.toString());
        if (!ips.isEmpty()) doh.ips(ips);
        applyDoh(doh);
        return true;
    }

    public static boolean applyCustomServer(String input) {
        DnsServer server = DnsServer.create(input == null ? "" : input.trim());
        if (server == null) return false;
        String address = server.getAddress();
        Setting.putDnsServer(address);
        Setting.putDoh("");
        OkHttp.dns().setDoh(null);
        OkHttp.dns().setServer(address);
        return true;
    }

    public static void promptDoh(Activity activity, Runnable done) {
        Doh current = current();
        String initial = current.getUrl().isEmpty() ? "" : current.getUrl() + (current.getIps().isEmpty() ? "" : " " + String.join(" ", current.getIps()));
        prompt(activity, R.string.dns_custom_doh, R.string.dns_doh_info, R.string.dns_doh_hint, initial, DnsSetting::applyCustomDoh, done);
    }

    public static void promptServer(Activity activity, Runnable done) {
        prompt(activity, R.string.dns_custom_server, R.string.dns_server_info, R.string.dns_server_hint, Setting.getDnsServer(), DnsSetting::applyCustomServer, done);
    }

    private static void prompt(Activity activity, int title, int info, int hint, String initial, Checker checker, Runnable done) {
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_dns, null, false);
        TextInputLayout input = view.findViewById(R.id.input);
        TextInputEditText text = view.findViewById(R.id.text);
        TextView infoView = view.findViewById(R.id.info);
        input.setHint(hint);
        infoView.setText(info);
        text.setText(initial);
        text.setSelection(initial.length());
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(view)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (checker.check(text.getText().toString())) {
                if (done != null) done.run();
                dialog.dismiss();
            } else {
                input.setError(activity.getString(R.string.dns_invalid));
            }
        }));
        dialog.show();
        // On a phone the IME should come up with the field; on a TV the remote drives the input.
        boolean television = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION;
        if (!television && dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        text.requestFocus();
    }

    public interface Checker {

        boolean check(String input);
    }
}
