# Issues stub

An issue tracker adapter that answers from a file instead of a tracker, so an acceptance run against Porelo needs none.
It describes the issues service alone, `org.fuin.porelo.Issues1`, and answers every method of it from canned answers, read again on every call, so a run moves an issue by writing the file.
Install the executable as `adapters/issues-stub/adapter` in an adapter catalog, with an `answers.json` beside it or the file the environment variable `PORELO_ISSUES_STUB_ANSWERS` names.
Only for tests and acceptance runs; the native image is built with `-Pnative`.

`issues` in the answers maps a reference to the issue as the contract spells it, `issueComments` a reference to its comments, `boards` a board's scope to the references on it, `unlisted` a repository's scope that is known although it holds no issue (the issues off a board are the repository's open ones that the named board does not list), `boardFields` a board's scope to its field definitions and `labels` a scope to its labels.
A reference it does not hold is `NoSuchIssue`, a scope none of these names and no issue lives in `NoSuchScope`.
A `token` there is the only one accepted, any other is `CredentialRefused`.
`accounts` maps a token's `sha256:` and its SHA-256 in hex to the account it stands for, as `porelo/forgeAccountId` and `porelo/forgeAccountName`, or to `{"noAccount": true}`; `signIn` maps an instance's address to the grant it names.
`issuesRefuse` refuses every call, with its `retryAfter`, `version`, `field` and `reference`, and `issuesRefuseMembers` names the members, fields and create steps the tracker will not hold.
Each create, edit, comment, board write with a change done and label change is written as one line to `issue-writes.jsonl` beside the answers, never the token, and later reads show it, the fields a board write sets among them; a create answers `STUB-<n>`, and an edit at a stale version answers `Conflict` and writes nothing.
`leaveOut` names functions the stub does not serve; `read` cannot be left out.
