create table knowledge_source_sync (
    organization_id uuid not null,
    document_id uuid not null,
    generation uuid not null,
    source_url varchar(2048) not null,
    actor_id uuid not null references human_accounts(id),
    actor_credential_version bigint not null,
    document_revision integer not null check (document_revision > 0),
    status varchar(16) not null check (status in ('ACTIVE','ERROR','PAUSED')),
    next_check timestamptz not null,
    primary key (organization_id,document_id),
    foreign key (organization_id,document_id) references knowledge_documents(organization_id,id)
);

create index ix_knowledge_source_sync_due on knowledge_source_sync(status,next_check);
