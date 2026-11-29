create table memory_retention_policies (
    organization_id uuid primary key references organizations(id),
    archived_days integer check (archived_days between 1 and 3650),
    revision bigint not null check (revision > 0),
    updated_by uuid not null references human_accounts(id),
    updated_at timestamptz not null default current_timestamp
);

create index ix_memory_entries_archived on memory_entries(organization_id,archived,id);
