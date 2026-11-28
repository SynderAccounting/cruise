import type { DeliveryTaskResponse } from "../src/api/types.js";
import type { ServerCredentials, TokenStore } from "../src/config/credentials.js";

export class MemoryStore implements TokenStore {
  readonly servers = new Map<string, ServerCredentials>();

  async get(server: string): Promise<ServerCredentials | undefined> {
    return this.servers.get(server);
  }

  async set(server: string, credentials: ServerCredentials): Promise<void> {
    this.servers.set(server, credentials);
  }

  async remove(server: string): Promise<void> {
    this.servers.delete(server);
  }
}

export function jsonResponse(status: number, body: unknown, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", ...headers } });
}

export function redirectResponse(location: string): Response {
  return new Response(null, { status: 302, headers: { location } });
}

export function fakeJwt(claims: Record<string, unknown>): string {
  const encode = (value: unknown) => Buffer.from(JSON.stringify(value)).toString("base64url");
  return `${encode({ alg: "HS256", typ: "JWT" })}.${encode(claims)}.signature`;
}

/** A valid-looking access token that expires an hour from now. */
export function freshToken(now: number = Date.now()): string {
  return fakeJwt({ sub: "kate@acme.example", type: "access", exp: Math.floor(now / 1000) + 3600 });
}

export function task(overrides: Partial<DeliveryTaskResponse> = {}): DeliveryTaskResponse {
  return {
    id: "11111111-1111-1111-1111-111111111111",
    issueKey: "ACME-2291",
    summary: "Add Shopify refund reason to summary sync",
    issueType: "Story",
    phase: "IMPLEMENT",
    phaseStatus: "RUNNING",
    phases: ["RESEARCH", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"],
    startedBy: "kate@acme.example",
    assignee: "Kate Example",
    assigneeEmail: "kate@acme.example",
    operatorEmail: "kate@acme.example",
    lastActivityAt: "2026-10-02T11:33:00Z",
    updatedAt: "2026-10-02T11:33:00Z",
    preparingSince: null,
    jiraStatus: "In Progress",
    jiraLabels: ["AI"],
    jiraTransitionError: null,
    githubTokenError: null,
    reworkWarning: null,
    queued: false,
    autopilot: false,
    approvableDespiteFailure: false,
    canActOnQa: false,
    reviewByAgent: false,
    currentRepoIndex: 0,
    reworkRepos: null,
    externalRun: null,
    repoTargets: [
      {
        repo: "core",
        branch: "feature/ACME-2291",
        branchCreated: true,
        prUrl: "https://github.com/acme-org/core/pull/8841",
        approvalCount: 1,
        humanApprovalCount: 1,
        prState: "OPEN",
        prConflicts: false,
        prUnresolvedThreads: 0,
        prCiState: "SUCCESS",
      },
      {
        repo: "web",
        branch: "feature/ACME-2291",
        branchCreated: true,
        prUrl: null,
        approvalCount: 0,
        humanApprovalCount: 0,
        prState: null,
        prConflicts: null,
        prUnresolvedThreads: null,
        prCiState: null,
      },
    ],
    phaseTimings: [
      { phase: "RESEARCH", startedAt: "2026-10-01T09:00:00Z", completedAt: "2026-10-01T09:40:00Z" },
      { phase: "PLAN", startedAt: "2026-10-01T10:00:00Z", completedAt: "2026-10-01T10:30:00Z" },
      { phase: "IMPLEMENT", startedAt: "2026-10-02T11:20:00Z", completedAt: null },
    ],
    feedbackHistory: [],
    ...overrides,
  };
}
