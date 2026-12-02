import type { Ref } from "react";
import { Search } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import type { SkillCollection } from "./types";

/**
 * Above the library's cards: Search skills — a skill's name or description, or its collection's name — and a chip per
 * collection with the skills it holds, after All with every skill. A chip shows its collection alone; pressed again, or
 * All, shows them all. [chosen]: the collection shown alone, null for all.
 */
export function LibraryFilter({
  collections,
  query,
  chosen,
  inputRef,
  onQuery,
  onChoose,
}: {
  collections: readonly SkillCollection[];
  query: string;
  chosen: string | null;
  inputRef: Ref<HTMLInputElement>;
  onQuery: (query: string) => void;
  onChoose: (collectionId: string | null) => void;
}) {
  const total = collections.reduce((sum, collection) => sum + collection.skills.length, 0);
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
      <label className="relative block min-w-0 flex-[1_1_260px] tablet:max-w-[360px]">
        <span className="sr-only">Search skills</span>
        <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-gray-500" aria-hidden="true" />
        <input
          ref={inputRef}
          type="search"
          autoComplete="off"
          spellCheck={false}
          placeholder="Search skills"
          value={query}
          onChange={(e) => onQuery(e.target.value)}
          className="input h-11 pl-9 tablet:h-10"
        />
      </label>
      <div role="group" aria-label="Filter by collection" className="flex flex-wrap gap-1.5">
        <Chip label="All" count={total} pressed={chosen === null} onClick={() => onChoose(null)} />
        {collections.map((collection) => (
          <Chip
            key={collection.id}
            label={collection.name}
            count={collection.skills.length}
            pressed={chosen === collection.id}
            onClick={() => onChoose(chosen === collection.id ? null : collection.id)}
          />
        ))}
      </div>
    </div>
  );
}

/** A toggle for one collection — or All — named with how many skills it holds. */
function Chip({ label, count, pressed, onClick }: { label: string; count: number; pressed: boolean; onClick: () => void }) {
  return (
    <button
      type="button"
      aria-pressed={pressed}
      onClick={onClick}
      className={cn(
        "inline-flex min-h-11 min-w-0 items-center gap-1.5 rounded-full border px-3 text-[13px] tablet:min-h-8",
        pressed ? "border-accent bg-accent-soft font-semibold text-link" : "border-border-strong bg-surface font-medium text-fg-2 hover:bg-gray-50",
      )}
    >
      <span className="min-w-0 [overflow-wrap:anywhere]">{label}</span>{" "}
      <span className={cn("tabular-nums", !pressed && "text-muted")}>{count}</span>
    </button>
  );
}
