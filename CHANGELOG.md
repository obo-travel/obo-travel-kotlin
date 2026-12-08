# Changelog

## 0.1.0

First release.

- `OboTravelClient`: one `suspend` function for each of the 14 public search tools of the MCP server, with named, defaulted arguments, plus `callTool`, `listTools`, `initialize` and `ping`.
- `@Serializable` result classes with nullable fields and defaults. Unknown fields are ignored, missing ones keep their default, a field whose JSON type changes keeps its default, and every result keeps the structured answer in `raw`.
- Errors as a sealed `OboTravelException` with `ToolException` and `TransportException`, carrying `code`, `retryable` and `retryAfter`. Nothing retries or waits.
- Optional personal key sent in `X-OBO-Key`: refused over plain http to a remote host, never shown by `toString` or in exception text.
- Redirects are never followed and answers are capped at 8 MB. `java.net.http` on the JVM, `HttpURLConnection` where that is missing (as on Android), with the same rules; that path is tested on the JVM with `java.net.http` hidden, not yet on a device.
- `samples/jvm` (compiled with the build) and a source only Android sample in `samples/android`.
- A test suite that runs against an in-repo mock server.
