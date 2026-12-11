# Evaluation Report

## Evaluation Scope

The live evaluation was deliberately kept short and concise: a reduced set, not the full 18-company dataset. This was necessary because of the Gemini free-tier limits (500 requests/day and 15 RPM), Groq limits for `openai/gpt-oss-20b` (30 RPM, 1K RPD, 8K TPM, 200K TPD), and the project deadline.

### Companies actually run

| Split | Companies actually run |
|---|---|
| Tuning set | `apollo-interactive` — Apollo; `fake-kestrel` — Kestrel Quantum Widgets Pvt Ltd |
| Hold-out | None |

The evidence for the two live runs is [results.json](eval-results/results.json), [results.csv](eval-results/results.csv), and [summary.md](eval-results/summary.md).

### Companies not run

The remaining 16 of the 18 companies in [companies.json](src/main/resources/eval/companies.json) were not run:

- Infosys Limited, NVIDIA Corporation, HDFC Bank, Razorpay, Zerodha, Postman
- Frappe Technologies, Fyle, Tuple
- Mercury
- VMware, HashiCorp
- Tata Consultancy Services, BrowserStack, Aurora, Vespera Hyperloop Dynamics Ltd

The dataset categories test:

- **Large listed / Indian startups:** breadth of public filings, financials, leadership, and news.
- **Small niche:** honest partial/not-found behavior for thin or private sources.
- **Ambiguous names:** clarification or best-candidate selection.
- **Acquired or renamed:** ownership/acquisition and post-acquisition identity.
- **Non-existent:** no brief and `NOT_FOUND`.
- **Hold-outs:** unseen final verification for one company in each category.

The full 18-company dataset remains in `src/main/resources/eval/companies.json`. Once quota allows, rerun it from `research_agent/` with:

```bash
EVAL_DATASET_PATH=classpath:eval/companies.json \
EVAL_INCLUDE_HOLDOUT=true \
EVAL_OUTPUT_DIR=eval-results \
./mvnw spring-boot:run -Dspring-boot.run.profiles=eval
```

For tuning-only runs, set `EVAL_INCLUDE_HOLDOUT=false`. The independent judge can be enabled or disabled with `EVAL_INDEPENDENT_JUDGE=true|false`.

With only two cases, percentages are small-sample indicators, not statistically meaningful rates. Counts are reported alongside every percentage. Independent judging sampled claims rather than checking every claim; the stage cap is 8 calls. The latest NVIDIA result reported 7/7 claims checked and 32 not checked; the recent reduced run checked 0 claims.

## Metric Definitions

| Metric | Definition |
|---|---|
| Outcome match | Actual run state matches the expected outcome in [companies.json](src/main/resources/eval/companies.json). |
| Supported claim share | `SUPPORTED / checked claims` by the independent judge; unchecked or missing-passage claims are not silently unsupported. |
| NOT_FOUND accuracy | Correct non-existent-company cases / non-existent cases. |
| Disambiguation accuracy | Cases requiring clarification or alternate-candidate handling that match the expected behavior. |
| Failed-page rate | `pages_failed / (pages_fetched + pages_failed)`; every outcome other than `OK` counts as failed. |
| Section coverage | Covered sections / 8; only briefs that were produced contribute to the brief-average. |

## Recent reduced-run results

| ID | Actual state | Outcome | Judge | Coverage | Failed-page rate | Time |
|---|---|---|---:|---:|---:|---:|
| `apollo-interactive` | `AWAITING_USER` | PASS | 0/0 checked | 0/8 (0.0%) | 90.0% (9/10) | 16.239s |
| `fake-kestrel` | `NOT_FOUND` | PASS | 0/0 checked | 0/8 (0.0%) | 28.6% (2/7) | 7.628s |

Overall: 2/2 expected outcomes matched, 1/1 NOT_FOUND correct, 1/1 disambiguation correct, 11/17 fetches failed (64.7%). No briefs produced, so average cost and average time/coverage per brief are both over a brief count of N=0. `0/0 checked` means no claims were available to judge.

