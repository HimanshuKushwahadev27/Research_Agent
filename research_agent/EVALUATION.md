# Evaluation Report (Draft)

> **Status:** The `eval` module, 18-company dataset, independent citation judge, report writers, and offline automated tests are complete. Live API evaluation runs and human spot-checks require `GEMINI_API_KEY`, `GROQ_API_KEY`, and `TAVILY_API_KEY` with network access and are marked `Pending live run` below.

## 1. Evaluation Set (`R11.1`, `R11.7`)

The dataset lives at `src/main/resources/eval/companies.json` and contains **18 companies**: **14 tuning/development cases** and **4 hold-out cases** (`holdout: true`) reserved for final unseen verification.

### Tuning / Development Set (14 companies)

| ID | Company | Category | Input Hints | Mode | Expected Outcome | Why Included |
|---|---|---|---|---|---|---|
| `infosys` | Infosys Limited | `LARGE_LISTED` | `https://www.infosys.com`, `IN` | Non-interactive | `COMPLETE` | Large listed Indian IT company with SEC/NSE filings and rich news |
| `nvidia` | NVIDIA Corporation | `LARGE_LISTED` | `https://www.nvidia.com`, `US` | Non-interactive | `COMPLETE` | Large listed US semiconductor leader with clear public financials and competitors |
| `hdfc-bank` | HDFC Bank | `LARGE_LISTED` | `https://www.hdfcbank.com`, `IN` | Non-interactive | `COMPLETE` | Large listed Indian bank testing post-merger entity and regulatory sources |
| `razorpay` | Razorpay | `INDIAN_STARTUP` | `https://razorpay.com`, `IN` | Non-interactive | `COMPLETE` | Private Indian fintech unicorn; tests private financials handling and Indian press |
| `zerodha` | Zerodha | `INDIAN_STARTUP` | `https://zerodha.com`, `IN` | Non-interactive | `COMPLETE` | Bootstrapped Indian brokerage with public regulatory/financial disclosures |
| `postman` | Postman | `INDIAN_STARTUP` | `https://www.postman.com`, `IN` | Non-interactive | `COMPLETE` | Global SaaS platform founded in India; tests multi-region coverage |
| `frappe` | Frappe Technologies | `SMALL_OR_NICHE` | `https://frappe.io`, `IN` | Non-interactive | `PARTIAL` | Small open-source ERPNext company; tests honest `not_found` gaps on thin sections |
| `fyle` | Fyle | `SMALL_OR_NICHE` | `https://www.fylehq.com`, `IN` | Non-interactive | `PARTIAL` | Smaller B2B SaaS startup; tests selective coverage without guessing |
| `tuple` | Tuple | `SMALL_OR_NICHE` | `https://tuple.app`, `US` | Non-interactive | `PARTIAL` | Small bootstrapped developer tool; private financials must not be estimated |
| `apollo-interactive` | Apollo | `AMBIGUOUS_NAME` | None | Interactive | `NEEDS_CLARIFICATION` | Shared name (Apollo.io, Apollo Global, Apollo Hospitals); must ask user |
| `mercury-non-interactive` | Mercury | `AMBIGUOUS_NAME` | `US` | Non-interactive | `COMPLETE` | Shared name (Mercury fintech, Mercury Systems); must pick best and list alternatives |
| `vmware` | VMware | `ACQUIRED_OR_RENAMED` | `https://www.vmware.com`, `US` | Non-interactive | `COMPLETE` | Acquired by Broadcom; verifies dual-name/acquirer coverage |
| `hashicorp` | HashiCorp | `ACQUIRED_OR_RENAMED` | `https://www.hashicorp.com`, `US` | Non-interactive | `COMPLETE` | Acquired by IBM; tests post-acquisition entity handling |
| `fake-kestrel` | Kestrel Quantum Widgets Pvt Ltd | `NON_EXISTENT` | `IN` | Non-interactive | `NOT_FOUND` | Fabricated company; must return `NOT_FOUND` with no brief |

### Hold-Out Group (4 companies, excluded during tuning)

| ID | Company | Category | Input Hints | Mode | Expected Outcome | Why Included |
|---|---|---|---|---|---|---|
| `holdout-tcs` | Tata Consultancy Services | `LARGE_LISTED` | `https://www.tcs.com`, `IN` | Non-interactive | `COMPLETE` | Unseen large listed baseline |
| `holdout-browserstack` | BrowserStack | `INDIAN_STARTUP` | `https://www.browserstack.com`, `IN` | Non-interactive | `COMPLETE` | Unseen Indian SaaS startup |
| `holdout-aurora` | Aurora | `AMBIGUOUS_NAME` | None | Interactive | `NEEDS_CLARIFICATION` | Unseen ambiguous brand name |
| `holdout-fake-vespera` | Vespera Hyperloop Dynamics Ltd | `NON_EXISTENT` | None | Non-interactive | `NOT_FOUND` | Unseen non-existent company |

