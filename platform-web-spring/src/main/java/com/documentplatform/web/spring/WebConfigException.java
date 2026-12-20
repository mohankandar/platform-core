package com.documentplatform.web.spring;

import java.util.List;

/** The web settings are not usable; every problem is listed. */
public final class WebConfigException extends RuntimeException implements com.documentplatform.errors.HasPlatformCode {

    private final List<String> problems;

    public WebConfigException(List<String> problems) {
        super(WebSettingsCode.WEB_SETTINGS_INVALID.name() + ": the web settings are not valid: " + String.join("; ", problems),
                null, false, true);
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }

    /** The code, for monitoring, the failure analyzer and the app's error handler. */
    @Override
    public com.documentplatform.errors.PlatformCode platformCode() {
        return WebSettingsCode.WEB_SETTINGS_INVALID;
    }
}
