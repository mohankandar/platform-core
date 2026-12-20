package com.documentplatform.web.spring;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The checked {@code platform.web.*} settings; every problem is listed at once. */
record WebSettings(long maxRequestBody, List<String> exemptTypes) {

    private static final String TOKEN = "[a-z0-9][a-z0-9!#$&^_.+-]*";
    private static final Pattern TYPE = Pattern.compile(TOKEN + "/(" + TOKEN + "|\\*)");

    static WebSettings from(WebProperties properties) {
        List<String> problems = new ArrayList<>();
        long limit = properties.getMaxRequestBody() == null ? 0 : properties.getMaxRequestBody().toBytes();
        if (limit < 1) problems.add(WebProperties.PREFIX + ".max-request-body must be at least one byte (for example 2MB)");
        List<String> types = new ArrayList<>();
        List<String> given = properties.getExemptTypes() == null ? List.of() : properties.getExemptTypes();
        for (int i = 0; i < given.size(); i++) {
            String type = given.get(i) == null ? "" : given.get(i).strip().toLowerCase(Locale.ROOT);
            if (TYPE.matcher(type).matches()) {
                types.add(type);
            } else {
                problems.add(WebProperties.PREFIX + ".exempt-types[" + i + "] is not a content type: write type/subtype,"
                        + " or type/* for every subtype (*/* is not allowed)");
            }
        }
        if (!problems.isEmpty()) throw new WebConfigException(problems);
        return new WebSettings(limit, List.copyOf(types));
    }
}
