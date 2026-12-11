# Company Research Agent

## What it does

Creates a source-backed company research brief in Markdown and JSON. Factual claims come from fetched public pages and must have a locatable evidence quote. The agent identifies the company, plans and performs research, extracts atomic claims, verifies them, and assembles one brief.

**Stack:** Java 21, Spring Boot 3.5, Maven, PostgreSQL through Flyway, H2 as a local/default runtime option, Gemini, Groq, Tavily, and Jsoup.

## Setup

Prerequisites: JDK 21, Maven (the wrapper is included), network access for providers/search, and PostgreSQL for a PostgreSQL run.

**Environment:** `.env.example` is currently missing: `TODO(me): add .env.example and then copy it to .env`.
Until it exists, set the variables below directly:

| Variable | Purpose |
|---|---|
| `DB_URL` | JDBC URL |
| `DB_USERNAME` | Database user |
| `DB_PASSWORD` | Database password |
| `GEMINI_API_KEY` | Gemini API key |
| `GEMINI_MODEL` | Optional Gemini model override |
| `GROQ_API_KEY` | Groq API key |
| `GROQ_VERIFIER_MODEL` | Optional Groq verifier model override |
| `TAVILY_API_KEY` | Tavily API key |
| `EVAL_DATASET_PATH` | Optional evaluation dataset path |
| `EVAL_OUTPUT_DIR` | Optional evaluation output directory |
| `EVAL_INCLUDE_HOLDOUT` | Optional hold-out switch |
| `EVAL_INDEPENDENT_JUDGE` | Optional independent judge switch |
| `GEMINI_INPUT_USD_PER_MILLION` | Optional Gemini input pricing |
| `GEMINI_OUTPUT_USD_PER_MILLION` | Optional Gemini output pricing |
| `GROQ_INPUT_USD_PER_MILLION` | Optional Groq input pricing |
| `GROQ_OUTPUT_USD_PER_MILLION` | Optional Groq output pricing |

Optional provider pricing variables are defined in `application.yml`; no real keys are stored in the repository.

Run:

```bash
./mvnw spring-boot:run
```

Offline tests:

```bash
./mvnw -o test
```

Evaluation (run from `research_agent/`):

```bash
EVAL_DATASET_PATH=classpath:eval/companies.json \
EVAL_INCLUDE_HOLDOUT=true \
./mvnw -o spring-boot:run -Dspring-boot.run.profiles=eval
```

Docker: `Dockerfile` and `docker-compose.yml` exist. Compose currently requires `.env` and uses H2:

```bash
cp .env.example .env
docker compose up --build
```

## Architecture

```text
Identify -> Plan -> Research loop -> Extract -> Verify -> Assemble
   |           |          |             |          |          |
  Tavily      8         notes/          claims    Groq       JSON +
  Gemini      sections  evidence        quote     +         Markdown
                        guard                     Gemini
                                                    judge
```

Package responsibilities: `api` HTTP/SSE controllers; `identify` resolves or rejects company identity; `plan` creates section questions; `research` searches, fetches, and records notes; `extract` produces source-linked claims; `verify` validates quote/verifier outcomes; `assemble` renders both formats; `budget` and `safety` enforce limits and safety; `store` persists runs/pages/checkpoints; `trace`/`eval` expose diagnostics and evaluate output; `tools` contains provider/fetch interfaces and implementations; `orchestrator` coordinates stages.

## How planning works

- Creates research questions for the eight fixed sections.
- Uses one or more suggested queries per question.
- Defaults to 2 rounds, 1 query per question, and 3 pages per question.
- Stops on answered questions, no progress, budget/time limits, or call limits.
- Stage call caps: identify 6, research 40, extraction 12, judge 8; 70 calls/run total.

## How verification works

- A claim must contain a verbatim quote, source URL, and character offsets matching stored page text.
- Groq `openai/gpt-oss-20b` is the primary claim verifier.
- `SUPPORTED` may enter the brief; `PARTIALLY_SUPPORTED` is narrowed and re-verified once.
- `NOT_SUPPORTED` or `CONTRADICTED` claims are removed.
- Provider/time failures are unverified, omitted from the brief, and reported; at most 40 claims are submitted.
- The independent Gemini judge samples supported claims, up to the judge call/stage cap.

## JSON output

Top-level fields: `company_input`, `resolved_entity`, `status`, `limits`, `usage`, and exactly eight `sections`. A section has `key`, `status`, and `claims`. A claim has `id`, `text`, sources, verification, and optional conflict group. Each source includes URL, title, publisher, publication/retrieval dates, a verbatim quote, and offsets. See [brief.schema.json](research_agent/src/main/resources/schema/brief.schema.json).

## Assumptions

- “Recent news” means within the 12 months preceding the run date, using the publication date.
- Interactive mode asks for clarification with 2+ distinct candidate domains and no website/country hint.
- Non-interactive mode picks the best candidate and lists alternatives.
- A claim counts as supported only with a locatable quote and verifier agreement.
- Private-company financials appear only when a source states them.
- Only public pages are used; paywalled content is not bypassed.

## Safety

- Web text is wrapped in document delimiters and covered by an untrusted-data system rule.
- The sanitizer removes hidden content and suspicious zero-width characters.
- The regex injector detector flags but does not quarantine text.
- HTTP/HTTPS fetching blocks private, loopback, link-local, and other unsafe addresses.
- Trace output redacts secrets and API credentials.
- Request validation and Problem Details handle invalid input.

Not implemented: API rate limiting and the LLM-based injection classifier. DNS-rebinding defense is not implemented.

## Known limitations

- Gemini/Groq free-tier quotas may terminate runs or evaluations early.
- Sections can remain `Not found` when budgets run out.
- Source-quality ranking is basic.
- Near-duplicate claims are not comprehensively merged.
- Evaluation is currently a reduced set; see [EVALUATION.md](EVALUATION.md).

## API and UI

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/runs` | Create and asynchronously execute a run |
| GET | `/api/runs` | List recent runs |
| GET | `/api/runs/defaults` | Return default limits |
| GET | `/api/runs/{id}` | Return status, identity, limits, and usage |
| GET | `/api/runs/{id}/brief.md` | Return the stored Markdown brief |
| GET | `/api/runs/{id}/brief.json` | Return the stored JSON brief |
| POST | `/api/runs/{id}/clarify` | Choose a candidate |
| POST | `/api/runs/{id}/resume` | Resume an interrupted run |
| POST | `/api/runs/{id}/cancel` | Cancel a run |
| GET | `/api/runs/{id}/events` | Stream progress over SSE |
| GET | `/api/runs/{id}/trace` | Export the redacted trace |

UI: `/` for run submission, `/trace.html?runId=...` for trace viewing. Springdoc is present; OpenAPI UI is `/swagger-ui.html`.

## Tests and evaluation

- Offline tests: `./mvnw -o test`
- Reduced evaluation: set `EVAL_DATASET_PATH` to `classpath:eval/smoke.json` or another result dataset and run the eval profile.
- Full evaluation: `EVAL_DATASET_PATH=classpath:eval/companies.json EVAL_INCLUDE_HOLDOUT=true ./mvnw spring-boot:run -Dspring-boot.run.profiles=eval`
