These answer fixtures are written from the providers' documentation, not recorded from live answers. Names, counts and private sentinels are synthetic.

- `chat.json` and `chat.sse`: https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create
- `responses.json` and `responses.sse`: https://developers.openai.com/api/reference/resources/responses/methods/create
- `messages.json`, `messages.sse` and the deliberately cut `messages-aborted.sse`: https://platform.claude.com/docs/en/build-with-claude/streaming
- `gemini.json` and `gemini.sse`: https://ai.google.dev/api/generate-content

The stream fixtures exercise cumulative counts, fragmented tool names and final usage. A stand-in provider replays them byte for byte.

`limits.json` holds the limit answers each provider gives, and answers that only resemble one, with their status and
declared headers, all with synthetic values. Anthropic's unified status and reset headers, the ChatGPT backend's
`usage_limit_reached` error with `resets_at` and `resets_in_seconds`, and Google's `QUOTA_EXHAUSTED` with its
`RetryInfo` are written from how the oh-my-pi agent reads them, not from a recorded answer; Google's error model is
https://cloud.google.com/apis/design/errors and OpenAI's `insufficient_quota` is
https://platform.openai.com/docs/guides/error-codes.
