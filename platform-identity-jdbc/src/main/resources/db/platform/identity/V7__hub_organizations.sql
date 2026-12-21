-- platform-identity schema, version 7 (1.4.0, design note sign-in item 4). Run by the app's schema step like the
-- earlier versions, as the schema owner, after version 6.
--
-- The product's registry of login-hub organizations, for an installation whose one login system is a login hub: the
-- hub names the person's organization in the token, and this table says which customer that organization is, or that
-- it is the platform staff's. Every customer behind the hub shares one connection key, so admission decides the
-- customer from this table first (CustomerFirstAdmission). Written by the setup command; the app's database user needs
-- SELECT only on it (no INSERT, UPDATE or DELETE). Aliases exactly as the hub sends them; never a token, claim or
-- secret.

update idn_schema_version set version = 7;

create table idn_hub_organization (
    product_code       text        not null check (product_code ~ '^[A-Z][A-Z0-9_]{1,31}$'),
    issuer_uri         text        not null check (length(issuer_uri) between 1 and 2000),
    organization_alias text        not null check (length(organization_alias) between 1 and 200
                                       and organization_alias !~ '^\s*$'),
    tenant_id          text        not null references idn_customer (tenant_id),
    kind               text        not null check (kind in ('CUSTOMER', 'STAFF')),
    created_at         timestamptz not null default now(),
    primary key (product_code, issuer_uri, organization_alias)
);

-- One staff organization per product and hub.
create unique index idn_hub_organization_one_staff on idn_hub_organization (product_code, issuer_uri)
    where kind = 'STAFF';