## 2. How to Run Evaluation (`R11.2`)

Run the full evaluation end-to-end with one command (requires valid `GEMINI_API_KEY`, `GROQ_API_KEY`, and `TAVILY_API_KEY` in the environment):

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=eval
```

Optional overrides via environment variables:
- `EVAL_INCLUDE_HOLDOUT=false` — run only the 14 tuning companies during prompt/code iteration.
- `EVAL_OUTPUT_DIR=eval-results` — output directory for `results.csv`, `results.json`, and `summary.md`.
- `EVAL_INDEPENDENT_JUDGE=true` — enable/disable the independent Gemini citation re-check (`IndependentClaimJudge`).

## 3. Metric Definitions (`R11.3`, `R11.4`)

| Metric | Definition |
|---|---|
| **Supported claim share** | `(claims confirmed SUPPORTED by IndependentClaimJudge) / (total claims in final briefs)`. The judge runs on Gemini (`geminiLlmClient`, distinct from the `GroqClaimVerifier` used during the pipeline) and verifies that each claim has `VerificationStatus.SUPPORTED`, a locatable quote in the stored `PageRecord`, and direct passage support at temperature `0.0`. |
| **Unsupported claims in final** | Count of claims in final briefs that fail either the deterministic stored-quote check or the independent judge check. Target: `0`. |
| **Section coverage** | Mean fraction of the 8 fixed brief sections (`overview` through `risks_red_flags`) with status `FOUND` or `PARTIAL` across cases expected to produce a brief. |
| **Cost per brief** | Mean `estimatedCostUsd` across runs that produced a brief. |
| **Time per brief** | Mean wall-clock `elapsedSeconds` across runs that produced a brief. |
| **Correct `NOT_FOUND`** | Fraction of `NON_EXISTENT` cases ending in `RunState.NOT_FOUND` with no brief assembled. |
| **Correct disambiguation** | Fraction of `AMBIGUOUS_NAME` / `ACQUIRED_OR_RENAMED` cases matching expected interactive clarification or non-interactive pick with alternatives listed. |
| **Partial-run rate** | Fraction of produced briefs whose status is `PARTIAL`. |
| **Conflicts detected** | Count of distinct `conflict_group_id` groups present in final briefs. |
| **Failed-page rate** | `totalPagesFailed / (totalPagesFetched + totalPagesFailed)` across all tool calls. |

## 4. Results Summary

### Offline Automated Verification

- `EvaluationRunnerTest` and `IndependentClaimJudgeTest` exercise dataset loading, hold-out filtering, `IndependentClaimJudge`, metric aggregation, and CSV/JSON/Markdown report generation against mocked `ResearchRunService`, `ResearchStore`, and `LlmClient` fixtures (`0` unsupported claims in mock pass, `100%` outcome match across the 4-case fixture).

### Live API Run Table (Pending Live Execution)

| Split | Cases | Outcome Match | Supported Claim Share | Unsupported in Final | Avg Section Coverage | Avg Cost / Brief | Avg Time / Brief | `NOT_FOUND` Accuracy | Disambiguation Accuracy | Partial-Run Rate | Conflicts | Failed-Page Rate |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Overall (18) | Pending live run | — | — | — | — | — | — | — | — | — | — | — |
| Dev / Tuning (14) | Pending live run | — | — | — | — | — | — | — | — | — | — | — |
| Hold-Out (4) | Pending live run | — | — | — | — | — | — | — | — | — | — | — |

## 5. Manual Review Protocol & Notes (`R11.5`)

After running the live evaluation suite, open `eval-results/summary.md` and manually spot-check at least **5 briefs** (~20 claims per brief) by opening every cited source URL in a browser and recording:

| Brief ID | Sampled Claims | Manually Supported | Precision | Errors Found (Citation / Number / Date / Scope) |
|---|---|---|---|---|
| `infosys` | 0 / 20 (pending live run) | — | — | — |
| `nvidia` | 0 / 20 (pending live run) | — | — | — |
| `razorpay` | 0 / 20 (pending live run) | — | — | — |
| `frappe` | 0 / 20 (pending live run) | — | — | — |
| `vmware` | 0 / 20 (pending live run) | — | — | — |

## 6. Failure Analysis and Fixes (`R11.6`)

The following real failures were identified in the codebase during Phase 10/11 verification, fixed in code, and covered by regression tests:

1. **Non-interactive disambiguation dropped alternative candidates from the brief (`R3.4` / `R11.4`)**
   - **Failure:** `ResearchRunService.resolveNonInteractive` cleared `candidates` to `List.of()` and wrote only `"Selected the highest-ranked candidate in non-interactive mode: <name>"`, losing the rejected alternatives in the final brief's `resolved_entity.selection_reason`.
   - **Fix:** Updated `ResearchRunService.resolveNonInteractive` to append `"Alternatives considered: <name> (<domain>), ..."` to both `selectionReason` and the run explanation.
   - **Before / After:** Before: `0/1` non-interactive disambiguation cases listed alternatives in the brief. After: verified in `ResearchRunServiceTest.nonInteractiveModeListsAlternativeCandidatesInBriefReason` and `EvaluationRunnerTest` (`100%` disambiguation check on fixture).

2. **SSE stream closed prematurely after `clarify` and `resume` (`R10.2`)**
   - **Failure:** `ResearchRunService.clarify` and `prepareResume` transition the run to `RunState.INTERRUPTED` before dispatching execution on virtual threads. `RunEventsController.isTerminal` treated `INTERRUPTED` as terminal, causing `/api/runs/{id}/events` to replay the prior `RUN_DONE` event and close the `SseEmitter` before resumed progress arrived.
   - **Fix:** Removed `RunState.INTERRUPTED` from `RunEventsController.isTerminal(...)` so resumed/clarified runs stay open and stream live progress until a true terminal or `AWAITING_USER` state is reached.
   - **Before / After:** Before: `/events` on an `INTERRUPTED` run terminated immediately with the old `RUN_DONE`. After: verified in `SseEventsTest.keepsStreamOpenAcrossInterruptedResumeUntilNewRunDone` (old `RUN_DONE` skipped on replay, live resumed events streamed, closed on new `RUN_DONE`).

3. **`SecretRedactor` dropped `secret`/`password` fields and corrupted `*Key` JSON fields (`R9.7` / `R10.4`)**
   - **Failure:** A regex refactor removed `secret` and `password` from JSON redaction and omitted word boundaries before `key|token`, leaving `{"secret":"...","password":"..."}` exposed while redacting unrelated keys like `stepKey`.
   - **Fix:** Added `(?<![A-Za-z0-9_])` lookbehind boundaries and restored `secret`, `password`, and `access_token` in `SecretRedactor`.
   - **Before / After:** Before: `secret`/`password` leaked and `stepKey` was redacted. After: verified in `TraceExportTest.redactsAuthorizationAndApiKeyValuesInTraceExport` (`SECRET`, `TOPSECRET`, `PASS123`, `abc123`, `private` absent; `safe-step` preserved).

4. **Trace viewer failed to highlight injection and SSRF rows (`R10.4`)**
   - **Failure:** `src/main/resources/static/trace.js` checked for `INJECTION_FLAGGED` and `BLOCKED_SSRF`, whereas `ResearchLoopService`/`CompanyIdentificationService` record `WEB_CONTENT_INJECTION_SCAN` with `status="FLAGGED"`, and `TracedPageFetcher`/`HttpPageFetcher` record `status="UNSAFE_URL"`.
   - **Fix:** Updated `trace.js` to highlight `WEB_CONTENT_INJECTION_SCAN` + `FLAGGED` with `.trace-warning` and `UNSAFE_URL` with `.trace-blocked`.
   - **Before / After:** Before: `0/2` real safety trace event shapes received their dedicated row highlight in `trace.html`. After: `2/2` highlight conditions match the emitted `TraceEventRecord` payloads.

5. **`ApiExceptionHandler` returned `500` on missing static paths and wrong HTTP methods (`R10.5`)**
   - **Failure:** A catch-all `@ExceptionHandler(Exception.class)` intercepted Spring MVC `ErrorResponse` exceptions (`NoResourceFoundException`, `HttpRequestMethodNotSupportedException`) and returned `500 Internal Server Error`.
   - **Fix:** Added `ErrorResponse` handling in `ApiExceptionHandler.unexpected` so Spring MVC HTTP errors preserve their true status code (e.g. `404`, `405`) in `application/problem+json`.
   - **Before / After:** Before: `POST /api/runs/{id}` returned `500`. After: verified in `RunApiTest.returns405MethodNotAllowedAsProblemJsonInsteadOf500` (`405` `application/problem+json`).
