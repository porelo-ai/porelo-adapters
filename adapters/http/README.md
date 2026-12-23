# Adapter transport

This unpublished module supplies what the forge adapters share beside their forge clients: `Transport` builds the `HttpClient` an adapter hands its client from `porelo-forge-clients`, following no redirect, bounding each connect at 15 s times the `services` factor of Porelo's limits line, and trusting the account's configured certificate authorities alongside the public roots as described in the [adapter documentation](../../doc/adapters.md#forgejo-actions).
`AdapterRecording` opens the telemetry of an adapter that serves, from its environment.
`FailedTests` reads complete Surefire and Failsafe result blocks from a job's log; `BuildFields` validates run IDs, triggers and forge page URLs. It sends no request of its own, knows no forge's wire format and holds no credentials.
