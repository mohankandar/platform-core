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
 * platform.web.max-file-body=100MB                           # a body of a file type; the endpoint sets its own, smaller
 * platform.web.exempt-types=multipart/*,application/pdf      # the file types
 * </pre>
 */
@ConfigurationProperties(prefix = WebProperties.PREFIX)
public class WebProperties {

    public static final String PREFIX = "platform.web";

    /** The largest request body that is not a file; at least one byte. */
    private DataSize maxRequestBody = DataSize.ofMegabytes(2);
    /**
     * The largest body of a file type. The caller chooses the content type, so a file type is never unlimited; an
     * endpoint for files sets its own, smaller limit. At least {@code max-request-body}.
     */
    private DataSize maxFileBody = DataSize.ofMegabytes(100);
    /**
     * The content types that are files, limited by {@code max-file-body}: {@code type/subtype}, or {@code type/*} for
     * every subtype (never &#42;/&#42;, {@code application/*} or {@code text/*}, which would take in JSON and plain
     * text). Setting it replaces the default list; empty makes no type a file.
     */
    private List<String> exemptTypes = new ArrayList<>(List.of("multipart/*", "application/pdf"));

    public DataSize getMaxRequestBody() {
        return maxRequestBody;
    }

    public void setMaxRequestBody(DataSize maxRequestBody) {
        this.maxRequestBody = maxRequestBody;
    }

    public DataSize getMaxFileBody() {
        return maxFileBody;
    }

    public void setMaxFileBody(DataSize maxFileBody) {
        this.maxFileBody = maxFileBody;
    }

    public List<String> getExemptTypes() {
        return exemptTypes;
    }

    public void setExemptTypes(List<String> exemptTypes) {
        this.exemptTypes = exemptTypes;
    }
}
