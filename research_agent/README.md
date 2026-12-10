# Company Research Agent

## Primitives

- Java 21
- Spring Boot 3.5
- Maven wrapper

## Run

```bash
./mvnw spring-boot:run
```

Health check:

```bash
curl http://localhost:8080/actuator/health
```

## Test

```bash
./mvnw test
```

## Brief contract and persistence

The JSON response contract is defined by the Draft 2020-12 schema at
[`src/main/resources/schema/brief.schema.json`](src/main/resources/schema/brief.schema.json).
It requires the eight fixed research sections and source-backed claims with evidence
quotes and offsets. The Java brief model is validated against this schema before use.

Flyway creates the run, checkpoint, fetched-page, claim, and trace-event tables.
By default, H2 stores data in `~/company-research-agent`. To use PostgreSQL, provide
`DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` environment variables with a PostgreSQL
JDBC URL and credentials.

## THE FLOW

Tavily finds candidate pages → our fetcher retrieves page text → Gemini resolves the company identity from fetched evidence (or returns not found / needs clarification) → Gemini plans section-specific research questions → the research loop ranks and fetches sources, filters wrong-company pages, and records source-backed notes → Gemini extracts atomic claims with quotes checked against stored page text → Groq independently verifies claims → Phase 7 assembles a schema-validated JSON brief and Markdown from the same supported claim set.

Claim verification receives only each claim and its cited cached page passages. It checks
the verifier's supporting quote against that same page, re-verifies a narrowed rewrite once
when a claim is only partially supported, and omits unsupported, contradicted, or unverifiable
claims from the verified result.

## Brief assembly

`BriefAssembler` accepts the identification, research, extraction, verification, limits, and
usage results. It emits all eight sections in the schema-defined order, includes only
`SUPPORTED` claims, and validates the resulting JSON against
[`src/main/resources/schema/brief.schema.json`](src/main/resources/schema/brief.schema.json)
before returning it alongside Markdown rendered from that same brief. Markdown includes
linked numbered citations, a dated source list, conflict groups when they are supplied,
explicit not-found notices, and run and verification statistics. Recent-news claims require
a publication date within the 12 months before the injected run clock; undated and older
items are excluded.

The current identity DTO does not include aliases or a public/private-company classification,
and Phase 5 does not yet produce conflict groups. Assembly does not invent these facts: aliases
remain empty, financial claims appear only when supported by sources, and conflicts are
rendered only when a group is present. If identification is not resolved, assembly returns a
typed status without generating a brief.

## Phase 8 run reliability

`ResearchRunService` now connects identification, research, claim extraction, verification,
and brief assembly. A run stores its original company input and limits, and checkpoints each
completed stage. LLM and search calls also have deterministic request checkpoints; successful
calls are recovered from their trace if the process stops after tracing but before saving the
checkpoint. Existing page caching prevents completed fetches from being repeated.

Every LLM, search, and fetch call is checked against the run's time, token, and cost limits
before the external request. Runs without explicit limits use defaults of 120,000 tokens, $1.00, and 300 seconds. The
default 20% token and cost reserve is withheld from research for extraction, verification,
and assembly. Set current model prices in the existing
`research.tools.pricing.models` configuration to make cost estimates useful. Usage reports
include input/output tokens by model, estimated cost, elapsed time, searches, and page results.

Active runs are marked `INTERRUPTED` at startup. `POST /api/runs` returns `202 Accepted` and
executes on virtual threads. Use `GET /api/runs/{runId}` for status, `GET /api/runs` for recent
runs, and the `/brief.md` or `/brief.json` endpoints to read the stored verified brief.
Runs awaiting identity selection can be resumed with `POST /api/runs/{runId}/clarify`.
`POST /api/runs/{runId}/resume` and `/cancel` handle lifecycle changes. Progress is available
over server-sent events at `/api/runs/{runId}/events`; redacted trace JSON is at
`/api/runs/{runId}/trace`. OpenAPI UI is available at `/swagger-ui.html`.

The static research form and trace viewer are served from `/` and `/trace.html`. For Docker,
copy `.env.example` to `.env`, add provider API keys, and run `docker compose up --build`.
The Compose service stores H2 data in the persistent `research-data` volume. Secrets are read
from `.env` and excluded from the build context.

Provider retries/backoff remain enabled, and a configurable circuit breaker protects LLM
providers; an optional fallback model is not configured.
