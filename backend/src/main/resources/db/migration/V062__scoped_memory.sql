create table memory_entries (
    organization_id uuid not null references organizations(id),
    id uuid not null,
    scope varchar(20) not null,
    team_id uuid,
    mission_id uuid,
    task_id uuid,
    agent_id uuid,
    revision bigint not null check (revision > 0),
    archived boolean not null default false,
    primary key (organization_id,id),
    foreign key (organization_id,team_id) references teams(organization_id,id),
    foreign key (organization_id,team_id,mission_id) references missions(organization_id,team_id,id),
    foreign key (organization_id,team_id,mission_id,task_id) references tasks(organization_id,team_id,mission_id,id),
    foreign key (organization_id,team_id,agent_id) references agents(organization_id,team_id,id),
    check (
        (scope='ORGANIZATION' and team_id is null and mission_id is null and task_id is null and agent_id is null)
        or (scope='TEAM' and team_id is not null and mission_id is null and task_id is null and agent_id is null)
        or (scope='MISSION' and team_id is not null and mission_id is not null and task_id is null and agent_id is null)
        or (scope='TASK' and team_id is not null and mission_id is not null and task_id is not null and agent_id is null)
        or (scope='AGENT' and team_id is not null and mission_id is null and task_id is null and agent_id is not null)
    )
);

create table memory_entry_versions (
    organization_id uuid not null,
    memory_id uuid not null,
    revision bigint not null check (revision > 0),
    content varchar(8000) not null check (length(trim(content)) > 0),
    actor_id uuid not null references human_accounts(id),
    created_at timestamptz not null default current_timestamp,
    primary key (organization_id,memory_id,revision),
    foreign key (organization_id,memory_id) references memory_entries(organization_id,id)
);

create index ix_memory_entries_scope on memory_entries(organization_id,scope,id);
