package com.github.catvod.net;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;

/**
 * Resolves hostnames against one user-specified DNS server (UDP/53, TCP fallback on truncation).
 * Used when the user wants to bypass the system resolver without going through DoH.
 */
public class DnsServer implements Dns {

    private static final int TYPE_A = 1;
    private static final int TYPE_AAAA = 28;
    private static final int TIMEOUT = 2500;
    private static final int BUFFER = 2048;
    private static final long CACHE_TTL = 60_000L;
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "picktv-dns");
        thread.setDaemon(true);
        return thread;
    });

    private final ConcurrentHashMap<String, Cache> cache = new ConcurrentHashMap<>();
    private final InetSocketAddress address;

    public DnsServer(String input) {
        this.address = parse(input);
    }

    /** Returns null instead of throwing, so a malformed preference can never block startup. */
    public static DnsServer create(String input) {
        try {
            return new DnsServer(input);
        } catch (Throwable e) {
            return null;
        }
    }

    public String getAddress() {
        String host = address.getAddress().getHostAddress();
        return address.getPort() == 53 ? host : host + ":" + address.getPort();
    }

    private static InetSocketAddress parse(String input) {
        if (input == null) throw new IllegalArgumentException("empty dns");
        String text = input.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("empty dns");
        String host = text;
        int port = 53;
        if (text.startsWith("[")) {
            int end = text.indexOf(']');
            if (end < 0) throw new IllegalArgumentException("bad dns");
            host = text.substring(1, end);
            if (text.length() > end + 1) {
                if (text.charAt(end + 1) != ':') throw new IllegalArgumentException("bad dns");
                port = Integer.parseInt(text.substring(end + 2));
            }
        } else if (countColons(text) == 1) {
            int index = text.lastIndexOf(':');
            host = text.substring(0, index);
            port = Integer.parseInt(text.substring(index + 1));
        }
        if (!isLiteral(host) || port <= 0 || port > 65535) throw new IllegalArgumentException("bad dns");
        try {
            return new InetSocketAddress(InetAddress.getByName(host), port);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("bad dns");
        }
    }

    /** Only literal addresses are accepted; a hostname would need DNS to resolve itself. */
    public static boolean isLiteral(String host) {
        if (host == null) return false;
        String text = host.trim();
        if (text.isEmpty()) return false;
        if (text.indexOf(':') >= 0) {
            try {
                return InetAddress.getByName(text).getAddress().length == 16;
            } catch (Exception e) {
                return false;
            }
        }
        return isIpv4(text);
    }

    private static int countColons(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == ':') count++;
        return count;
    }

    private static boolean isIpv4(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) if (!Character.isDigit(part.charAt(i))) return false;
            if (Integer.parseInt(part) > 255) return false;
        }
        return true;
    }

    @NonNull
    @Override
    public List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException {
        String host = hostname.endsWith(".") ? hostname.substring(0, hostname.length() - 1) : hostname;
        host = host.toLowerCase(Locale.ROOT);
        if (isLiteral(host)) try {
            return Collections.singletonList(InetAddress.getByName(host));
        } catch (Exception e) {
            throw new UnknownHostException(hostname);
        }
        Cache cached = cache.get(host);
        if (cached != null && cached.expire > System.currentTimeMillis()) return cached.addresses;
        List<InetAddress> addresses = new ArrayList<>();
        IOException error = null;
        // Both record types are asked for at the same time; serial queries double the worst case
        // when the server is unreachable, which the user notices as a hanging page load.
        final String name = host;
        Future<List<InetAddress>> ipv4 = EXECUTOR.submit(() -> resolve(name, TYPE_A));
        Future<List<InetAddress>> ipv6 = EXECUTOR.submit(() -> resolve(name, TYPE_AAAA));
        List<Future<List<InetAddress>>> futures = new ArrayList<>();
        futures.add(ipv4);
        futures.add(ipv6);
        for (Future<List<InetAddress>> future : futures) {
            try {
                addresses.addAll(future.get(TIMEOUT * 2L, TimeUnit.MILLISECONDS));
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException) error = (IOException) e.getCause();
                else error = new IOException(e.getCause() == null ? e.toString() : e.getCause().getMessage());
            } catch (Exception e) {
                future.cancel(true);
                error = new IOException(e.toString());
            }
        }
        if (addresses.isEmpty()) {
            // A configured resolver failing must not take the whole app down. Fall back to the system
            // resolver (intentionally not cached, so a recovered custom server is used again next time).
            try {
                List<InetAddress> fallback = Dns.SYSTEM.lookup(host);
                if (!fallback.isEmpty()) return fallback;
            } catch (UnknownHostException ignored) {
            }
            throw new UnknownHostException(hostname + (error == null ? "" : " (" + error.getMessage() + ")"));
        }
        List<InetAddress> result = Collections.unmodifiableList(addresses);
        cache.put(host, new Cache(result, System.currentTimeMillis() + CACHE_TTL));
        return result;
    }

    private List<InetAddress> resolve(String host, int type) throws IOException {
        int id = ThreadLocalRandom.current().nextInt(0, 0xFFFF);
        byte[] request = build(host, type, id);
        byte[] response;
        try {
            response = udp(request);
        } catch (IOException e) {
            // UDP/53 is the common path, but some container/host setups (Waydroid NAT, restrictive
            // firewalls) drop it while TCP/53 still works. Retry once before giving up.
            try {
                response = tcp(request);
            } catch (IOException tcpError) {
                throw new IOException("udp " + getAddress() + " " + e.getMessage() + "; tcp " + tcpError.getMessage());
            }
        }
        if (response.length < 12) throw new IOException("short response");
        if (((response[0] & 0xff) << 8 | (response[1] & 0xff)) != id) throw new IOException("id mismatch");
        int flags = (response[2] & 0xff) << 8 | (response[3] & 0xff);
        if ((flags & 0x0200) != 0) response = tcp(request);
        flags = (response[2] & 0xff) << 8 | (response[3] & 0xff);
        int rcode = flags & 0x0F;
        if (rcode == 3) throw new UnknownHostException("nxdomain");
        if (rcode != 0) throw new IOException("rcode " + rcode);
        return parse(response, type);
    }

    private byte[] udp(byte[] request) throws IOException {
        // Bind the local socket to the same address family as the server. A default DatagramSocket
        // binds to :: on dual-stack devices, and connecting that to an IPv4 server fails outright
        // (ENETUNREACH) in IPv6-incomplete environments such as Waydroid containers.
        InetAddress local = address.getAddress() instanceof Inet6Address ? InetAddress.getByName("::") : InetAddress.getByName("0.0.0.0");
        try (DatagramSocket socket = new DatagramSocket(0, local)) {
            socket.connect(address);
            socket.setSoTimeout(TIMEOUT);
            socket.send(new DatagramPacket(request, request.length));
            byte[] buffer = new byte[BUFFER];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            return Arrays.copyOf(buffer, packet.getLength());
        }
    }

    private byte[] tcp(byte[] request) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(address, TIMEOUT);
            socket.setSoTimeout(TIMEOUT);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeShort(request.length);
            out.write(request);
            out.flush();
            byte[] header = read(socket, 2);
            int length = (header[0] & 0xff) << 8 | (header[1] & 0xff);
            if (length <= 0) throw new IOException("empty tcp response");
            return read(socket, length);
        }
    }

    private static byte[] read(Socket socket, int length) throws IOException {
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int count = socket.getInputStream().read(data, read, length - read);
            if (count < 0) throw new IOException("eof");
            read += count;
        }
        return data;
    }

    private static byte[] build(String host, int type, int id) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(id);
        out.writeShort(0x0100);
        out.writeShort(1);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(0);
        for (String label : host.split("\\.")) {
            byte[] data = label.getBytes(StandardCharsets.UTF_8);
            if (data.length == 0 || data.length > 63) throw new IOException("bad label");
            out.writeByte(data.length);
            out.write(data);
        }
        out.writeByte(0);
        out.writeShort(type);
        out.writeShort(1);
        out.flush();
        return bytes.toByteArray();
    }

    private static List<InetAddress> parse(byte[] data, int type) throws IOException {
        int questions = u16(data, 4);
        int answers = u16(data, 6);
        Reader reader = new Reader(data, 12);
        for (int i = 0; i < questions; i++) {
            reader.name();
            reader.skip(4);
        }
        List<InetAddress> addresses = new ArrayList<>();
        for (int i = 0; i < answers; i++) {
            reader.name();
            int record = reader.u16();
            reader.skip(2);
            reader.skip(4);
            int length = reader.u16();
            int start = reader.position();
            if (record == type) {
                if (type == TYPE_A && length == 4) addresses.add(InetAddress.getByAddress(Arrays.copyOfRange(data, start, start + 4)));
                else if (type == TYPE_AAAA && length == 16) addresses.add(InetAddress.getByAddress(Arrays.copyOfRange(data, start, start + 16)));
            }
            reader.skip(length);
        }
        return addresses;
    }

    private static int u16(byte[] data, int offset) {
        return (data[offset] & 0xff) << 8 | (data[offset + 1] & 0xff);
    }

    private static class Reader {

        private final byte[] data;
        private int position;

        private Reader(byte[] data, int position) {
            this.data = data;
            this.position = position;
        }

        private int position() {
            return position;
        }

        private int u16() throws IOException {
            if (position + 2 > data.length) throw new IOException("truncated");
            int value = (data[position] & 0xff) << 8 | (data[position + 1] & 0xff);
            position += 2;
            return value;
        }

        private void skip(int count) throws IOException {
            if (count < 0 || position + count > data.length) throw new IOException("truncated");
            position += count;
        }

        /** Reads a possibly compressed name and restores the position behind the pointer. */
        private void name() throws IOException {
            int restored = -1;
            int labels = 0;
            while (true) {
                if (position >= data.length) throw new IOException("truncated name");
                int length = data[position++] & 0xff;
                if (length == 0) break;
                if ((length & 0xC0) == 0xC0) {
                    if (position >= data.length) throw new IOException("truncated pointer");
                    int pointer = (length & 0x3F) << 8 | (data[position++] & 0xff);
                    if (restored < 0) restored = position;
                    position = pointer;
                    continue;
                }
                skip(length);
                if (++labels > 127) throw new IOException("name loop");
            }
            if (restored >= 0) position = restored;
        }
    }

    private record Cache(List<InetAddress> addresses, long expire) {
    }
}
