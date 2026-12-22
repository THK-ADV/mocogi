# mocogi

mocogi is the backend of [MATE](https://mate.gm.th-koeln.de/) at F10, TH Köln. It is built on module descriptions that live in a Git repository, which is the single source of truth for all downstream data. On top of that, mocogi creates module catalogs and exam lists and schedules courses, campus events and exams. Each of them is described per study program and its examination regulation (*PO*).

The frontend is [modules](https://github.com/THK-ADV/modules).

## Architecture

- GitLab: source of truth for module descriptions (Markdown with `v1s` front matter, see [docs/module-yaml-spec.md](docs/module-yaml-spec.md))
- Postgres: cache of module data, plus data owned by mocogi
- Keycloak: authentication via OIDC/JWT
- Pandoc + LaTeX: PDF generation for module catalogs and exam lists

Changes to module descriptions are performed as Git operations. GitLab reports them back to mocogi via webhooks, so the module data in Postgres is only a cache. mocogi enriches it with module drafts, reviews and permissions to manage module data end to end.

```mermaid
flowchart TB
  A[edit in frontend] --> B[draft in DB]
  B --> C[commit to module branch]
  C --> D{MR into preview}
  D -->|auto approved| F[merge into preview]
  D -->|review required| E[review by PAV/SGL]
  E -->|all approved| F
  E -->|rejected, MR closed| B
  F --> G[merge preview into main]
  G --> H[push_main webhook]
  H --> I[parse + validate]
  I --> J[update DB]
```

`preview` holds the current working state, `main` the released state. Each draft is committed to its own branch, named after the module ID and created from `preview`. MRs labeled `auto approved` are merged right away, while `review required` waits for approval by the reviewers derived from `moduleKeysToReview`. GitLab notifies mocogi via three webhooks: `merge` tracks the MR lifecycle, `push_preview` syncs the local preview branch and `push_main` parses, validates and caches the modules.

Scheduling data (courses, bookings, exams, campus events) is not stored in Git. It is owned by mocogi and managed only in Postgres.

## API docs

Full API docs: https://mate.gm.th-koeln.de/api/docs/

The spec lives in [docs/openapi.yaml](docs/openapi.yaml) (OpenAPI 3.1) and is rendered by Scalar via [docs/index.html](docs/index.html). Update the spec together with `conf/routes`.

## Development

`sbt check` checks formatting, unused code and all tests. CI runs the same command and must pass before merging. `sbt format` fixes the formatting.

Both need:

- a GitHub token with `read:packages` for [nebulak](https://github.com/THK-ADV/nebulak), either as `GITHUB_TOKEN` or in `~/.sbt/.credentials`:

  ```properties
  realm=GitHub Package Registry
  host=maven.pkg.github.com
  user=<GitHub user>
  password=<token>
  ```

- [pgFormatter](https://github.com/darold/pgFormatter) 5.7 or later as `pg_format` on the `PATH`

Database tests (`sbt it/test`) run on an embedded Postgres, which is built from the evolutions, `conf/sql` and `test/database/reference-data.sql`. Snapshot tests compare against production data and are canceled without it:

```bash
./scripts/sync-test-db-from-prod.sh
export TEST_JDBC_URL=jdbc:postgresql://localhost:5432/mocogi_test
sbt it/test                                 # all suites
sbt "it/testOnly database.YourSpec"         # a single suite
UPDATE_SNAPSHOTS=1 sbt it/test              # after intentional SQL or output changes
```

Expected snapshots live in `test/resources/database/expected/` (gitignored).
