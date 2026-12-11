# AI Usage

## Tools used

- **GitHub Copilot agent:** implementation, focused tests, debugging, and repository edits.
- **Claude:** planning, debugging, prompt drafting, and review discussion.
- **TODO(me): other tools used in development, prompts, or evaluation.**

## Concrete cases of wrong AI output

1. **Gemini model assumption / retired model:** The initial model name was assumed valid, but `gemini-2.5-flash` was retired for new users and a stale shell `GEMINI_MODEL` override could replace `.env`. The 404 and 503 console evidence exposed it; the fix changed the default, cleared the override, and logged resolved model/URI plus sanitized response bodies.
2. **Evidence accounting and judge verdicts were wrong:** One implementation counted fetch status `SUCCESS` instead of `OK`, hiding successful fetches. Another collapsed independent-judge provider/budget failures into `supported=false`, producing 0/34. Trace/database evidence and replay checks led to real `OK` accounting and separate “not checked” reporting.
3. **Apollo candidate list was lost:** Identification dropped candidates when the LLM returned `RESOLVED`, allowing an interactive Apollo run to produce a partial brief. Database/trace inspection showed `candidates=[]`; the fix built candidates from fetched search-result domains and enforced clarification for 2+ distinct domains when no website/country was supplied.

## Human-authored or redesigned work

- TODO(me): list parts designed, reviewed, or rewritten directly by the project author.
- TODO(me): list any prompts or architecture decisions that were not AI-generated.
