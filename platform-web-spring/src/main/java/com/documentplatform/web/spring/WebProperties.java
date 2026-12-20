package com.documentplatform.web.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.util.ArrayList;
import java.util.List;

/**
 * The shared web settings ({@code platform.web.*}), checked at startup.
 *
 * <pre>
 * platform.web.max-request-body=2MB                          # every request body that is not a file
 * platform.web.exempt-types=multipart/*,application/pdf      # file types left to the endpoint's own limit
 * </pre>
 */
@ConfigurationProperties(prefix = WebProperties.PREFIX)
public class WebProperties {

    public static final String PREFIX = "platform.web";

    /** The largest request body that is not a file; at least one byte. */
    private DataSize maxRequestBody = DataSize.ofMegabytes(2);
    /**
     * The content types that are files, left to the endpoint's own limit: {@code type/subtype}, or {@code type/*} for
     * every subtype. Setting it replaces the default list; empty leaves nothing out.
     */
    private List<String> exemptTypes = new ArrayList<>(List.of("multipart/*", "application/pdf"));

    public DataSize getMaxRequestBody() {
        return maxRequestBody;
    }

    public void setMaxRequestBody(DataSize maxRequestBody) {
        this.maxRequestBody = maxRequestBody;
    }

    public List<String> getExemptTypes() {
        return exemptTypes;
    }

    public void setExemptTypes(List<String> exemptTypes) {
        this.exemptTypes = exemptTypes;
    }
}
