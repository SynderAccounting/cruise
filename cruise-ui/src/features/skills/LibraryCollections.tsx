import { useMemo, useRef, useState } from "react";
import { useDebouncedValue } from "@/shared/hooks/useDebouncedValue";
import { SkillCollectionCard } from "./collection/SkillCollectionCard";
import { LibraryFilter } from "./LibraryFilter";
import { sizeText } from "./library";
import { searchLibrary, searchWords } from "./skillSearch";
import type { SkillCollection, SkillLibrary } from "./types";

/** "1 skill", "3 skills". */
function count(n: number, noun: string): string {
  return n === 1 ? `1 ${noun}` : `${n} ${noun}s`;
}

/**
 * The library's collections, each on its card, under Search skills and a chip per collection: the cards show the skills
 * that match, of one collection or of all, and a search that matches nothing says so, with Clear search. Under them, what
 * holds for every skill: Claude sessions only, read-only, and the room the organization's skills take. [refusal]: why this
 * person may not change the library.
 */
export function LibraryCollections({
  library,
  organization,
  refusal,
  onRemove,
}: {
  library: SkillLibrary;
  organization: string;
  refusal: string | null;
  onRemove: (collection: SkillCollection, from: HTMLElement) => void;
}) {
  const [query, setQuery] = useState("");
  const [chosen, setChosen] = useState<string | null>(null);
  const searchInput = useRef<HTMLInputElement>(null);
  const { collections } = library;
  // A collection shown alone, then removed, leaves every collection in sight.
  const only = collections.find((collection) => collection.id === chosen) ?? null;
  const words = useMemo(() => searchWords(query), [query]);
  const shown = useMemo(() => searchLibrary(collections, words, only?.id ?? null), [collections, words, only]);
  const noMatch = shown.length === 0 ? `No skill ${only ? `in ${only.name} ` : ""}matches “${query.trim()}”.` : null;
  const skills = shown.reduce((sum, item) => sum + item.skills.length, 0);
  // What a screen reader hears once the typing pauses: what the search and the chip leave in sight.
  const announced = useDebouncedValue(
    words.length === 0 && !only ? "" : (noMatch ?? `${count(skills, "skill")} in ${count(shown.length, "collection")}.`),
    500,
  );
  const clearSearch = () => {
    setQuery("");
    searchInput.current?.focus();
  };

  return (
    <>
      <div className="space-y-4">
        <LibraryFilter collections={collections} query={query} chosen={only?.id ?? null} inputRef={searchInput} onQuery={setQuery} onChoose={setChosen} />
        <p role="status" className="sr-only">
          {announced}
        </p>
        {noMatch ? (
          <div className="flex flex-col items-center gap-2 rounded-xl border border-dashed border-gray-300 bg-surface px-6 py-8 text-center text-sm text-gray-600">
            <p className="[overflow-wrap:anywhere]">{noMatch}</p>
            <button type="button" onClick={clearSearch} className="min-h-11 px-2 font-medium text-link hover:underline tablet:min-h-8">
              Clear search
            </button>
          </div>
        ) : (
          <ul aria-label={`Skill collections of ${organization}`} className="flex flex-col gap-5">
            {shown.map((item) => (
              <li key={item.collection.id}>
                <SkillCollectionCard
                  collection={item.collection}
                  skills={item.skills}
                  refusal={refusal}
                  onRemove={(from) => onRemove(item.collection, from)}
                />
              </li>
            ))}
          </ul>
        )}
      </div>
      <p className="text-[13px] leading-relaxed text-gray-500">
        Skills work in Claude sessions only: a phase on Codex or Gemini runs without them. A project's sessions get only the skills its phases use, read-only.
        Removing a collection takes its skills out of every project's phases.
        {` The organization's skills take ${sizeText(library.usedBytes)} of the ${sizeText(library.roomBytes)} they may take together.`}
      </p>
    </>
  );
}
