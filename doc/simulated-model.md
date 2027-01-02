# Simulated Model

`porelo-simulated-model` is a small test program that answers a real agent program in place of Anthropic's Messages
API. The answers come from files beside the test, so a test uses no provider's tokens and takes the same course each
time. It is for tests only, and nothing of Porelo is in it.

## Starting it

```
java -cp <class path> org.fuin.porelo.simulated.model.Main \
    --answers work.yml --answers title.yml \
    --certificate model.pem --key model-key.pem \
    --results <folder> --port 0
```

- `--answers` names a file of answers and may be given several times.
- `--certificate` and `--key` are PEM files, the key in PKCS#8 (`BEGIN PRIVATE KEY`), as `openssl req -x509 -nodes`
  writes them. The program makes none.
- `--results` is the folder for its results. It is made when it is missing, and the program refuses one that already
  holds results.
- `--port` is the port on 127.0.0.1, 0 for a free one.

It needs Java 25 with the module `jdk.httpserver`, which a runtime of `java.se` alone does not hold.

The program runs until it is stopped. Wrong arguments or a file it cannot use end it with exit code 2 and a message on
standard error.

## Files of answers

A file is YAML with up to three lists. A field the program does not know is refused. The names of conversations,
requests and refusals are unique over all files, the names of answers within their conversation.

```yaml
conversations:
  - name: greeting
    first: "Add a greeting to the program"
    answers:
      - name: read the program
        newest: "Add a greeting to the program"
        calls:
          - tool: Bash
            input:
              command: cat src/Main.java
      - name: say it is done
        newest: "class Main"
        text: The greeting is there.
  - name: waiting
    first: "Wait for the build"
    answers:
      - name: wait
        newest: ""
        text: I am waiting.
        calls:
          - tool: Bash
            input:
              command: sleep 60
        repeat: true
requests:
  - name: title
    method: POST
    path: /v1/messages
    holds: "Write the title"
    text: Add a greeting
  - name: models
    method: GET
    path: /v1/models
    json: {data: [], has_more: false}
  - name: hello
    method: HEAD
    path: /api/hello
    repeat: true
refused:
  - name: key of the stub agent
    key: invented-key-that-is-refused
  - name: refused conversation
    first: "Do what is refused"
```

- **A conversation** is known by `first`, a text in the system prompt or in a message before the first answer. Each
  answer names in `newest` a text that must stand in what came after the last answer: the person's words or the results
  of tools. An empty text fits everything. It gives a `text`, `calls` of tools, or both, the text first. Nothing in
  them is replaced but the values the answer names.
- **A value** is a text known only during the run, such as a file name or an id. See [Values](#values).
- **Each answer is used once** in a run of the program. A second use is a missing answer, and its message names the
  answer and says that it was used already; so a request sent twice is seen. `repeat: true` on an answer, or on an
  entry of `requests`, allows any number of uses. On the last answer of a conversation it also serves every further
  place. Each of these requests must still hold the answer's `newest` text.
- **The place in a conversation** is the number of answers the request itself holds. The first answer is for a request
  that holds none; several messages of the agent in a row count as one answer. The program counts no requests, so conversations side by side do not disturb each other.
- **`requests`** are those beside a conversation, known by method and path without the query. One to `/v1/messages`
  also names in `holds` a text of its system prompt or messages, and gives a `text`, `calls` or both; it is looked for only
  when the request offers no tools, and before the conversations. Any other gives `json`, and a `HEAD` gives nothing.
- **`refused`** names a `key`, compared with the header `x-api-key`, or a conversation by its `first`. Such a request is
  answered with status 401 and the provider's body, any number of times. Use an invented key.
- **A text that fits two entries** of a list gets no answer, since the order of the files decides nothing.

### Values

```yaml
conversations:
  - name: moving
    first: "Move the file"
    answers:
      - name: create the issue
        newest: "Move the file"
        values:
          - name: file
            find: 'the file (\S+)'
        calls:
          - tool: create
            input:
              title: "Move {{file}}"
      - name: start the issue
        newest: "created"
        values:
          - name: id
            find: '"id":"([^"]+)"'
        calls:
          - tool: start
            input:
              id: "{{id}}"
```

- `find` is a Java regular expression with exactly one group, and the group's text is the value. It is looked for only in
  what came after the last answer, as `newest` is; nothing before that answer is searched.
- `{{name}}` in the answer's `text`, or in any text of a call's `input`, is replaced by the value; the names of tools
  and of fields are not. A mark whose name the answer does not list stays as written.
- A name has only letters, digits, `-` and `_`. A value without a mark in its answer is refused at the start.
- An expression that finds nothing, or more than one different text, makes a missing answer whose message names the
  value. The same text found several times is one value.
- Only answers of `conversations` can have values.

## A missing answer

The first request without an answer is refused with status 400 and a message that names it. Every later request is
refused with status 400 too, a refused key included. Answers go out as server-sent events when the request asks for
`stream`, else as JSON, never compressed. Each names fixed token counts: 10 in, 5 out, and 0 for both counts of the cache.
The fields of a message stand in the provider's order, `model` first.

## Results

| File | What it holds |
|---|---|
| `address` | The address, such as `https://127.0.0.1:40123`, written once the program answers |
| `requests.jsonl` | One line of JSON for each request up to the first missing answer, in the order they came |
| `missing.json` | The first request without an answer; the file is there only when there is one |

A line of `requests.jsonl` always has three fields, `null` where there is nothing to say:

```json
{"conversation":"greeting","number":1,"answer":"read the program"}
{"conversation":null,"number":null,"answer":"title"}
{"conversation":"greeting","number":2,"answer":null}
```

`number` counts from 1. A refused request has the name of its refusal as `answer`. The last line above is a missing
answer. Each line is written before its request is answered. Conversations that run side by side mix in a different
order each time, so compare the lines of each conversation. That no answer is missing does not show that the agent
came to its end: a test also looks for the last answer it expects.

`missing.json` has the fields `method`, `path`, `conversation`, `number`, `newest` (the newest message, shortened) and
`message`, the sentence the agent program was given too. `address` and `missing.json` appear whole, never in part. No
file and no message holds a header or a key.
