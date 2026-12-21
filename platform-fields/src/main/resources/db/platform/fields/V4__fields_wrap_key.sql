-- platform-fields schema, version 4 (1.4.0). Run by the app's schema step like versions 1 to 3, as the schema owner,
-- after version 3. No new rights for the app's database user.
--
-- Beside each record envelope: which key wraps it (wrap_entity, null for the customer's own key) and that key's
-- version (wrap_version), written by the app in the same statement as the envelope. The daily key versions check and
-- the raise of a key's lowest version count records per key and version from them, without opening any envelope.
-- Records written before keep wrap_version null and count as "version not known" until the app's rewrap records it;
-- nothing here can fill them, because the version sits inside the envelope.

update fld_schema_version set version = 4, installed_at = now();

alter table fld_record add column wrap_entity uuid;
alter table fld_record add column wrap_version integer;

alter table fld_record add constraint fld_record_wrap check (
    (wrap_version is null or wrap_version >= 1)
    and (envelope is not null or (wrap_entity is null and wrap_version is null)));

create index fld_record_wrap_key on fld_record (customer_id, wrap_entity, wrap_version) where envelope is not null;
