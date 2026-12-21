package proof;

import com.documentplatform.outbound.Outbound;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.AbstractClientHttpRequest;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Spring's RestClient over platform-outbound, so the token request takes the same guarded path as the JWKS. */
final class OutboundRequestFactory implements ClientHttpRequestFactory {

    static final AtomicInteger CALLS = new AtomicInteger();
    private final Outbound outbound;

    OutboundRequestFactory(Outbound outbound) {
        this.outbound = outbound;
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod method) {
        return new AbstractClientHttpRequest() {
            private final ByteArrayOutputStream body = new ByteArrayOutputStream();

            @Override public HttpMethod getMethod() { return method; }
            @Override public URI getURI() { return uri; }
            @Override protected OutputStream getBodyInternal(HttpHeaders headers) { return body; }

            @Override
            protected ClientHttpResponse executeInternal(HttpHeaders headers) throws IOException {
                List<Map.Entry<String, String>> h = new ArrayList<>();
                headers.forEach((name, values) -> {
                    // The JDK client sets these itself and refuses them from callers.
                    if (!name.equalsIgnoreCase("Content-Length") && !name.equalsIgnoreCase("Host")) {
                        values.forEach(v -> h.add(Map.entry(name, v)));
                    }
                });
                try {
                    Outbound.Answer a = outbound.send(new Outbound.Call(method.name(), uri, h,
                            HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()), Duration.ofSeconds(10)),
                            Duration.ofSeconds(5), 256 * 1024, false);
                    CALLS.incrementAndGet();
                    return response(a);
                } catch (Outbound.Failure f) {
                    throw new IOException("token request refused by the outbound guard: " + f.code());
                }
            }
        };
    }

    private static ClientHttpResponse response(Outbound.Answer a) {
        HttpHeaders headers = new HttpHeaders();
        a.headers().map().forEach((k, v) -> v.forEach(x -> headers.add(k, x)));
        return new ClientHttpResponse() {
            @Override public HttpStatusCode getStatusCode() { return HttpStatusCode.valueOf(a.status()); }
            @Override public String getStatusText() { return ""; }
            @Override public HttpHeaders getHeaders() { return headers; }
            @Override public InputStream getBody() { return new ByteArrayInputStream(a.body()); }
            @Override public void close() { }
        };
    }
}
