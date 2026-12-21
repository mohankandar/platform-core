package proof;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTTP/1.1 over a plain socket, so the request line reaches the server exactly as written (no client normalises
 * {@code ..}, {@code //}, {@code ;} or {@code %2F}) and every header is under the test's control.
 */
final class Raw {
    record Answer(int status, List<String> headers, String body) {
        Optional<String> setCookie(String name) {
            for (String h : headers) {
                if (h.regionMatches(true, 0, "Set-Cookie:", 0, 11)) {
                    String v = h.substring(11).trim();
                    if (v.startsWith(name + "=")) return Optional.of(v.substring(name.length() + 1).split(";", 2)[0]);
                }
            }
            return Optional.empty();
        }

        boolean denied() {
            return status == 401 || status == 403;
        }

        boolean refusedOrDenied() {
            return status == 400 || denied() || status == 404 || status == 405;
        }
    }

    private static final Pattern STATUS = Pattern.compile("^HTTP/1\\.1 (\\d{3})");

    private Raw() {
    }

    static Answer send(int port, String method, String target, String... headers) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            StringBuilder req = new StringBuilder(method).append(' ').append(target).append(" HTTP/1.1\r\n")
                    .append("Host: 127.0.0.1:").append(port).append("\r\nConnection: close\r\n");
            boolean body = method.equals("POST") || method.equals("PUT") || method.equals("PATCH")
                    || method.equals("DELETE");
            for (String h : headers) req.append(h).append("\r\n");
            if (body) req.append("Content-Length: 0\r\n");
            req.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            in.transferTo(all);
            String text = all.toString(StandardCharsets.ISO_8859_1);
            int split = text.indexOf("\r\n\r\n");
            String head = split < 0 ? text : text.substring(0, split);
            String rest = split < 0 ? "" : text.substring(split + 4);
            String[] lines = head.split("\r\n");
            Matcher m = STATUS.matcher(lines[0]);
            if (!m.find()) throw new IOException("no status line");
            List<String> hs = new ArrayList<>(List.of(lines).subList(1, lines.length));
            return new Answer(Integer.parseInt(m.group(1)), hs, rest);
        }
    }
}
