# What each forge offers

One row per function of the five services Porelo's adapters speak, and for each forge what the forge offers for it
beside what this repository's adapter does. The [adapters page](adapters.md) says how each adapter answers.

## How far a cell is to be believed

Every "offers" cell carries its source marks; a cell may carry several:

| Mark | Meaning |
|---|---|
| **P** | The call stands in the forge's API description at the pin named below. |
| **D** | Read only in the forge's public documentation, on the page the cell names. |
| **R** | Also seen in answers of the real forge recorded by `porelo-forge-clients`. |

A cell that says **not yet read** was read in no source; what is known of it from memory alone stays off this page
until it is checked. "None in the description" means a search of every path, summary and operation id of the pinned
description found no such call. Nothing was called against a forge for this page.

| Forge | Description pinned | Digest (SHA-256) |
|---|---|---|
| GitHub | REST: `descriptions-next/api.github.com/api.github.com.2026-03-10.json` of `github/rest-api-description` at commit `751731faa5b0b8fb78caeca37404dbbd77c5567f`; GraphQL: none pinned | `b5bed44865babdcef9c66ac6e3ffd61beb5926816e50f9470a9001055f235fb5` |
| Forgejo | `templates/swagger/v1_json.tmpl` of `forgejo/forgejo` at commit `363f3dc30beef902b187af5a5244ff7af44901e6` | `9e6e453e631793e47c01b2b1391274c3a78296aab8fd192d029484304ddd4bc9` |
| GitLab | none pinned: the [documentation](https://docs.gitlab.com/api/openapi/openapi_interactive/) names an OpenAPI description only on the default branch of `gitlab-org/gitlab`, at no fixed commit | none published |
| Bitbucket Data Center | none pinned; whether one is published is not yet read | none |

The digests are those `porelo-forge-clients` records for the extracts it builds its clients from, and the files at
the pins match them. A GitHub or Forgejo path on a repository is written from `/repos/{owner}/{repo}`
on, shown as `…`; Forgejo's paths lie below `/api/v1`.

## What the adapters serve

This repository serves an adapter for GitHub and one for Forgejo. **GitLab and Bitbucket Data Center have no
adapter**: every function there is not served. An adapter cell says `served` when the adapter's describe names the
function, and `not served` when the adapter answers it `NotSupported` before its forge is asked anything.

An adapter describes the same on every system. On Linux all of it is tested; on macOS arm64 and Windows x64 only these
are, and nothing else is promised there, no build, review, pull request, board or administration of a repository:

| Service | Tested on macOS and Windows |
|---|---|
| Review | `account` |
| Directory | `profile`, `keys`, `membership`, `reach` |

## Review (`Review 3.1`)

| Function | GitHub offers | GitHub adapter | Forgejo offers | Forgejo adapter | GitLab offers | Bitbucket Data Center offers |
|---|---|---|---|---|---|---|
| `read` | P R: `GET …/pulls/{pull_number}`, `GET …/pulls/{pull_number}/comments`, `GET …/pulls/{pull_number}/reviews`; R: the threads by GraphQL `reviewThreads` | served | P R: `GET …/pulls/{index}`, `GET …/pulls/{index}/reviews`, `GET …/pulls/{index}/reviews/{id}/comments` | served | D: `GET /projects/:id/merge_requests/:iid`, `GET …/merge_requests/:iid/approvals`, `GET …/merge_requests/:iid/discussions` ([merge_requests](https://docs.gitlab.com/api/merge_requests/), [merge_request_approvals](https://docs.gitlab.com/api/merge_request_approvals/), [discussions](https://docs.gitlab.com/api/discussions/)) | not yet read |
| `open` | P R: `POST …/pulls` | served | P R: `POST …/pulls` | served | D: `POST /projects/:id/merge_requests` ([merge_requests](https://docs.gitlab.com/api/merge_requests/)) | not yet read |
| `comment` | P R: `POST …/pulls/{pull_number}/comments/{comment_id}/replies` | served | P: none in the description answers a comment in its thread; `POST …/pulls/{index}/reviews/{id}/comments` only adds a comment to a review | not served | D: `POST …/merge_requests/:iid/discussions/:discussion_id/notes` ([discussions](https://docs.gitlab.com/api/discussions/)) | not yet read |
| `thread-open` | P R: `POST …/pulls/{pull_number}/comments` | served | P R: `POST …/pulls/{index}/reviews` | served | D: `POST …/merge_requests/:iid/discussions` ([discussions](https://docs.gitlab.com/api/discussions/)) | not yet read |
| `thread-resolve` | R: GraphQL `resolveReviewThread` | served | P: none in the description | not served | D: `PUT …/merge_requests/:iid/discussions/:discussion_id` ([discussions](https://docs.gitlab.com/api/discussions/)) | not yet read |
| `approve` | P: `POST …/pulls/{pull_number}/reviews` | not served | P: `POST …/pulls/{index}/reviews` | not served | D: `POST …/merge_requests/:iid/approve` ([merge_request_approvals](https://docs.gitlab.com/api/merge_request_approvals/)) | not yet read |
| `merge` | P: `PUT …/pulls/{pull_number}/merge` | not served | P: `POST …/pulls/{index}/merge` | not served | D: `PUT …/merge_requests/:iid/merge` ([merge_requests](https://docs.gitlab.com/api/merge_requests/)) | not yet read |
| `account` | P R: `GET /user` | served | P R: `GET /user` | served | D: `GET /user` ([users](https://docs.gitlab.com/api/users/)) | not yet read |
| `sign-in` | not yet read: the grant lies outside the REST description | served | not yet read: the grant lies outside the description | served | D: `POST /oauth/authorize_device`, `POST /oauth/token` ([oauth2](https://docs.gitlab.com/api/oauth2/)) | not yet read |
| `list` | P R: `GET …/pulls` | served | P R: `GET …/pulls` | served | D: `GET /projects/:id/merge_requests` ([merge_requests](https://docs.gitlab.com/api/merge_requests/)) | not yet read |
| `close` | P R: `PATCH …/pulls/{pull_number}` | served | P R: `PATCH …/pulls/{index}` | served | D: `PUT …/merge_requests/:iid` ([merge_requests](https://docs.gitlab.com/api/merge_requests/)) | not yet read |
| `fork` | P R: `POST …/forks`, `GET …/forks` | served | P R: `POST …/forks`, `GET …/forks` | served | D: `POST /projects/:id/fork` ([project_forks](https://docs.gitlab.com/api/project_forks/)) | not yet read |

## Build (`Build 4.0`)

| Function | GitHub offers | GitHub adapter | Forgejo offers | Forgejo adapter | GitLab offers | Bitbucket Data Center offers |
|---|---|---|---|---|---|---|
| `read-status` | P R: `GET …/git/ref/{ref}`, `GET …/actions/runs`, `GET …/actions/runs/{run_id}/jobs` | served | P R: `GET …/branches/{branch}`, `GET …/actions/runs`, `GET …/actions/runs/{run_id}/jobs` | served | D: `GET /projects/:id/repository/branches/:branch`, `GET /projects/:id/pipelines`, `GET …/pipelines/:pipeline_id/jobs` ([branches](https://docs.gitlab.com/api/branches/), [pipelines](https://docs.gitlab.com/api/pipelines/), [jobs](https://docs.gitlab.com/api/jobs/)) | not yet read |
| `read-log` | P R: `GET …/actions/jobs/{job_id}/logs` | served | P R: `GET …/actions/jobs/{job_id}/logs` | served | D: `GET /projects/:id/jobs/:job_id/trace` ([jobs](https://docs.gitlab.com/api/jobs/)) | not yet read |

## Directory (`Directory 2.1`)

| Function | GitHub offers | GitHub adapter | Forgejo offers | Forgejo adapter | GitLab offers | Bitbucket Data Center offers |
|---|---|---|---|---|---|---|
| `profile` | P R: `GET /users/{username}` | served | P R: `GET /users/{username}` | served | D: `GET /users/:id` ([users](https://docs.gitlab.com/api/users/)) | not yet read |
| `keys` | P R: `GET /users/{username}/ssh_signing_keys`; R: the key page `/{username}.keys` on the web host, outside the description | served | P R: `GET /users/{username}/keys`; P: `GET /users/{username}/gpg_keys`; R: the key page `/{username}.keys` on the web host, outside the description | served | D: `GET /users/:id_or_username/keys`, `GET /users/:id/gpg_keys` ([user_keys](https://docs.gitlab.com/api/user_keys/)) | not yet read |
| `membership` | P R: `GET /orgs/{org}/memberships/{username}` | served | P R: `GET /users/{username}/orgs/{org}/permissions` | served | D: `GET /groups/:id/members/all/:user_id`, `GET /projects/:id/members/all/:user_id` ([group_members](https://docs.gitlab.com/api/group_members/), [project_members](https://docs.gitlab.com/api/project_members/)) | not yet read |
| `reach` | P R: `GET /user`, `GET /user/memberships/orgs/{org}`, `GET …/keys`, `GET …/commits` | served | P R: `GET /users/{username}/orgs/{org}/permissions`, `GET /orgs/{org}`, `GET …` | served | D: `GET /personal_access_tokens/self` ([personal_access_tokens](https://docs.gitlab.com/api/personal_access_tokens/)) | not yet read |
| `reachable` | P R: `GET /user/repos` | served | P R: `GET /user/repos` | served | not yet read | not yet read |
| `repositories` | P: `GET /orgs/{org}/repos` | not served | P R: `GET /orgs/{org}/repos` | served | D: `GET /groups/:id/projects` ([groups](https://docs.gitlab.com/api/groups/)) | not yet read |
| `installation` | P R: `GET /installation/repositories` | served | P: none in the description | not served | not yet read | not yet read |
| `revision` | P R: `GET …`, `GET …/commits` | served | P R: `GET …`, `GET …/commits` | served | D: `GET /projects/:id`, `GET /projects/:id/repository/branches/:branch` ([projects](https://docs.gitlab.com/api/projects/), [branches](https://docs.gitlab.com/api/branches/)) | not yet read |
| `host-keys` | P R: `GET /meta` | served | P: none in the description | not served | not yet read | not yet read |

## Administration (`Admin 2.0`)

| Function | GitHub offers | GitHub adapter | Forgejo offers | Forgejo adapter | GitLab offers | Bitbucket Data Center offers |
|---|---|---|---|---|---|---|
| `deploy-keys` | P R: `GET …/keys`, `POST …/keys`, `DELETE …/keys/{key_id}` | served | P R: `GET …/keys`, `POST …/keys`, `DELETE …/keys/{id}` | served | D: `GET /projects/:id/deploy_keys`, `POST /projects/:id/deploy_keys`, `DELETE /projects/:id/deploy_keys/:key_id` ([deploy_keys](https://docs.gitlab.com/api/deploy_keys/)) | not yet read |
| `repository-create` | P R: `POST /orgs/{org}/repos` | served | P R: `POST /orgs/{org}/repos` | served | D: `POST /projects` ([projects](https://docs.gitlab.com/api/projects/)) | not yet read |

## Issues (`Issues 3.0`)

| Function | GitHub offers | GitHub adapter | Forgejo offers | Forgejo adapter | GitLab offers | Bitbucket Data Center offers |
|---|---|---|---|---|---|---|
| `read` | P R: `GET …/issues`, `GET …/issues/{issue_number}`; R: a project's items by GraphQL `projectV2` | served | P: `GET …/issues`, `GET …/issues/{index}`; P: none in the description reads a project board | not served | D: `GET /projects/:id/issues`, `GET /projects/:id/issues/:issue_iid`, `GET /projects/:id/boards` ([issues](https://docs.gitlab.com/api/issues/), [boards](https://docs.gitlab.com/api/boards/)) | not yet read |
| `unlisted` | P R: `GET …/issues`; R: the board's issue ids by GraphQL | served | P: `GET …/issues` | not served | D: `GET /projects/:id/issues` ([issues](https://docs.gitlab.com/api/issues/)) | not yet read |
| `comments` | P R: `GET …/issues/{issue_number}/comments`, `POST …/issues/{issue_number}/comments` | served | P R: `GET …/issues/{index}/comments`, `POST …/issues/{index}/comments` | not served | D: `GET /projects/:id/issues/:iid/notes`, `POST /projects/:id/issues/:iid/notes` ([notes](https://docs.gitlab.com/api/notes/)) | not yet read |
| `labels` | P R: `GET …/labels`, `POST …/labels`, `PATCH …/labels/{name}`, `DELETE …/labels/{name}` | served | P R: `GET …/labels`, `POST …/labels`, `PATCH …/labels/{id}`, `DELETE …/labels/{id}` | not served | D: `GET /projects/:id/labels`, `POST /projects/:id/labels`, `PUT /projects/:id/labels/:label_id`, `DELETE /projects/:id/labels/:label_id` ([labels](https://docs.gitlab.com/api/labels/)) | not yet read |
| `execute` | P R: `POST …/issues`, `PATCH …/issues/{issue_number}`, `POST …/issues/{issue_number}/sub_issues`, `POST …/issues/{issue_number}/dependencies/blocked_by`; R: a board's field values by GraphQL | served | P: `POST …/issues`, `PATCH …/issues/{index}`, `POST …/issues/{index}/dependencies`; P: none in the description holds sub-issues | not served | D: `POST /projects/:id/issues`, `PUT /projects/:id/issues/:issue_iid`, `POST /projects/:id/issues/:iid/links` ([issues](https://docs.gitlab.com/api/issues/), [issue_links](https://docs.gitlab.com/api/issue_links/)) | not yet read |
| `attachments` | P: none in the description; R: an upload to `uploads.github.com`, and the body of `GET …/issues/{issue_number}` read as HTML for the address a file is served at | served | not yet read | not served | not yet read | not yet read |
