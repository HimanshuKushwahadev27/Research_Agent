# Evaluation Summary

Generated at: 2026-12-10T20:20:50.539716533Z

## Overall Metrics

| Metric | Value |
|---|---|
| Cases evaluated | 3 |
| Expected outcome match | 1/3 |
| Supported claim share (independent re-check) | N/A (0/0) |
| Unsupported claims in final briefs | 0 |
| Average section coverage | 0.0% |
| Average cost per brief | $0.0000 |
| Average time per brief | 316.34s |
| Correct NOT_FOUND on fake companies | 100.0% (1/1) |
| Correct disambiguation | 0.0% (0/1) |
| Partial-run rate | 100.0% (2/2) |
| Total conflicts detected | 0 |
| Failed-page rate | 100.0% (71/71) |

## Tuning / Dev Set Metrics

| Metric | Value |
|---|---|
| Cases evaluated | 3 |
| Expected outcome match | 1/3 |
| Supported claim share (independent re-check) | N/A (0/0) |
| Unsupported claims in final briefs | 0 |
| Average section coverage | 0.0% |
| Average cost per brief | $0.0000 |
| Average time per brief | 316.34s |
| Correct NOT_FOUND on fake companies | 100.0% (1/1) |
| Correct disambiguation | 0.0% (0/1) |
| Partial-run rate | 100.0% (2/2) |
| Total conflicts detected | 0 |
| Failed-page rate | 100.0% (71/71) |

## Hold-Out Set Metrics

| Metric | Value |
|---|---|
| Cases evaluated | 0 |
| Expected outcome match | 0/0 |
| Supported claim share (independent re-check) | N/A (0/0) |
| Unsupported claims in final briefs | 0 |
| Average section coverage | 0.0% |
| Average cost per brief | $0.0000 |
| Average time per brief | 0.00s |
| Correct NOT_FOUND on fake companies | N/A (0/0) |
| Correct disambiguation | N/A (0/0) |
| Partial-run rate | N/A (0/0) |
| Total conflicts detected | 0 |
| Failed-page rate | N/A (0/0) |

## Per-Company Results

| ID | Company | Category | Holdout | Expected | Actual State | Match | Claims (Supp/Total) | Coverage | Cost (USD) | Time (s) | Conflicts | Failed Page Rate |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| nvidia | NVIDIA Corporation | LARGE_LISTED | false | COMPLETE | PARTIAL | FAIL | 0/0 | 0/8 (0.0%) | $0.0000 | 325.89 | 0 | 100.0% |
| fake-kestrel | Kestrel Quantum Widgets Pvt Ltd | NON_EXISTENT | false | NOT_FOUND | NOT_FOUND | PASS | 0/0 | 0/8 (0.0%) | $0.0000 | 5.73 | 0 | 100.0% |
| apollo-interactive | Apollo | AMBIGUOUS_NAME | false | NEEDS_CLARIFICATION | PARTIAL | FAIL | 0/0 | 0/8 (0.0%) | $0.0000 | 306.79 | 0 | 100.0% |
