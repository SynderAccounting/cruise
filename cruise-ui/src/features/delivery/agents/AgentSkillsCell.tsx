import type { ReactNode } from "react";
import { Check } from "lucide-react";
import type { AgentSkillsInfo } from "../api";
import { ENGINE } from "../engines";
import { phaseLabel } from "../phaseLabels";
import { checkedAgo } from "../task/model";

/** A muted line under the cell's word: the engine reported, and when. */
function Sub({ children }: { children: ReactNode }) {
  return <span className="mt-0.5 block text-xs text-gray-500">{children}</span>;
}

/** When the agent last reported its skills, as "Reported 4 min ago", the exact time on hover. */
function reportedText(at: string): ReactNode {
  return <span title={new Date(at).toLocaleString()}>Reported {checkedAgo(at)}</span>;
}

/** That the agent has every skill its phases use: [used] of them. */
function allText(used: number): string {
  if (used === 0) return "Its phases use no skills";
  return used === 1 ? "The one skill the phases use" : `All ${used} the phases use`;
}

/**
 * Whether an agent has the skills the project gives the phases it serves: it runs without skills — its engine is not
 * Claude; it has not reported them yet; it has all of them; or which it lacks, per phase, which then runs without them on
 * it. With when it reported. [engineName]: an engine's name by its id.
 */
export function AgentSkillsCell({ skills, engineName }: { skills: AgentSkillsInfo; engineName: (id: string) => string }) {
  const reported = skills.reportedAt ? reportedText(skills.reportedAt) : null;
  if (skills.engine && skills.engine !== ENGINE.claude) {
    return (
      <>
        <span className="text-gray-700">Runs without skills</span>
        <Sub>
          {engineName(skills.engine)}
          {reported && <> · {reported}</>}
        </Sub>
      </>
    );
  }
  if (!reported) return <span className="text-gray-500">Not reported yet</span>;
  if (skills.missing.length === 0) {
    return (
      <>
        <span className={skills.used > 0 ? "inline-flex items-center gap-1.5 font-medium text-success" : "text-gray-700"}>
          {skills.used > 0 && <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
          {allText(skills.used)}
        </span>
        <Sub>{reported}</Sub>
      </>
    );
  }
  const lacking = new Set(skills.missing.flatMap((phase) => phase.skills)).size;
  return (
    <>
      <span className="font-medium text-amber-700">
        {Math.max(0, skills.used - lacking)} of {skills.used} the phases use
      </span>
      <ul className="mt-0.5 flex flex-col gap-0.5 leading-snug text-gray-600">
        {skills.missing.map(({ phase, skills: names }) => (
          <li key={phase}>
            Missing: <span className="font-mono text-[13px] [overflow-wrap:anywhere]">{names.join(", ")}</span>. {phaseLabel(phase)} runs without{" "}
            {names.length === 1 ? "it" : "them"} on this agent.
          </li>
        ))}
      </ul>
      <Sub>{reported}</Sub>
    </>
  );
}
