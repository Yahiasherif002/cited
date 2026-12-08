INSERT INTO workspaces (id, name)
VALUES ('00000000-0000-0000-0000-000000000001', 'Development workspace')
ON CONFLICT (id) DO NOTHING;
