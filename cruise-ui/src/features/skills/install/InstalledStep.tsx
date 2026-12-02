import { SourceHoldings } from "../SourceHoldings";
import type { SkillCollection } from "../types";

/** Install skill's last step: how many skills the collection installed, where a project picks them up, and what it holds. */
export function InstalledStep({ collection }: { collection: SkillCollection }) {
  const ready = collection.skills.filter((skill) => skill.status === "READY").length;
  return (
    <>
      <p role="status" className="rounded-lg border border-green-200 bg-green-50 px-4 py-3 text-sm text-green-900">
        <strong>{ready === 1 ? "1 skill installed" : `${ready} skills installed`}</strong> as {collection.name}. A project's sessions use them once the
        project maps them to its phases, in its settings under Phases & skills.
      </p>
      <SourceHoldings name={collection.name} source={collection} skills={collection.skills.map((skill) => ({ ...skill, key: skill.id }))} />
    </>
  );
}
