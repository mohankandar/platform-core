package com.documentplatform.syslog;

import java.time.Instant;

/**
 * Where one destination stands, for checks, meters and the app's own screens.
 *
 * @param name          the destination's name
 * @param connected     whether a connection is open now
 * @param buffered      events waiting
 * @param capacity      the buffer's size
 * @param sent          events written since start
 * @param dropped       events lost since start (buffer full, stopped, or a failed datagram)
 * @param refused       events refused as invalid since start (never sent anywhere)
 * @param lastCode      the code of the last failure, or null when none yet
 * @param lastDroppedAt when an event was last dropped, or null
 */
public record DestinationStatus(String name, boolean connected, int buffered, int capacity, long sent, long dropped,
                                long refused, SyslogCode lastCode, Instant lastDroppedAt) {
}
