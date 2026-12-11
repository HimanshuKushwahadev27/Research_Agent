# Architecture Decisions

## 1. Claim-level verification, not sentence-level

- **Decision:** Verify atomic claims against source passages and keep source/offset metadata per claim.
- **Options rejected:** Verifying whole sections or sentences extracted without a stable claim-to-source link.
- **Why:** The independent and Groq verifiers need one claim and one cited passage; wrong verdicts were then diagnosable per claim. The quote guard and evidence locator provide a stable boundary.
- **Trade-off:** More extraction and verification work, but higher traceability and safer partial brief assembly.

## 2. Own agent loop, not a framework

- **Decision:** Implement the identify/plan/research/extract/verify/assemble loop directly in Java services.
- **Options rejected:** Introducing an agent framework or hosted all-in-one research product.
- **Why:** Existing interfaces, checkpoints, virtual threads, budgets, and trace records keep provider calls and step recovery explicit.
- **Trade-off:** More orchestration code, but control over evidence, retries, termination, and provider call accounting.

## 3. PostgreSQL with Flyway; H2 for local/Compose

- **Decision:** Support PostgreSQL in configuration and use Flyway migrations; the repository currently also supports H2 for local and Docker Compose runs.
- **Options rejected:** Treating H2 as the only durable database or making the migration plan H2-only.
- **Why:** `pom.xml` includes PostgreSQL and Flyway, `application.yml` reads `DB_URL/DB_USERNAME/DB_PASSWORD`, and Compose mounts H2 state. PostgreSQL was the configured production-style database during evaluation.
- **Trade-off:** PostgreSQL remains the deployment choice; H2 is convenient but is not the same durability profile.

## 4. Verbatim evidence quotes with character offsets

- **Decision:** Extracted claims retain a quoted substring and exact start/end offsets from stored page text.
- **Options rejected:** URL-only claims or model-generated summaries with no locatable source passage.
- **Why:** The quote guard and independent judge can reject or report claims that cannot be matched to the cited page. This prevented silent unsupported claims.
- **Trade-off:** Extraction is stricter and some valid claims are dropped, but the brief is less vulnerable to uncited/model-only text.

## 5. Budget reservations and staged call caps

- **Decision:** Reserve token/time for verification and assembly, add extraction reserves, and cap calls per run/stage with a per-model quota latch.
- **Options rejected:** Letting extraction consume the entire run budget or allowing provider calls after a daily-quota result.
- **Why:** Earlier runs exhausted budgets before verification and the judge; staged limits make quota use predictable. Defaults are 70 total calls: identify 6, research 40, extract 12, judge 8.
- **Trade-off:** Less research or claim coverage under limits, but a bounded PARTIAL run instead of silent truncation or provider calls with no budget.
