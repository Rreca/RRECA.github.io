package com.nudos.app;

import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Two JSSE endpoints joined by memory streams. No external network or real credentials. */
public class LanChannelTest implements LanChannel.Events {
    final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    final LanChannel channel = new LanChannel(this);
    String saved;
    public void remember(String value) { saved = value; }
    public void ready(String value) {}
    public void received(String value) { messages.add(value); }
    public void connected() { messages.add("paired"); }
    public void closed() {}
    void expect(String expected) throws Exception {
        String value = messages.poll(4, TimeUnit.SECONDS);
        if (!expected.equals(value)) throw new AssertionError("Expected " + expected + ", got " + value);
    }

    static class MemorySocket extends Socket {
        final PipedInputStream in = new PipedInputStream(131072);
        final PipedOutputStream out = new PipedOutputStream();
        public boolean isConnected() { return true; }
        public InetAddress getInetAddress() { return InetAddress.getLoopbackAddress(); }
        public int getPort() { return 12345; }
        public void setTcpNoDelay(boolean flag) {}
        public void setSoTimeout(int timeout) {}
        public InputStream getInputStream() { return in; }
        public OutputStream getOutputStream() { return out; }
        public void close() throws IOException { out.close(); in.close(); }
    }

    static String test(SSLContext server, String pin, boolean validPin, boolean validSecret, String protocol, String saved) throws Exception {
        boolean resume = saved != null;
        String qrCode = "1".repeat(48);
        String endpoint = "NUDOS2|192.168.1.10|53100|" + pin + "|";
        String credential = resume ? saved.substring(endpoint.length()) : qrCode;
        LanChannelTest tv = new LanChannelTest(), phone = new LanChannelTest();
        MemorySocket a = new MemorySocket(), b = new MemorySocket();
        a.out.connect(b.in);
        b.out.connect(a.in);
        ExecutorService workers = Executors.newCachedThreadPool();
        SSLContext client = LanChannel.clientContext(validPin ? pin : "0".repeat(64));
        try (SSLSocket left = (SSLSocket)server.getSocketFactory().createSocket(a, "localhost", 12345, true);
             SSLSocket right = (SSLSocket)client.getSocketFactory().createSocket(b, "localhost", 12345, true)) {
            right.setEnabledProtocols(new String[]{protocol});
            workers.submit(() -> {
                try (left) { tv.channel.accept(left, credential, () -> {}, endpoint, resume); }
                catch (IOException e) { tv.messages.add(e.getClass().getSimpleName()); }
            });
            workers.submit(() -> {
                try (right) { phone.channel.authenticate(right, validSecret ? credential : (resume ? qrCode : "invalid"), endpoint, resume); }
                catch (IOException e) { phone.messages.add(e.getClass().getSimpleName()); }
            });
            if (!validPin) phone.expect("SSLHandshakeException");
            else if (!validSecret) phone.expect("EOFException");
            else {
                phone.expect("paired");
                tv.expect("paired");
                if (!tv.saved.equals(phone.saved) || phone.saved.endsWith(qrCode)) throw new AssertionError();
                if (resume && !saved.equals(phone.saved)) throw new AssertionError();
                phone.channel.send("Diseñar mañana");
                tv.expect("Diseñar mañana");
                tv.channel.send("done");
                phone.expect("done");
            }
            if ((!validSecret || !validPin) && (tv.saved != null || phone.saved != null)) throw new AssertionError();
            return phone.saved;
        } finally {
            tv.channel.close();
            phone.channel.close();
            workers.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        char[] pass = "test-only".toCharArray();
        KeyStore ks = KeyStore.getInstance(new File(args[0]), pass);
        SSLContext server = LanChannel.serverContext((PrivateKey)ks.getKey("test", pass),
                (X509Certificate)ks.getCertificate("test"));
        String pin = LanChannel.fingerprint((X509Certificate)ks.getCertificate("test"));
        LanChannel.address("192.168.0.5");
        try { LanChannel.address("8.8.8.8"); throw new AssertionError(); }
        catch (IOException expected) {}
        test(server, pin, false, true, "TLSv1.3", null);
        test(server, pin, true, false, "TLSv1.3", null);
        for (String protocol : new String[]{"TLSv1.2", "TLSv1.3"}) {
            String saved = test(server, pin, true, true, protocol, null);
            test(server, pin, true, false, protocol, saved);
            test(server, pin, true, true, protocol, saved);
            System.out.println("OK: " + protocol + " paired, rejected old QR, reconnected");
        }
        System.out.println("OK: TLS pin, pairing secret, bidirectional UTF-8 frames, private address validation");
    }
}
