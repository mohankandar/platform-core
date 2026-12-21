-- platform-identity schema, version 7. Run by the app's schema step like the earlier versions, as the schema owner.
-- No new rights: the new column is computed by the database, the app's user never writes it.

update idn_schema_version set version = 7;

-- One customer per login connection key: no two ACTIVE connections for a product may have the same provider ID, API
-- audience and issuer, compared with the scheme and host in lower case, without the default port and without
-- trailing slashes (the path keeps its case). Sign-in still matches the token's issuer exactly; this form is used only
-- to refuse a second customer on an issuer written differently.
create function idn_issuer_key(issuer text) returns text language sql immutable strict parallel safe as $$
    select case
        when issuer ~ '^[A-Za-z][A-Za-z0-9+.-]*://' then
            lower(substring(issuer from '^([A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*))'))
            || case
                   when substring(issuer from '^[A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*):([0-9]+)') is null
                       then ''
                   when lower(substring(issuer from '^([A-Za-z][A-Za-z0-9+.-]*)://')) = 'https'
                       and substring(issuer from '^[A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*):([0-9]+)') = '443'
                       then ''
                   when lower(substring(issuer from '^([A-Za-z][A-Za-z0-9+.-]*)://')) = 'http'
                       and substring(issuer from '^[A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*):([0-9]+)') = '80'
                       then ''
                   else ':' || substring(issuer from '^[A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*):([0-9]+)')
               end
            || rtrim(coalesce(substring(issuer from
                   '^[A-Za-z][A-Za-z0-9+.-]*://(?:\[[^]]*\]|[^/:?#]*)(?::[0-9]+)?([^?#]*)'), ''), '/')
        else issuer
    end
$$;

-- As every function of this schema (version 5): pg_catalog and this schema only, pg_temp last.
do $$
begin
    execute pg_catalog.format('alter function idn_issuer_key(text) set search_path = pg_catalog, %I, pg_temp',
        current_schema());
end
$$;

-- The one place the rule is written: the column below, the stores' check and their lock all use this function.
alter table idn_login_connection add column issuer_key text generated always as (idn_issuer_key(issuer_uri)) stored;

-- Keys that more than one customer already has ACTIVE stop the step here: nothing is changed and no customer is
-- picked. Give each such customer its own connection (its own API audience or issuer), then run the step again.
do $$
declare
    shared integer;
begin
    select count(*) into shared from (
        select 1 from idn_login_connection where status = 'ACTIVE'
        group by product_code, provider_id, issuer_key, api_audience having count(distinct tenant_id) > 1) k;
    if shared > 0 then
        raise exception 'identity schema version 7: % login connection key(s) are ACTIVE for more than one customer '
            '(same product, provider, issuer and API audience). Nothing was changed. Give each customer its own login '
            'connection (its own API audience or issuer), then run the identity schema step again; the release notes '
            'of 1.4.1 have the query that lists them.', shared
            using errcode = 'unique_violation';
    end if;
end $$;

create unique index idn_login_connection_one_key on idn_login_connection (product_code, provider_id, issuer_key, api_audience)
    where status = 'ACTIVE';