## Manual Review

| Company | Claims checked | Correct | Precision | Errors found |
|---|---:|---:|---:|---|
| TODO(me): company | TODO(me): count | TODO(me): count | TODO(me): percentage | TODO(me): citation, number, date, or scope |

## Failure Analysis

### 1. 404 on every Gemini call

- **Symptom:** Before the fix, 0 claims were produced across the cases: Gemini console showed 8× 404 and 1× 503, with 0 output tokens.
- **Root cause:** `gemini-2.5-flash` had been retired for new users, and a stale `GEMINI_MODEL` shell variable overrode `.env`.
- **Fix:** Switched the model default to `gemini-3.5-flash-lite`, cleared the shell override, and added Gemini response logging for model/URI and sanitized non-2xx bodies.
- **Before -> After:** 404 responses blocked all calls -> later Gemini calls returned HTTP 200.
- **Lesson:** Log the resolved provider, model, URI, and response status before treating provider failures as extraction or claim failures.

### 2. Failed-page rate reported as 100%

- **Symptom:** The first full run reported a 100% failed-page rate (138/138), despite successful fetch traces.
- **Root cause:** `ResearchRunService` counted only trace status `SUCCESS`, while fetch outcomes use `OK`, `HTTP_ERROR`, `TOO_LARGE`, `UNSAFE_URL`, and other statuses. A database check showed 156 `OK` fetches out of 261 fetches.
- **Fix:** Updated `ResearchRunService` fetch accounting to count `OK` as successful and every other outcome as failed.
- **Before -> After:** 138/138 (100%) -> 9/38 (23.7%) and 2/18 (11.1%) on NVIDIA runs. Guarded by [ResearchRunServiceTest](src/test/java/com/emi/research_agent/orchestrator/ResearchRunServiceTest.java).
- **Lesson:** Evaluation percentages must aggregate the provider trace's real outcome enum, not an assumed generic status.

### 3. Zero briefs from time/rate-limit exhaustion

- **Symptom:** One NVIDIA run extracted 76 claims, but 81/98 extraction calls and all 16 Groq verification batches failed with `Run time limit reached`; the brief was empty.
- **Root cause:** Per-note extraction generated too many calls, and retries plus verification repeatedly consumed the 300-second budget.
- **Fix:** Added Retry-After-aware bounded retries, Gemini and Groq minimum-interval limiters, batched extraction, extraction/research/verification reserves, and an eval-only 900-second profile. Verification failures are reported as unverified rather than removed.
- **Before -> After:** 76 extracted claims, 81/98 extraction calls failed, 16/16 verifier batches failed, 0 final claims -> 66 claims extracted in ~9 calls and 39 supported.
- **Lesson:** Preserve verification and assembly time separately, and distinguish provider failure from an unsupported claim.

### 4. Independent judge scored 0/34 supported

- **Symptom:** The Groq verifier marked claims `SUPPORTED`, but replay through the independent judge returned 0/34.
- **Root cause:** Judge calls ran in the exhausted `RESEARCH` budget phase, provider/budget failures were collapsed into `supported=false`, and failures were not separated from explicit rejections or missing passages.
- **Fix:** Added terminal-run finalization budget restoration, shared `EvidenceQuoteLocator`, "not checked" reporting, and removed unsupported JSON Schema keywords. Provider/budget failures are excluded from unsupported counts.
- **Before -> After:** Replay: 0/34 SUPPORTED -> 34/34 SUPPORTED. Latest run: 7/7 checked and 32 not checked (8-call judge cap). Guarded by [IndependentClaimJudgeTest](src/test/java/com/emi/research_agent/eval/IndependentClaimJudgeTest.java).
- **Lesson:** “Not checked” is honest; it must never be rewritten as an unsupported verdict.

### 5. Daily quota exhaustion caused further calls

