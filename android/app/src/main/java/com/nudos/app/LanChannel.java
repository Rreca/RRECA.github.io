package com.nudos.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** One paired peer per listener. The QR carries the certificate pin and a one-use secret. */
final class LanChannel implements Closeable {
    interface Events {
        void ready(String qr);
        void connected();
        void received(String value);
        void closed();
        default void phase(String step) {}
        default void remember(String link) throws IOException {}
        default void waiting(String pin, int port) {}
    }

    private final Events events;
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor();
    private volatile SSLServerSocket listener;
    private volatile Socket peer;
    private volatile boolean closed;
    private static final int MAX_FRAME = 256 * 1024;

    LanChannel(Events events) { this.events = events; }

    static String hex(byte[] data) {
        StringBuilder out = new StringBuilder();
        for (byte b : data) out.append(Integer.toHexString(256 + (b & 255)).substring(1));
        return out.toString();
    }

    static String fingerprint(X509Certificate cert) throws GeneralSecurityException {
        return hex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
    }

    static InetAddress address(String value) throws IOException {
        if (!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) throw new IOException();
        InetAddress result = InetAddress.getByName(value);
        if (!(result instanceof Inet4Address) || !result.isSiteLocalAddress()) throw new IOException();
        return result;
    }

    static SSLContext serverContext(PrivateKey key, X509Certificate certificate) throws Exception {
        // The TV may use either a socket or an SSLEngine for alias selection.
        X509ExtendedKeyManager identity = new X509ExtendedKeyManager() {
            private static final String ID = "tv";
            public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
                return "EC".equals(type) ? ID : null;
            }
            public String chooseEngineServerAlias(String type, Principal[] issuers, SSLEngine engine) {
                return chooseServerAlias(type, issuers, null);
            }
            public String[] getServerAliases(String type, Principal[] issuers) {
                return "EC".equals(type) ? new String[]{ID} : null;
            }
            public String[] getClientAliases(String type, Principal[] issuers) { return null; }
            public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
            public PrivateKey getPrivateKey(String alias) { return ID.equals(alias) ? key : null; }
            public X509Certificate[] getCertificateChain(String alias) {
                return ID.equals(alias) ? new X509Certificate[]{certificate} : null;
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[]{identity}, null, null);
        return context;
    }

    private static String newSecret() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return hex(bytes);
    }

    void listen(InetAddress ip, PrivateKey key, X509Certificate certificate, String saved) throws Exception {
        SSLContext context = serverContext(key, certificate);
        String pin = fingerprint(certificate);
        boolean resume = saved != null;
        String[] fields = resume ? saved.split("\\|") : null;
        if (resume && !pin.equals(fields[3])) throw new IOException("TV identity changed");
        String secret = resume ? fields[4] : newSecret();
        try (SSLServerSocket server = (SSLServerSocket) context.getServerSocketFactory().createServerSocket()) {
            listener = server;
            if (closed) return;
            server.setReuseAddress(true);
            int port = resume ? Integer.parseInt(fields[2]) : 0;
            try { server.bind(new InetSocketAddress(ip, port), 3); }
            catch (BindException e) { server.bind(new InetSocketAddress(ip, 0), 3); }
            server.setSoTimeout(resume ? 0 : 1000);
            long expires = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            String endpoint = "NUDOS2|" + ip.getHostAddress() + "|" + server.getLocalPort() + "|" + pin + "|";
            if (resume) events.waiting(pin, server.getLocalPort());
            else events.ready(endpoint + secret);
            while (!closed && (resume || System.nanoTime() < expires)) {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    if (accept(socket, secret, server, endpoint, resume)) return;
                } catch (IOException e) {
                    if (server.isClosed()) return;
                    if (e instanceof SSLException) {
                        Throwable cause = e;
                        while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
                        events.phase(cause.getClass().getSimpleName());
                    }
                }
            }
        }
    }

    boolean accept(SSLSocket socket, String secret, Closeable listener, String endpoint, boolean resume) throws IOException {
        peer = socket;
        socket.setSoTimeout(8000);
        socket.setUseClientMode(false);
        socket.startHandshake();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        if (!MessageDigest.isEqual(read(in).getBytes(StandardCharsets.UTF_8),
                secret.getBytes(StandardCharsets.UTF_8))) return false;
        listener.close();
        if (closed) return false;
        // Never persist the one-use code visible on the TV.
        String credential = resume ? secret : newSecret();
        events.remember(endpoint + credential);
        write(socket, resume ? "ready" : "paired|" + credential);
        session(socket, in);
        return true;
    }

    void connect(String qr, javax.net.SocketFactory network, boolean resume) throws Exception {
        String[] parts = qr.split("\\|", -1);
        if (parts.length != 5 || !"NUDOS2".equals(parts[0]) || !parts[3].matches("[a-f0-9]{64}")
                || !parts[4].matches("[a-f0-9]{48}")) throw new IOException();
        InetAddress ip = address(parts[1]);
        int port = Integer.parseInt(parts[2]);
        events.phase("network");
        try (Socket tcp = network.createSocket()) {
            peer = tcp;
            if (closed) return;
            tcp.connect(new InetSocketAddress(ip, port), 6500);
            events.phase("tls");
            tcp.setSoTimeout(6000);
            SSLContext context = clientContext(parts[3]);
            try (SSLSocket socket = (SSLSocket) context.getSocketFactory()
                    .createSocket(tcp, ip.getHostAddress(), port, true)) {
                socket.setUseClientMode(true);
                authenticate(socket, parts[4], qr.substring(0, qr.lastIndexOf('|') + 1), resume);
            }
        }
    }

    static SSLContext clientContext(String pin) throws Exception {
        X509TrustManager trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException();
            }
            public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0 || !fingerprint(chain[0]).equals(pin))
                        throw new CertificateException("TV desconocida");
                    chain[0].checkValidity();
                } catch (GeneralSecurityException e) { throw new CertificateException(e); }
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{trust}, null);
        return context;
    }

    void authenticate(SSLSocket socket, String secret, String endpoint, boolean resume) throws IOException {
        peer = socket;
        socket.setSoTimeout(6000);
        socket.startHandshake();
        events.phase("pair");
        write(socket, secret);
        DataInputStream in = new DataInputStream(socket.getInputStream());
        String response = read(in);
        if (resume ? !"ready".equals(response) : !response.matches("paired\\|[a-f0-9]{48}")) throw new IOException();
        if (closed) return;
        events.remember(endpoint + (resume ? secret : response.substring(7)));
        session(socket, in);
    }

    private void session(SSLSocket socket, DataInputStream in) throws IOException {
        if (closed) return;
        socket.setSoTimeout(45000);
        socket.setTcpNoDelay(true);
        writer.scheduleWithFixedDelay(() -> send(""), 12, 12, TimeUnit.SECONDS);
        events.connected();
        while (!closed) {
            String value = read(in);
            if (!value.isEmpty()) events.received(value);
        }
    }

    private static String read(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_FRAME) throw new IOException();
        byte[] data = new byte[length];
        in.readFully(data);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void write(Socket socket, String value) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_FRAME) throw new IOException();
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.writeInt(data.length);
        out.write(data);
        out.flush();
    }

    void send(String value) {
        try {
            writer.execute(() -> {
                try { write(peer, value); } catch (IOException e) { close(); }
            });
        } catch (RejectedExecutionException ignored) { /* Session already closed. */ }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        writer.shutdownNow();
        try { if (listener != null) listener.close(); } catch (IOException ignored) {}
        try { if (peer != null) peer.close(); } catch (IOException ignored) {}
        events.closed();
    }
}
