package inc.fun.joyride.skydive;

import java.io.*;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Minimal RFC 6455 WebSocket client (pure JDK, no extra dependencies). */
final class GeminiSocket implements Closeable {
    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();
    String closeReason = "";

    GeminiSocket(String url, String headerName, String headerValue) throws IOException {
        URI uri = URI.create(url);
        boolean secure = "wss".equals(uri.getScheme());
        int port = uri.getPort() > 0 ? uri.getPort() : secure ? 443 : 80;
        if (secure) {
            SSLSocket s = (SSLSocket) SSLSocketFactory.getDefault().createSocket(uri.getHost(), port);
            SSLParameters check = s.getSSLParameters();
            check.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(check);
            socket = s;
        } else {
            socket = new Socket(uri.getHost(), port);
        }
        socket.setSoTimeout(20000);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = new BufferedOutputStream(socket.getOutputStream());
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        out.write(("GET " + uri.getRawPath() + " HTTP/1.1\r\nHost: " + uri.getHost() + "\r\nUpgrade: websocket\r\n"
                + "Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "
                + Base64.getEncoder().encodeToString(nonce) + "\r\n" + headerName + ": " + headerValue + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String status = line();
        if (!status.contains(" 101")) {
            close();
            throw new IOException("Server rejected upgrade: " + status);
        }
        while (!line().isEmpty()) { }
        socket.setSoTimeout(0);
    }

    private String line() throws IOException {
        StringBuilder s = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0) throw new EOFException("Connection closed");
            if (c != '\r') s.append((char) c);
        }
        return s.toString();
    }

    void send(String text) throws IOException { frame(1, text.getBytes(StandardCharsets.UTF_8)); }

    private synchronized void frame(int op, byte[] data) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(data.length + 14);
        f.write(0x80 | op);
        if (data.length < 126) {
            f.write(0x80 | data.length);
        } else if (data.length < 65536) {
            f.write(0x80 | 126);
            f.write(data.length >> 8);
            f.write(data.length);
        } else {
            f.write(0x80 | 127);
            for (int shift = 56; shift >= 0; shift -= 8) f.write((int) ((long) data.length >> shift));
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        f.write(mask, 0, 4);
        for (int i = 0; i < data.length; i++) f.write(data[i] ^ mask[i % 4]);
        f.writeTo(out);
        out.flush();
    }

    /** Returns the next complete text message, or null on close (see {@link #closeReason}). */
    String read() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int first = in.read();
            if (first < 0) return null;
            int op = first & 15, second = in.readUnsignedByte();
            long length = second & 127;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if (length < 0 || length > 8_000_000) throw new IOException("Message too large");
            byte[] mask = new byte[4];
            if ((second & 128) != 0) in.readFully(mask);
            byte[] data = new byte[(int) length];
            in.readFully(data);
            if ((second & 128) != 0)
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
            if (op == 8) {
                if (data.length > 2) closeReason = new String(data, 2, data.length - 2, StandardCharsets.UTF_8);
                return null;
            }
            if (op == 9) { frame(10, data); continue; }
            if (op == 10) continue;
            message.write(data);
            if (message.size() > 8_000_000) throw new IOException("Message too large");
            if ((first & 128) != 0) return new String(message.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
