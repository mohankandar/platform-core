package com.documentplatform.monitoring.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** {@code platform.monitoring.metrics.*}: the rules on exported meters. */
@ConfigurationProperties(MetricsProperties.PREFIX)
public class MetricsProperties {

    public static final String PREFIX = "platform.monitoring.metrics";

    private List<String> deniedTags = new ArrayList<>();
    private Map<String, String> commonTags = new LinkedHashMap<>();
    private int maxTagValues = 500;
    private Otlp otlp = new Otlp();

    public List<String> getDeniedTags() {
        return deniedTags;
    }

    public void setDeniedTags(List<String> deniedTags) {
        this.deniedTags = deniedTags;
    }

    public Map<String, String> getCommonTags() {
        return commonTags;
    }

    public void setCommonTags(Map<String, String> commonTags) {
        this.commonTags = commonTags;
    }

    public int getMaxTagValues() {
        return maxTagValues;
    }

    public void setMaxTagValues(int maxTagValues) {
        this.maxTagValues = maxTagValues;
    }

    public Otlp getOtlp() {
        return otlp;
    }

    public void setOtlp(Otlp otlp) {
        this.otlp = otlp;
    }

    /** The OpenTelemetry push. */
    public static class Otlp {
        private boolean viaOutbound;

        public boolean isViaOutbound() {
            return viaOutbound;
        }

        public void setViaOutbound(boolean viaOutbound) {
            this.viaOutbound = viaOutbound;
        }
    }
}
