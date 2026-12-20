package com.documentplatform.web.spring;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The checked {@code platform.web.*} settings; every problem is listed at once. */
record WebSettings(long maxRequestBody, long maxFileBody, List<String> exemptTypes) {

    private static final String TOKEN = "[a-z0-9][a-z0-9!#$&^_.+-]*";
    private static final Pattern TYPE = Pattern.compile(TOKEN + "/(" + TOKEN + "|\\*)");
    /** Wildcards that would make JSON or plain text a file. */
    private static final List<String> TOO_WIDE = List.of("application/*", "text/*");

    static WebSettings from(WebProperties properties) {
        List<String> problems = new ArrayList<>();
        long limit = properties.getMaxRequestBody() == null ? 0 : properties.getMaxRequestBody().toBytes();
        if (limit < 1) problems.add(WebProperties.PREFIX + ".max-request-body must be at least one byte (for example 2MB)");
        long fileLimit = properties.getMaxFileBody() == null ? 0 : properties.getMaxFileBody().toBytes();
        if (fileLimit < Math.max(1, limit)) {
            problems.add(WebProperties.PREFIX + ".max-file-body must be at least max-request-body (for example 100MB)");
        }
        List<String> types = new ArrayList<>();
        List<String> given = properties.getExemptTypes() == null ? List.of() : properties.getExemptTypes();
        for (int i = 0; i < given.size(); i++) {
            String type = given.get(i) == null ? "" : given.get(i).strip().toLowerCase(Locale.ROOT);
            if (TOO_WIDE.contains(type)) {
                problems.add(WebProperties.PREFIX + ".exempt-types[" + i + "] (" + type + ") would make JSON or plain"
                        + " text a file: name the file types one by one");
            } else if (TYPE.matcher(type).matches()) {
                types.add(type);
            } else {
                problems.add(WebProperties.PREFIX + ".exempt-types[" + i + "] is not a content type: write type/subtype,"
                        + " or type/* for every subtype (*/* is not allowed)");
            }
        }
        if (!problems.isEmpty()) throw new WebConfigException(problems);
        return new WebSettings(limit, fileLimit, List.copyOf(types));
    }
}
