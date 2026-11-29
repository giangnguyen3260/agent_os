create table mission_knowledge_documents (
    organization_id uuid not null,
    team_id uuid not null,
    mission_id uuid not null,
    document_id uuid not null,
    primary key (organization_id,team_id,mission_id,document_id),
    foreign key (organization_id,team_id,mission_id) references missions(organization_id,team_id,id),
    foreign key (organization_id,document_id) references knowledge_documents(organization_id,id)
);

create index ix_mission_knowledge_by_document
    on mission_knowledge_documents(organization_id,document_id,mission_id);
