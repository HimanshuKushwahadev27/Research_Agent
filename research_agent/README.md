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

Tavily finds candidate pages → our fetcher retrieves page text → Gemini resolves the company identity from fetched evidence (or returns not found / needs clarification) → Gemini plans section-specific research questions → the research loop ranks and fetches sources, filters wrong-company pages, and records source-backed notes → Gemini extracts atomic claims with quotes checked against stored page text → Groq independently verifies claims → only verified claims go into the brief.
