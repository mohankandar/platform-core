package com.documentplatform.monitoring.spring;

import com.documentplatform.errors.PlatformCode;

/** The metrics export's notices. Texts in {@code MetricsCode.codes.properties}. */
public enum MetricsCode implements PlatformCode {
    MON_METRIC_TAG_DENIED,
    MON_METRIC_TAG_INVALID,
    MON_METRIC_TAGS_LIMITED,
    MON_METRICS_ON_APP_PORT,
    MON_METRICS_PUSH_FAILED
}
