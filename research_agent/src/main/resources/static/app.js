(() => {
  const sectionTitles = {
    overview: "Overview",
    products_services: "Products and services",
    business_model_customers: "Business model and customers",
    founders_leadership: "Founders and leadership",
    funding_financials: "Funding and financials",
    recent_news: "Recent news",
    competitors: "Competitors",
    risks_red_flags: "Risks and red flags"
  };
  const sectionOrder = [
    "overview",
    "products_services",
    "business_model_customers",
    "founders_leadership",
    "funding_financials",
    "recent_news",
    "competitors",
    "risks_red_flags"
  ];
  const terminalStates = new Set([
    "AWAITING_USER", "COMPLETED", "PARTIAL", "NOT_FOUND", "FAILED", "INTERRUPTED", "CANCELLED"
  ]);
  const element = (tag, text, className) => {
    const node = document.createElement(tag);
    if (text !== undefined && text !== null) node.textContent = String(text);
    if (className) node.className = className;
    return node;
  };
  const api = async (path, options = {}) => {
    const response = await fetch(path, options);
    if (!response.ok) {
      let detail = `Request failed (${response.status}).`;
      try {
        const problem = await response.json();
        detail = problem.detail || problem.title || detail;
      } catch {
        detail = `Request failed (${response.status}).`;
      }
      throw new Error(detail);
    }
    return response;
  };
  const safeHttpUrl = (value) => {
    try {
      const url = new URL(value);
      return url.protocol === "http:" || url.protocol === "https:" ? url.href : null;
    } catch {
      return null;
    }
  };
  const addLink = (parent, text, href, download = false) => {
    const link = element("a", text, "button-link");
    link.href = href;
    if (download) link.download = "";
    parent.append(link);
    return link;
  };

  async function loadDefaults() {
    try {
      const response = await api("/api/runs/defaults");
      const limits = await response.json();
      document.getElementById("max-tokens").value = limits.max_tokens;
      document.getElementById("max-cost").value = limits.max_cost_usd;
      document.getElementById("max-seconds").value = limits.max_seconds;
    } catch (error) {
      showError(error.message);
    }
  }

  function showError(message) {
    const target = document.getElementById("form-error");
    target.textContent = message;
    target.hidden = false;
  }

  async function createRun(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const data = new FormData(form);
    const request = {
      companyName: data.get("companyName"),
      website: data.get("website") || null,
      country: data.get("country") || null,
      nonInteractive: data.has("nonInteractive"),
      maxTokens: Number(data.get("maxTokens")),
      maxCostUsd: Number(data.get("maxCostUsd")),
      maxSeconds: Number(data.get("maxSeconds"))
    };
    document.getElementById("form-error").hidden = true;
    try {
      const response = await api("/api/runs", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(request)
      });
      const run = await response.json();
      window.location.assign(`/?runId=${encodeURIComponent(run.id)}`);
    } catch (error) {
      showError(error.message);
    }
  }

  function addRunAction(parent, label, action, className = "") {
    const button = element("button", label, className);
    button.type = "button";
    button.addEventListener("click", action);
    parent.append(button);
  }

  function renderActions(runId, run) {
    const actions = document.getElementById("run-actions");
    actions.replaceChildren();
    const path = `/api/runs/${encodeURIComponent(runId)}`;
    if (!terminalStates.has(run.state)) {
      addRunAction(actions, "Cancel run", async () => {
        try {
          await api(`${path}/cancel`, { method: "POST" });
          await loadRun(runId);
        } catch (error) {
          showRunMessage(error.message);
        }
      }, "button-secondary");
    }
    if (["PARTIAL", "FAILED", "INTERRUPTED"].includes(run.state)) {
      addRunAction(actions, "Resume run", async () => {
        try {
          await api(`${path}/resume`, { method: "POST" });
          await loadRun(runId);
        } catch (error) {
          showRunMessage(error.message);
        }
      });
    }
  }

  function showRunMessage(message) {
    const target = document.getElementById("run-reason");
    target.textContent = message;
    target.hidden = false;
  }

  function renderCandidates(runId, run) {
    const panel = document.getElementById("candidate-panel");
    const list = document.getElementById("candidate-list");
    list.replaceChildren();
    if (run.state !== "AWAITING_USER" || !run.candidates.length) {
      panel.hidden = true;
      return;
    }
    panel.hidden = false;
    for (const candidate of run.candidates) {
      const card = element("article", undefined, "candidate-card");
      card.append(element("h4", candidateDisplayName(candidate)));
      card.append(element("p", candidate.country || ""));
      card.append(element("p", candidate.selectionReason));
      addRunAction(card, "Choose this company", async () => {
        try {
          await api(`/api/runs/${encodeURIComponent(runId)}/clarify`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ candidateId: candidate.id })
          });
          await loadRun(runId);
        } catch (error) {
          showRunMessage(error.message);
        }
      });
      list.append(card);
    }
  }

  function candidateDisplayName(candidate) {
    const domain = String(candidate.domain || "").trim().toLowerCase().replace(/^www\./, "");
    if (!domain) return candidate.canonicalName;
    const firstLabel = domain.split(".", 1)[0];
    const displayName = firstLabel
      ? firstLabel.charAt(0).toUpperCase() + domain.slice(firstLabel.length)
      : domain;
    return `${displayName} (${domain})`;
  }

  function addSafeCitation(parent, source, citationNumbers) {
    const safeUrl = safeHttpUrl(source.url);
    if (!safeUrl) return;
    let number = citationNumbers.get(safeUrl);
    if (!number) {
      number = citationNumbers.size + 1;
      citationNumbers.set(safeUrl, number);
    }
    const link = element("a", `[${number}]`);
    link.href = safeUrl;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    link.title = source.title || safeUrl;
    parent.append(document.createTextNode(" "));
    parent.append(link);
  }

  function addClaim(parent, claim, citationNumbers, sourceDates = true) {
    const item = element("article", undefined, "claim-card");
    item.append(element("p", claim.text, "claim-text"));
    const citations = element("p", undefined, "citations");
    if (claim.sources?.length) {
      for (const source of claim.sources) {
        addSafeCitation(citations, source, citationNumbers);
        if (sourceDates && source.published_date) {
          citations.append(document.createTextNode(` (${source.published_date})`));
        }
      }
    } else {
      citations.append(element("span", "Not found in available sources", "not-found-note"));
    }
    item.append(citations);
    if (claim.verification?.status) {
      item.append(element("span", claim.verification.status, "verification-label"));
    }
    parent.append(item);
  }

  function renderConflict(parent, group, citationNumbers) {
    const box = element("div", undefined, "conflict-group");
    box.append(element("h4", "Conflicting source-backed claims"));
    const sides = element("div", undefined, "conflict-sides");
    for (const claim of group) {
      const side = element("article", undefined, "conflict-side");
      side.append(element("p", claim.text, "claim-text"));
      for (const source of claim.sources || []) {
        const details = [source.publisher, source.published_date].filter(Boolean).join(" · ");
        side.append(element("p", details || source.title || "Source"));
        const citations = element("p", undefined, "citations");
        addSafeCitation(citations, source, citationNumbers);
        side.append(citations);
      }
      sides.append(side);
    }
    box.append(sides);
    parent.append(box);
  }

  function renderBrief(brief, run, runId) {
    const panel = document.getElementById("brief-content");
    panel.replaceChildren();
    document.getElementById("brief-message").textContent =
      brief.status === "partial" ? `Partial brief. ${run.reason || ""}` : `Brief status: ${brief.status}.`;

    const entity = brief.resolved_entity;
    if (entity) {
      const header = element("header", undefined, "entity-header");
      header.append(element("h3", entity.canonical_name));
      if (entity.selection_reason) header.append(element("p", entity.selection_reason));
      panel.append(header);
    }
    if (run.unansweredQuestions?.length) {
      const unanswered = element("section", undefined, "unanswered");
      unanswered.append(element("h4", "Unanswered research questions"));
      const list = element("ul");
      for (const question of run.unansweredQuestions) {
        list.append(element("li", question.question));
      }
      unanswered.append(list);
      panel.append(unanswered);
    }

    const citationNumbers = new Map();
    const renderedConflicts = new Set();
    const allClaims = brief.sections.flatMap(section => section.claims || []);
    for (const sectionKey of sectionOrder) {
      const section = brief.sections.find(item => item.key === sectionKey);
      const sectionNode = element("section", undefined, "brief-section");
      sectionNode.append(element("h3", sectionTitles[sectionKey]));
      if (!section || section.status === "not_found") {
        sectionNode.append(element("p", "Not found in available sources", "not-found-note"));
      }
      for (const claim of section?.claims || []) {
        const groupId = claim.conflict_group_id;
        if (!groupId) {
          addClaim(sectionNode, claim, citationNumbers);
          continue;
        }
        if (renderedConflicts.has(groupId)) continue;
        renderedConflicts.add(groupId);
        renderConflict(
          sectionNode,
          allClaims.filter(item => item.conflict_group_id === groupId),
          citationNumbers);
      }
      panel.append(sectionNode);
    }

    const sourceList = new Map();
    for (const claim of allClaims) {
      for (const source of claim.sources || []) {
        const safeUrl = safeHttpUrl(source.url);
        if (safeUrl && !sourceList.has(safeUrl)) sourceList.set(safeUrl, source);
      }
    }
    const sources = element("section", undefined, "source-list");
    sources.append(element("h3", "Sources"));
    const sourceItems = element("ol");
    for (const [url, source] of sourceList) {
      const item = element("li");
      const link = element("a", source.title || url);
      link.href = url;
      link.target = "_blank";
      link.rel = "noopener noreferrer";
      item.append(link);
      item.append(document.createTextNode(
        ` · Retrieved ${source.retrieved_at || "date not recorded"}`));
      sourceItems.append(item);
    }
    sources.append(sourceItems);
    panel.append(sources);

    const usage = brief.usage || {};
    const verificationCounts = new Map();
    for (const claim of allClaims) {
      const status = claim.verification?.status || "unverified";
      verificationCounts.set(status, (verificationCounts.get(status) || 0) + 1);
    }
    const stats = [...verificationCounts].map(([key, count]) => `${key}: ${count}`).join(", ") || "none";
    panel.append(element(
      "footer",
      `Usage: ${usage.input_tokens || 0} input / ${usage.output_tokens || 0} output tokens · ` +
      `$${usage.estimated_cost_usd || "0"} · ${usage.elapsed_seconds || 0}s · ` +
      `${usage.searches || 0} searches · ${usage.pages_fetched || 0} pages fetched · ` +
      `${usage.pages_failed || 0} failed · Claims: ${usage.claims_extracted || 0} extracted, ` +
      `${usage.claims_supported || 0} supported, ${usage.claims_removed || 0} removed, ` +
      `${usage.claims_unverified || 0} unverified · Verification: ${stats}` +
      (usage.verification_failure_reason ? ` · ${usage.verification_failure_reason}` : ""),
      "usage-footer"));

    const links = document.getElementById("brief-links");
    links.replaceChildren();
    const base = `/api/runs/${encodeURIComponent(runId)}`;
    addLink(links, "Download brief.json", `${base}/brief.json`, true);
    addLink(links, "View brief.md", `${base}/brief.md`);
    addLink(links, "Open trace", `/trace.html?runId=${encodeURIComponent(runId)}`);
  }

  async function loadBrief(run, runId) {
    const message = document.getElementById("brief-message");
    try {
      const response = await api(`/api/runs/${encodeURIComponent(runId)}/brief.json`);
      const brief = await response.json();
      renderBrief(brief, run, runId);
    } catch (error) {
      document.getElementById("brief-content").replaceChildren();
      message.textContent = run.state === "CREATED" || !terminalStates.has(run.state)
        ? "Waiting for the research run to finish."
        : error.message;
    }
  }

  async function loadRun(runId, openStream = true) {
    const run = await (await api(`/api/runs/${encodeURIComponent(runId)}`)).json();
    document.getElementById("create-panel").hidden = true;
    document.getElementById("run-panel").hidden = false;
    document.getElementById("run-company").textContent =
      run.resolvedEntity?.canonical_name || run.companyInput?.name || "Research run";
    const badge = document.getElementById("run-status");
    badge.textContent = run.state;
    badge.className = `status-badge status-${String(run.state).toLowerCase()}`;
    const reason = document.getElementById("run-reason");
    reason.textContent = run.reason || "";
    reason.hidden = !run.reason;
    renderActions(runId, run);
    renderCandidates(runId, run);
    await loadBrief(run, runId);
    if (openStream) connectProgress(runId);
  }

  let eventSource;
  function connectProgress(runId) {
    if (eventSource) return;
    const list = document.getElementById("progress-list");
    eventSource = new EventSource(`/api/runs/${encodeURIComponent(runId)}/events`);
    const appendEvent = event => {
      const payload = JSON.parse(event.data);
      const item = element("li", `${payload.stage}: ${payload.message}`);
      list.append(item);
    };
    eventSource.addEventListener("progress", appendEvent);
    eventSource.addEventListener("done", event => {
      appendEvent(event);
      eventSource.close();
      eventSource = null;
      loadRun(runId, false).catch(error => showRunMessage(error.message));
    });
    eventSource.onerror = () => {
      if (eventSource) {
        const item = element("li", "Progress connection interrupted; reconnecting if the run is active.");
        list.append(item);
      }
    };
  }

  document.addEventListener("DOMContentLoaded", () => {
    document.getElementById("run-form").addEventListener("submit", createRun);
    const runId = new URLSearchParams(window.location.search).get("runId");
    if (runId) {
      document.getElementById("create-panel").hidden = true;
      document.getElementById("run-panel").hidden = false;
      loadRun(runId).catch(error => showRunMessage(error.message));
    } else {
      loadDefaults();
    }
  });
})();
