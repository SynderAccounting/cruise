/** A brief an agent works from: its key, its button's label, its modal's title, and the phase its family is named after. */
export interface AgentBrief {
  key: string;
  label: string;
  title: string;
  phase: string;
}

/**
 * The briefs an agent works from, one per family of phases. The portal serves them: an agent reads its own with its token
 * (GET /api/agent/brief) and these buttons show the same text, rendered with this portal's address — what is read here is
 * what the deployed portal says, not a copy somebody saved months ago.
 *
 * One entry per family: a new one is this list plus its markdown file in the service's resources/agent-briefs.
 */
export const BRIEFS: AgentBrief[] = [
  {
    key: "analyst",
    label: "Analyst agent brief",
    title: "Cruise external agent — the ANALYST brief",
    phase: "RESEARCH",
  },
  {
    key: "implement",
    label: "Developer agent brief",
    title: "Cruise external agent — the IMPLEMENT brief",
    phase: "IMPLEMENT",
  },
  {
    key: "qa",
    label: "QA agent brief",
    title: "Cruise external agent — the QA brief",
    phase: "TESTING",
  },
];