- **Symptom:** Gemini's free-tier quota could be exhausted while later calls continued to reach the provider.
- **Root cause:** A daily-quota `429` result was not latched per model, and no stage/total call accounting prevented later runs or stages from consuming calls.
- **Fix:** Added per-model quota latch, 70-call per-run budget, stage caps (identify 6, research 40, extract 12, judge 8), eval early-stop, and failed-stage checkpoint gating.
- **Before -> After:** Repeated calls after exhausted quota -> the next exhausted run used 1 call, ended in about 8 seconds, and returned `PARTIAL: provider daily quota exhausted`.
- **Lesson:** Quota state is provider/model state, not only a run-local HTTP retry outcome.

### 6. Interactive Apollo ran the full pipeline

- **Symptom:** Interactive `Apollo` was expected to return `NEEDS_CLARIFICATION`, but it ran for 409 seconds and returned `PARTIAL`.
- **Root cause:** `CompanyIdentificationService` stored a resolved Apollo.io identity with `candidates=[]`, and the orchestration cleared the ambiguity instead of awaiting a choice. Stored run `575aadc7-f4a3-4e9e-b59a-a837f20c1f3d` had `nonInteractive=false`.
- **Fix:** Build candidates from fetched search-result domains; in interactive mode with no website/country hint and 2+ distinct domains, return `AWAITING_USER` with the candidate list.
- **Before -> After:** 409-second PARTIAL run -> PASS in 16.239 seconds, `AWAITING_USER`, no brief. Guarded by [ResearchRunServiceTest](src/test/java/com/emi/research_agent/orchestrator/ResearchRunServiceTest.java), [CompanyIdentificationServiceTest](src/test/java/com/emi/research_agent/identify/CompanyIdentificationServiceTest.java), and [EvaluationRunnerTest](src/test/java/com/emi/research_agent/eval/EvaluationRunnerTest.java). The offline suite passed 135 tests.
- **Lesson:** Ambiguity is a terminal identification outcome when the user input provides no disambiguating hints.

## Metric Notes

- **Failed-page rate:** `pagesFailed / (pagesFetched + pagesFailed)`. Every outcome other than `OK` counts as failed, including `UNSAFE_URL`.
- **Identification-only cases:** Apollo and Kestrel have small page denominators and no briefs; their percentages are not broad coverage estimates.
- **Average cost, time, and coverage per brief:** These averages include only cases that produced a brief. The current reduced result set has N=0 briefs, so no brief-average figures are reported.

## Known Issues Identified but Not Fixed

The NVIDIA brief review identified the following issues. They are marked `not fixed due to time`.

| Issue | Suspected cause | Proposed fix |
|---|---|---|
| Four of eight sections are empty | Tokens were spent on the first sections with no per-section minimum allocation | Reserve a minimum note/claim budget for each section |
| Low-quality sources include aggregators/social pages | Empty `blocked-domains` list and weak source-quality ranking | Add a source allow/block policy and ranking penalties |
| Near-duplicate claims are not merged | Board/chair/hyperscaler facts are extracted as separate claims | Add claim entity and semantic deduplication after extraction |
| Claim fragments lack a named subject | Sentence/chunk splitting drops subject context | Extract subject-preserving atomic claims or repair context before extraction |
| Citations split names, for example `Harvey C. [7] Jones` | Citation insertion follows sentence offsets without word-boundary awareness | Insert citations after complete names/sentences, then re-verify offsets |
| Possible UTF-8 mojibake in `brief.md` | Encoding mismatch in source text or Markdown assembly | Normalize source text and enforce UTF-8 end-to-end |

## Free-Tier Constraints

- **Gemini:** 500 requests/day and 15 RPM.
- **Groq `openai/gpt-oss-20b`:** 30 RPM, 1K RPD, 8K TPM, 200K TPD.

These limits shaped the reduced two-case live evaluation, use of staged call caps, batched extraction, provider rate limiters, and judge sampling. They do not change the expected outcomes or metrics in [companies.json](src/main/resources/eval/companies.json).
