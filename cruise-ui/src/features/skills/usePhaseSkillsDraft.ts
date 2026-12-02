import { useCallback, useMemo, useState } from "react";
import { PROJECT_SECTION } from "@/features/settings/workspace/sections";
import type { CompanionChanges } from "@/features/settings/workspace/SettingsWorkspace";
import type { SkillMapping } from "./types";
import { useProjectSkills, useSaveProjectSkills } from "./hooks";
import { changeLines, knownOnly, mappingOf, sameMapping, skillFacts, type SkillFact } from "./mapping";

const NO_FACTS = new Map<string, SkillFact>();

/**
 * The open project's skills per phase as Phases & skills edits them: the saved mapping, the page's change of it — kept
 * while the person moves between sections, and back at the saved one it is no change — and, as the page's [companion]
 * changes, the bar's lines of it and its save with the page's Save changes. [enabled]: the person sees the project's settings.
 */
export function usePhaseSkillsDraft(enabled: boolean) {
  const query = useProjectSkills(enabled);
  const save = useSaveProjectSkills();
  const [edited, setEdited] = useState<SkillMapping | null>(null);
  const data = query.data;
  const saved = useMemo(() => (data ? mappingOf(data) : null), [data]);
  const facts = useMemo(() => (data ? skillFacts(data) : NO_FACTS), [data]);
  // A skill gone from the library since the change was made — read again after a refused save — drops out of it.
  const mapping = useMemo(() => (edited ? knownOnly(edited, facts) : saved), [edited, facts, saved]);
  const lines = useMemo(
    () => (saved && mapping ? changeLines(saved, mapping, (skillId) => facts.get(skillId)?.name ?? "a skill") : []),
    [saved, mapping, facts],
  );
  // Counted, so the page tells the person's change of the mapping from one a reading of the library made.
  const [edits, setEdits] = useState(0);
  const set = useCallback(
    (next: SkillMapping) => {
      setEdited(saved && sameMapping(next, saved) ? null : next);
      setEdits((count) => count + 1);
    },
    [saved],
  );
  const discard = useCallback(() => setEdited(null), []);
  const companion: CompanionChanges = {
    section: PROJECT_SECTION.skills,
    lines,
    edits,
    // Resolves once the project's skills are read again: the page drops the change on a mapping that already holds it.
    save: async () => {
      if (mapping) await save.mutateAsync(mapping);
    },
    discard,
  };
  return { query, data, saved, mapping, facts, set, companion };
}

export type PhaseSkillsDraft = ReturnType<typeof usePhaseSkillsDraft>;
