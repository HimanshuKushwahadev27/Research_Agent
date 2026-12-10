(() => {
  const element = (tag, text, className) => {
    const node = document.createElement(tag);
    if (text !== undefined && text !== null) node.textContent = String(text);
    if (className) node.className = className;
    return node;
  };

  function detailCell(event) {
    const cell = element("td");
    for (const [label, value] of [["Input", event.input], ["Output", event.output]]) {
      const details = element("details");
      details.append(element("summary", label));
      const text = value || "";
      const preview = text.length > 4000 ? `${text.slice(0, 4000)}\n[Viewer preview truncated]` : text;
      details.append(element("pre", preview));
      cell.append(details);
    }
    if (event.error) cell.append(element("p", event.error, "error-message"));
    return cell;
  }

  async function renderTrace(runId) {
    document.getElementById("trace-run-id").textContent = `Run ${runId}`;
    const exportLink = document.getElementById("trace-export");
    exportLink.href = `/api/runs/${encodeURIComponent(runId)}/trace`;
    exportLink.download = `trace-${runId}.json`;
    try {
      const response = await fetch(`/api/runs/${encodeURIComponent(runId)}/trace`);
      if (!response.ok) {
        let detail = `Trace request failed (${response.status}).`;
        try {
          const problem = await response.json();
          detail = problem.detail || problem.title || detail;
        } catch {
          detail = `Trace request failed (${response.status}).`;
        }
        throw new Error(detail);
      }
      const events = await response.json();
      const rows = document.getElementById("trace-rows");
      for (const event of events) {
        const row = element("tr");
        const kind = String(event.type || "").toUpperCase();
        const status = String(event.status || "").toUpperCase();
        if (kind === "INJECTION_FLAGGED"
                || (kind === "WEB_CONTENT_INJECTION_SCAN" && status === "FLAGGED")) {
          row.classList.add("trace-warning");
        }
        if (kind === "BLOCKED_SSRF" || status === "BLOCKED_SSRF" || status === "UNSAFE_URL") {
          row.classList.add("trace-blocked");
        }
        if (status === "ERROR" || (event.error && status !== "UNSAFE_URL" && status !== "BLOCKED_SSRF")) {
          row.classList.add("trace-error");
        }
        row.append(element("td", event.type));
        row.append(element("td", event.tool));
        row.append(element("td", event.status));
        row.append(element("td", `${event.inputTokens || 0} / ${event.outputTokens || 0}`));
        row.append(element("td", `${event.latencyMs || 0} ms`));
        row.append(detailCell(event));
        rows.append(row);
      }
    } catch (error) {
      const message = document.getElementById("trace-error");
      message.textContent = error.message;
      message.hidden = false;
    }
  }

  document.addEventListener("DOMContentLoaded", () => {
    const runId = new URLSearchParams(window.location.search).get("runId");
    if (runId) {
      renderTrace(runId);
    } else {
      const message = document.getElementById("trace-error");
      message.textContent = "A runId query parameter is required.";
      message.hidden = false;
    }
  });
})();
