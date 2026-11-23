package io.pipelogiq.sdk.core.diagnostics;

import java.util.Map;

/** Explicit diagnostic metadata supplied by an SDK error; never a request or response body. */
public interface DiagnosticDetails {
  Map<String, Object> diagnosticDetails();
}
