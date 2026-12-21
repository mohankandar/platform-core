package com.documentplatform.fields.values;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One stored record with its values, as a {@link ValueStore} keeps it. Built by {@link FieldValues}.
 *
 * @param id        the store's own ID of the record
 * @param customer  the customer (key owner) the record belongs to
 * @param ref       the app's record
 * @param identity  the hash of the record's primary value(s), or null when it has none
 * @param envelope  the record envelope ({@code pck1.}) when it has sensitive values, else null
 * @param version   1 when new, one more with each change
 * @param createdAt when it was first written
 * @param updatedAt when it was last written
 * @param values    every value row
 * @param wrapEntity the entity whose own key wraps the envelope, or null for the customer's key (or no envelope)
 * @param wrapVersion the version of that key, or 0 when there is no envelope or the version is not known (a record
 *                    written before the store kept it)
 */
public record StoredRecord(UUID id, UUID customer, RecordRef ref, String identity, String envelope, int version,
                           Instant createdAt, Instant updatedAt, List<StoredValue> values, UUID wrapEntity,
                           int wrapVersion) {

    /** A record whose envelope's key and version are not known. */
    public StoredRecord(UUID id, UUID customer, RecordRef ref, String identity, String envelope, int version,
                        Instant createdAt, Instant updatedAt, List<StoredValue> values) {
        this(id, customer, ref, identity, envelope, version, createdAt, updatedAt, values, null, 0);
    }

    public StoredRecord {
        if (wrapVersion < 0 || envelope == null && (wrapVersion != 0 || wrapEntity != null)) {
            throw new IllegalArgumentException("A record's wrap key and version go with its envelope");
        }
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customer, "customer");
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        values = List.copyOf(values);
        if (version < 1) {
            throw new IllegalArgumentException("A record version is 1 or more");
        }
    }

    /**
     * The same record (same version) with other contents, for {@link ValueStore#replace}. A new envelope's key and
     * version are not known until {@link #withWrapKey}; the same envelope keeps them.
     */
    public StoredRecord with(String identity, String envelope, Instant at, List<StoredValue> values) {
        boolean same = java.util.Objects.equals(envelope, this.envelope);
        return new StoredRecord(id, customer, ref, identity, envelope, version, createdAt, at, values,
                same ? wrapEntity : null, same ? wrapVersion : 0);
    }

    /** The same record with its envelope's key ({@code entity}, null for the customer's) and version. */
    public StoredRecord withWrapKey(UUID entity, int wrapVersion) {
        return new StoredRecord(id, customer, ref, identity, envelope, version, createdAt, updatedAt, values, entity,
                wrapVersion);
    }

    /** The record as stored at the next version. */
    public StoredRecord next() {
        return new StoredRecord(id, customer, ref, identity, envelope, version + 1, createdAt, updatedAt, values,
                wrapEntity, wrapVersion);
    }

    @Override
    public String toString() {
        return "StoredRecord[" + ref + ", version " + version + ", " + values.size() + " values]";
    }
}
