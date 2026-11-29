create table knowledge_documents (
    organization_id uuid not null references organizations(id),
    id uuid not null,
    revision integer not null check (revision > 0),
    archived boolean not null default false,
    primary key (organization_id,id)
);

create table knowledge_document_versions (
    organization_id uuid not null,
    document_id uuid not null,
    revision integer not null check (revision > 0),
    title varchar(200) not null check (length(trim(title)) > 0),
    format varchar(12) not null check (format in ('TEXT','MARKDOWN')),
    content text not null check (char_length(content) between 1 and 32000),
    actor_id uuid not null references human_accounts(id),
    created_at timestamptz not null default current_timestamp,
    primary key (organization_id,document_id,revision),
    foreign key (organization_id,document_id) references knowledge_documents(organization_id,id)
);

create index ix_knowledge_documents_archived on knowledge_documents(organization_id,archived,id);
