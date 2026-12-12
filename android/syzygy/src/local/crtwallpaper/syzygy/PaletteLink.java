package local.crtwallpaper.syzygy;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class PaletteLink implements AutoCloseable {
    private static final String PREFIX = "PUT /crt-home-v1/";
    private static final Set<String> THEMES = Set.of(
            "gris-violeta", "plata-sobre-negro", "dante-technicolor-light",
            "dante-technicolor-dark", "oh-no-syzygy"
    );

    private final Consumer<String> onPalette;
    private final Supplier<String> status;
    private ServerSocket listener;
    private volatile boolean closed;

    PaletteLink(Consumer<String> onPalette, Supplier<String> status) {
        this.onPalette = onPalette;
        this.status = status;
    }

    void start() {
        Thread worker = new Thread(this::connect, "CRT palette link");
        worker.setDaemon(true);
        worker.start();
    }

    private void connect() {
        while (!closed) {
            try (ServerSocket bound = new ServerSocket()) {
                synchronized (this) {
                    if (closed) return;
                    bound.setReuseAddress(true);
                    bound.bind(new InetSocketAddress("127.0.0.1", 48761), 2);
                    listener = bound;
                }
                serve(bound);
            } catch (java.net.BindException occupied) {
                if (!closed) readActivePalette();
            } catch (IOException ex) {
                if (!closed) Log.w("CRT", "Palette sync unavailable", ex);
            }
            if (closed) return;
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void readActivePalette() {
        try (Socket peer = new Socket()) {
            peer.connect(new InetSocketAddress("127.0.0.1", 48761), 400);
            peer.setSoTimeout(400);
            String query = "GET /crt-home-v1/status HTTP/1.0\r\nHost: localhost\r\n\r\n";
            peer.getOutputStream().write(query.getBytes(StandardCharsets.US_ASCII));
            String response = new String(readStatus(peer.getInputStream()), StandardCharsets.US_ASCII);
            int body = response.indexOf("\r\n\r\n");
            if (body < 0 || !response.startsWith("HTTP/1.1 200 ")) return;
            for (String line : response.substring(body + 4).split("\n")) {
                if (!line.startsWith("palette=")) continue;
                String theme = line.substring("palette=".length()).trim();
                if (!closed && THEMES.contains(theme)) onPalette.accept(theme);
                return;
            }
        } catch (IOException ignored) {
            // The previous wallpaper may have just released the port.
        }
    }

    private static byte[] readStatus(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        for (int value; out.size() < 512 && (value = in.read()) >= 0;) out.write(value);
        return out.toByteArray();
    }

    private void serve(ServerSocket bound) {
        while (!closed) {
            Socket next;
            try {
                next = bound.accept();
            } catch (IOException ex) {
                if (!closed) Log.w("CRT", "Palette link stopped", ex);
                return;
            }
            try (Socket client = next) {
                client.setSoTimeout(400);
                String request = readRequestLine(client.getInputStream());
                int end = request.indexOf(' ', PREFIX.length());
                String name = request.startsWith(PREFIX) && end >= 0
                        ? request.substring(PREFIX.length(), end) : "";
                if (!closed && THEMES.contains(name)) {
                    onPalette.accept(name);
                    reply(client, "200 OK", "CRT-OK");
                } else if (!closed && request.startsWith("GET /crt-home-v1/status HTTP/")) {
                    reply(client, "200 OK", status.get());
                } else {
                    reply(client, "404 Not Found", "");
                }
            } catch (SocketTimeoutException ignored) {
                // Do not hold the listener open waiting on an incomplete request.
            } catch (IOException ignored) {
                // The launcher may leave before it reads the reply.
            }
        }
    }

    private static void reply(Socket client, String code, String content) throws IOException {
        byte[] body = content.getBytes(StandardCharsets.US_ASCII);
        client.getOutputStream().write(("HTTP/1.1 " + code + "\r\n"
                + "Content-Type: text/plain\r\nCache-Control: no-store\r\n"
                + "Connection: close\r\nContent-Length: " + body.length + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        client.getOutputStream().write(body);
    }

    private static String readRequestLine(InputStream input) throws IOException {
        ByteArrayOutputStream firstLine = new ByteArrayOutputStream();
        int lineBreaks = 0;
        boolean first = true;
        for (int i = 0; i < 2048; i++) {
            int next = input.read();
            if (next == -1) break;
            if (next == '\n') {
                if (++lineBreaks == 2) return firstLine.toString("US-ASCII");
                first = false;
            } else if (next != '\r') {
                lineBreaks = 0;
                if (first) firstLine.write(next);
            }
        }
        return "";
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (listener == null) return;
        try {
            listener.close();
        } catch (IOException ignored) {
            // accept() is already unblocked if the socket was closed.
        }
    }
}
