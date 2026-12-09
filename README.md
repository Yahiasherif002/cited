# cited

[![CI](https://github.com/Yahiasherif002/cited/actions/workflows/ci.yml/badge.svg)](https://github.com/Yahiasherif002/cited/actions/workflows/ci.yml)

A document question-answering backend where every workspace sees only its own data, every answer cites the passages it used, and the assistant cannot change anything without a person confirming it.

Java 21, Quarkus 3, LangChain4j, PostgreSQL 15 with pgvector. Retrieval quality is measured on a public benchmark in CI.

**Status.** Retrieval, workspace isolation, the tool-calling loop, its guardrails, and the benchmark are built and tested. No chat model is wired in: the assistant loop is tested against a scripted model, and `POST /ask` returns 503 until a LangChain4j `ChatModel` bean is added. Reranking is not built. See [Limits](#limits).

## What it does

- **Hybrid search.** BM25 over PostgreSQL full-text vectors and cosine similarity over a pgvector HNSW index, fused with reciprocal rank fusion.
- **Workspace isolation in the database.** PostgreSQL row-level security under a role that cannot bypass it. The application refuses to start if its role can.
- **Tool calling with confirmation.** The assistant can search directly. Tagging or deleting a document only creates a proposal, which an editor must confirm.
- **Prompt injection containment.** Retrieved text is quoted inside a boundary with a random identifier. A proposal made after the model has read retrieved text is marked as tainted, so the reviewer knows a document may have asked for it.
- **Checked citations.** Citation markers in an answer are validated against the passages retrieved in that run. An answer that cites nothing, or cites a source that was not retrieved, is flagged.
- **Traces.** Each question stores its model calls, tool calls, and retrieved sources as JSON.
- **Continuous evaluation.** nDCG@10, Recall@10 and MRR@10 on BEIR SciFact run in CI and fail the build if nDCG@10 drops more than 0.01 below the recorded floor.

## Measured retrieval quality

BEIR SciFact: 5,183 documents (20,907 chunks), 300 test queries, cutoff 10.

| Mode | nDCG@10 | Recall@10 | MRR@10 | Median query |
|---|---|---|---|---|
| Text (BM25) | 0.6666 | 0.7979 | 0.6329 | 120 ms |
| Vector (all-MiniLM-L6-v2, quantized) | 0.6622 | 0.7953 | 0.6254 | 9 ms |
| Hybrid (RRF, k = 60) | 0.7081 | 0.8488 | 0.6728 | 160 ms |

Times include embedding the query. Measured on a laptop (Intel Core i5-13450HX) with PostgreSQL in Docker. The table shows the lowest of four local index builds. Across five builds, including the first CI run, vector nDCG@10 ranged from 0.662 to 0.670 and hybrid from 0.705 to 0.712, because the corpus is inserted in parallel and the HNSW graph depends on insertion order. Text search is deterministic. The CI check allows 0.01 below the recorded floor for that reason. Reproduce with `./mvnw test -Pbenchmark`; the report is written to `target/benchmark.md`.

What measuring changed:

| Change | Text nDCG@10 | Text median query |
|---|---|---|
| PostgreSQL `ts_rank_cd` | 0.4256 | 67 ms |
| BM25 in SQL, one count per query term | 0.6666 | 272 ms |
| BM25 in SQL, single pass | 0.6666 | 110 to 120 ms |

With `ts_rank_cd`, hybrid search scored 0.630, below vector search alone, because the text ranking was dragging the fusion down. PostgreSQL's built-in ranking has no inverse document frequency, so a common word counts as much as a rare one. Replacing it with BM25 raised text search to the level of vector search and made hybrid better than either.

## Design notes

### Isolation

Every table that holds workspace data has a `workspace_id` column and a row-level security policy that compares it with the transaction's `app.workspace_id` setting. `Db.inWorkspace` opens a transaction, sets that value with `set_config(..., true)` so it ends with the transaction, and runs the work. Queries in `Search`, `Library` and `Assistant` contain no workspace filter; the database adds it.

Row-level security does nothing for a superuser, a table owner, or a role with `BYPASSRLS`. So the application connects as `cited_app`, which is none of those, and migrations run as the owner through a separate Flyway login. At startup `Db` checks the connected role and throws if it can bypass row security, so a misconfigured deployment fails instead of serving every workspace's data.

BM25 statistics (document frequencies, average length) are computed through the same policy, so one workspace's vocabulary does not influence or leak into another's ranking.

A composite foreign key also stops a chunk from pointing at another workspace's document. `IsolationTest` covers reads, writes into another workspace, a connection with no workspace set, the role check, and the application role's lack of access to the workspace list.

### What row-level security does to indexes

Three findings from measuring:

1. **HNSW returns too few rows.** The index returns the nearest vectors across all workspaces and the policy filters them afterwards, so a workspace whose rows are not among the nearest gets too few results, or none. `SET LOCAL hnsw.iterative_scan = strict_order` makes pgvector keep scanning until the limit is filled. `IsolationTest` forces the HNSW plan and shows 0 rows without the setting and 5 with it.
2. **The full-text GIN index is never used.** PostgreSQL only lets a leakproof operator run before a security policy, and `@@` is not marked leakproof. The planner falls back to a sequential scan with the policy applied first. The schema therefore has no GIN index, and has a B-tree index on `workspace_id` so that the scan is bounded by the workspace's size, not the table's. For a small workspace in a table of 21,000 chunks this took the text query from 8.1 ms to 0.8 ms.
3. **Wrapping the policy's function in a subquery made vector search slower.** A common recommendation is to write the policy as `workspace_id = (SELECT current_workspace())`, so that the setting is read once per query. It did make a sequential scan cheaper (15.5 ms to 6.3 ms for 20,907 chunks). It also hid the workspace from the planner, which then assumed an average-sized workspace and chose an exact scan over the HNSW index: 40 ms where the plain form takes 7 ms. The schema keeps the plain form. With it the planner picks HNSW for a large workspace and an exact scan through the `workspace_id` index for a small one (0.2 ms for 120 chunks).

### Fusion

Each mode returns up to 100 chunk ids. Reciprocal rank fusion scores a chunk as the sum of `1 / (60 + rank)` over the lists it appears in. It needs only ranks, so BM25 scores and cosine distances never have to be put on one scale.

### Assistant

`Assistant.ask` runs at most four model calls. On each call the model may answer or request tools:

- `search_documents` runs hybrid search and returns numbered sources.
- `tag_document` and `delete_document` insert a row in `proposals` and tell the model that a person must confirm it.

Confirming a proposal is one `UPDATE ... WHERE status = 'pending' RETURNING`, followed by the change in the same transaction. A second confirmation finds nothing pending, so a proposal is applied once. Viewers can ask and read; only editors can add documents or decide proposals.

Tool arguments are validated before use (UUID format, tag pattern, document exists in this workspace). A malformed call returns an error to the model and does not end the run.

## Run

Requires Java 21 and Docker. The passwords in `db/init.sql`, `docker-compose.yml` and the `%dev` settings are for local development only.

```sh
docker compose up -d
./mvnw quarkus:dev
```

In development mode `GET /dev/token?role=editor` returns a token for a seeded workspace. That endpoint does not exist in a production build.

```sh
TOKEN=$(curl -s "localhost:8080/dev/token?role=editor")
curl -s -X POST localhost:8080/documents -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"title": "Returns", "text": "Customers can return an item within 30 days of delivery."}'
curl -s "localhost:8080/search?q=how+long+to+return+an+item" -H "Authorization: Bearer $TOKEN"
```

## API

All endpoints need a JWT with a `workspace` claim and the group `viewer` or `editor`.

| Method and path | Role | Purpose |
|---|---|---|
| `POST /documents` | editor | Add a document; it is chunked, embedded and indexed |
| `GET /search?q=&mode=&limit=` | viewer | Search; `mode` is `text`, `vector` or `hybrid` (default) |
| `POST /ask` | viewer | Ask a question; returns the answer, citations, proposals and a trace id |
| `GET /proposals` | viewer | List pending proposals |
| `POST /proposals/{id}/confirm` | editor | Apply a proposal |
| `POST /proposals/{id}/reject` | editor | Reject a proposal |
| `GET /traces/{id}` | viewer | Read the stored trace of a question |

## Tests

```sh
./mvnw test              # 26 tests against a real PostgreSQL started by Testcontainers
./mvnw test -Pbenchmark  # downloads SciFact (about 3 MB) and evaluates retrieval
```

Set `TESTCONTAINERS_REUSE_ENABLE=true` to keep the test database between runs. The benchmark then skips indexing when the corpus is already loaded.

## Limits

- **No chat model.** The loop, guardrails and citation checks are exercised with a scripted model. They have not been run against a real one, so answer quality is unmeasured.
- **No reranking.** A cross-encoder or model-based reranker would sit after fusion. It is not built.
- **BM25 is computed per query.** It scans the workspace's chunks, about 100 ms for 20,000 chunks. Past roughly 100,000 chunks per workspace it needs a BM25 index extension.
- **Plans depend on the workspace seen at planning time.** A cached plan can be reused for a workspace of a very different size. Results stay correct; timing may not be the best available. This is not measured.
- **Taint is coarse.** Any proposal made after a search in the same run is marked tainted. It informs the reviewer; it does not block anything.
- **Text only.** Documents are added as plain text. There is no file parsing.
- **English only** for full-text search.

## Licence

MIT. The SciFact data is downloaded at test time from the BEIR project, is listed there as CC BY-SA 4.0, and is not part of this repository.
