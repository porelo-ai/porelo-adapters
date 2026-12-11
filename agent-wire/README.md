# Agent wire

This published library, `porelo-agent-wire`, reads the usage a model provider's answer reports, in each of the
providers' wire formats: OpenAI's Chat Completions and Responses, Anthropic's Messages and Google's Gemini.
`UsageReaders.read` answers porelo's agent contract's `AnswerUsage` for one observed answer, and
`UsageReaders.declaration` gives the requests porelo observes and the rewrite that asks a stream for its count. Porelo's
agent adapters call it from their `ReadUsage`; it depends on `porelo-wire` and `porelo-agent-api` alone.

`read` also takes the answer's HTTP status and the response headers `declaration` names (only Anthropic's
`anthropic-ratelimit-unified-status` and `anthropic-ratelimit-unified-reset`), and answers `limitReached` when the
provider says its usage limit is reached, with `limitResets` in UTC when the answer names the reset: Anthropic's 429
with the unified status `rejected`, the ChatGPT backend's 429 `usage_limit_reached`, Google's 429
`RESOURCE_EXHAUSTED` with an `ErrorInfo` of reason `QUOTA_EXHAUSTED`, and a spent paid balance (a 402 on Chat
Completions or Responses, or a 429 `insufficient_quota` on either), which names no reset. Google's reset is its
`quotaResetTimeStamp`, else its `retryDelay` or `quotaResetDelay` counted from the time of the reading, which a
test fixes by passing a `Clock`. It reads only the status, those headers and the error object's structured fields,
never message text; any other answer leaves `limitReached` absent.
