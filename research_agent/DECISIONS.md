# Architecture Decisions

## 1. Phase 0 foundations

- Use Java 21 and Spring Boot 3.x.
- Keep LLM, search, page fetching and clock logic behind interfaces.
- Use virtual threads for concurrent work.

## 2. Providers

- Use Gemini for planning and extraction.
- Use `gemini-2.5-flash` as the initial Gemini model; keep the model configurable.
- Use Groq for independent claim verification and other short structured calls to distribute usage across providers. Start with `openai/gpt-oss-20b`, which Groq currently lists with free-plan rate limits.
- Use Tavily for web search because it provides search results suitable for research and source discovery.
- Groq's free-plan availability and quotas can change and are rate-limited; check the account's current limits rather than treating them as guaranteed.
- Gemini, Groq, and Tavily API keys remain environment variables and must never be committed.
- Provider and model names must remain configurable in application configuration.
