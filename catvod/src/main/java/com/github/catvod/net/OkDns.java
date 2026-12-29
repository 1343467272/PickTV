package com.github.catvod.net;

import androidx.annotation.NonNull;

import com.github.catvod.bean.Doh;
import com.github.catvod.utils.Util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;

public class OkDns implements Dns {

    private final ConcurrentHashMap<String, String> map;
    private volatile Dns doh;
    private volatile Dns server;

    public OkDns() {
        this.map = new ConcurrentHashMap<>();
    }

    /** An empty or null item means "use the system resolver" and clears any previous DoH. */
    public void setDoh(Doh item) {
        if (item == null || item.getUrl().isEmpty()) {
            this.doh = null;
            return;
        }
        this.doh = new DnsOverHttps.Builder().client(new OkHttpClient()).url(HttpUrl.get(item.getUrl())).bootstrapDnsHosts(item.getHosts()).build();
    }

    /** Points every lookup at one plain DNS server; an empty address clears it. */
    public void setServer(String address) {
        this.server = address == null || address.trim().isEmpty() ? null : DnsServer.create(address.trim());
    }

    public boolean hasServer() {
        return server != null;
    }

    public void clear() {
        map.clear();
    }

    public void addAll(List<String> hosts) {
        map.putAll(hosts.stream().filter(Objects::nonNull).map(host -> host.split("=", 2)).filter(splits -> splits.length == 2).collect(Collectors.toMap(s -> s[0].trim(), s -> s[1].trim(), (oldHost, newHost) -> newHost)));
    }

    private String get(String hostname) {
        String target = map.get(hostname);
        if (target != null) return target;
        for (Map.Entry<String, String> entry : map.entrySet()) if (Util.containOrMatch(hostname, entry.getKey())) return entry.getValue();
        return hostname;
    }

    private Dns resolver() {
        // An explicitly configured plain server wins over a DoH server so the user's last choice
        // is the one in effect even when the config file ships its own DoH list.
        if (server != null) return server;
        return doh != null ? doh : Dns.SYSTEM;
    }

    @NonNull
    @Override
    public List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException {
        return resolver().lookup(get(hostname));
    }
}
