create table workspace_skills (
  organization_id uuid not null references organizations(id),
  id uuid not null,
  name varchar(120) not null,
  revision integer not null check (revision > 0),
  primary key (organization_id,id)
);

create table workspace_skill_versions (
  organization_id uuid not null,
  skill_id uuid not null,
  revision integer not null check (revision > 0),
  instructions varchar(12000) not null,
  primary key (organization_id,skill_id,revision),
  foreign key (organization_id,skill_id) references workspace_skills(organization_id,id)
);

create table agent_skill_assignments (
  organization_id uuid not null,
  agent_id uuid not null,
  skill_id uuid not null,
  revision integer not null,
  primary key (organization_id,agent_id,skill_id),
  foreign key (organization_id,agent_id) references agents(organization_id,id),
  foreign key (organization_id,skill_id,revision)
    references workspace_skill_versions(organization_id,skill_id,revision)
);
