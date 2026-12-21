package com.documentplatform.web.spring;

/**
 * The start-up refusal of the shared web wiring: a {@code platform.web.*} setting is not valid. The exception carrying
 * it implements {@code HasPlatformCode}; its message lists every problem, each naming the setting.
 */
public enum WebSettingsCode implements com.documentplatform.errors.PlatformCode {
    /** A setting is not valid (the message lists every problem). */
    WEB_SETTINGS_INVALID
}
