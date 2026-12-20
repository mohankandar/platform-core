package com.documentplatform.monitoring.spring;

import com.documentplatform.outbound.Outbound;
import io.micrometer.registry.otlp.CompressionMode;
import io.micrometer.registry.otlp.OtlpMetricsSender;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * The OpenTelemetry push (OTLP over HTTP) through platform-outbound, so it gets the address guard, the proxy and the
 * private CA. A failure throws with its code only (Micrometer logs it and tries again at the next step); never the
 * address, a header or the answer's body.
 */
final class OutboundOtlpSender implements OtlpMetricsSender {

    static final Duration TIMEOUT = Duration.ofSeconds(10);
    static final int MAX_ANSWER_BYTES = 64 * 1024;

    private final Outbound outbound;

    OutboundOtlpSender(Outbound outbound) {
        this.outbound = outbound;
    }

    @Override
    public void send(Request request) throws Exception {
        byte[] body = request.getMetricsData();
        List<Map.Entry<String, String>> headers = new ArrayList<>();
        headers.add(Map.entry("Content-Type", "application/x-protobuf"));
        if (request.getCompressionMode() == CompressionMode.GZIP) {
            body = gzip(body);
            headers.add(Map.entry("Content-Encoding", "gzip"));
        }
        request.getHeaders().forEach((k, v) -> headers.add(Map.entry(k, v)));
        Outbound.Call call = new Outbound.Call("POST", URI.create(request.getAddress()), headers,
                HttpRequest.BodyPublishers.ofByteArray(body), TIMEOUT);
        Outbound.Answer answer;
        try {
            answer = outbound.send(call, TIMEOUT, MAX_ANSWER_BYTES, true);
        } catch (Outbound.Failure f) {
            throw new IllegalStateException(MetricsCode.MON_METRICS_PUSH_FAILED.code() + " " + f.code().code());
        }
        if (answer.status() / 100 != 2) {
            throw new IllegalStateException(MetricsCode.MON_METRICS_PUSH_FAILED.code() + " status " + answer.status());
        }
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(out)) {
            z.write(data);
        }
        return out.toByteArray();
    }
}
