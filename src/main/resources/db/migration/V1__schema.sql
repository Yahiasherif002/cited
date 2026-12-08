CREATE EXTENSION IF NOT EXISTS vector;

CREATE FUNCTION current_workspace() RETURNS uuid
    LANGUAGE sql STABLE
    AS $$ SELECT NULLIF(current_setting('app.workspace_id', true), '')::uuid $$;

CREATE TABLE workspaces (
    id   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name text NOT NULL
);

CREATE TABLE documents (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id uuid NOT NULL DEFAULT current_workspace() REFERENCES workspaces (id),
    title        text NOT NULL,
    tags         text[] NOT NULL DEFAULT '{}',
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, workspace_id)
);

CREATE TABLE chunks (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id uuid NOT NULL DEFAULT current_workspace(),
    document_id  uuid NOT NULL,
    position     int NOT NULL,
    content      text NOT NULL,
    embedding    vector(384) NOT NULL,
    tsv          tsvector GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
    FOREIGN KEY (document_id, workspace_id) REFERENCES documents (id, workspace_id) ON DELETE CASCADE
);

CREATE INDEX chunks_embedding ON chunks USING hnsw (embedding vector_cosine_ops);
CREATE INDEX chunks_workspace ON chunks (workspace_id);
CREATE INDEX chunks_document ON chunks (document_id);

CREATE TABLE proposals (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id uuid NOT NULL DEFAULT current_workspace() REFERENCES workspaces (id),
    tool         text NOT NULL,
    arguments    jsonb NOT NULL,
    summary      text NOT NULL,
    tainted      boolean NOT NULL,
    status       text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'confirmed', 'rejected')),
    proposed_by  text NOT NULL,
    decided_by   text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    decided_at   timestamptz
);

CREATE TABLE traces (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id uuid NOT NULL DEFAULT current_workspace() REFERENCES workspaces (id),
    asked_by     text NOT NULL,
    question     text NOT NULL,
    detail       jsonb NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE chunks ENABLE ROW LEVEL SECURITY;
ALTER TABLE proposals ENABLE ROW LEVEL SECURITY;
ALTER TABLE traces ENABLE ROW LEVEL SECURITY;

CREATE POLICY workspace_only ON documents USING (workspace_id = current_workspace());
CREATE POLICY workspace_only ON chunks USING (workspace_id = current_workspace());
CREATE POLICY workspace_only ON proposals USING (workspace_id = current_workspace());
CREATE POLICY workspace_only ON traces USING (workspace_id = current_workspace());

GRANT SELECT, INSERT, UPDATE, DELETE ON documents, chunks, proposals TO cited_app;
GRANT SELECT, INSERT ON traces TO cited_app;
