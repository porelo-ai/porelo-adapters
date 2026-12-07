# Agent wire

This published library, `porelo-agent-wire`, reads the usage a model provider's answer reports, in each of the
providers' wire formats: OpenAI's Chat Completions and Responses, Anthropic's Messages and Google's Gemini.
`UsageReaders.read` answers porelo's agent contract's `AnswerUsage` for one observed answer, and
`UsageReaders.declaration` gives the requests porelo observes and the rewrite that asks a stream for its count. Porelo's
agent adapters call it from their `ReadUsage`; it depends on `porelo-wire` and `porelo-agent-api` alone.
