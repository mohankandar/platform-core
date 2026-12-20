package com.documentplatform.syslog;

/** How messages are separated on a stream (RFC 6587). */
public enum Framing {
    /** The message's length in octets, a space, then the message (RFC 5425 and 6587 octet counting). */
    OCTET_COUNTING,
    /** The message, then a line feed: only for old collectors over plain TCP. */
    LF
}
