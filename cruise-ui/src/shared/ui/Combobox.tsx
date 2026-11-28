import { useEffect, useRef, useState } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { Check, ChevronDown, Loader2, Search } from "lucide-react";
import { cn } from "./utils";

export interface ComboboxPage {
  items: string[];
  total: number;
  hasMore: boolean;
  /** The source could not be read — an empty list then means "unknown", not "nothing there". */
  failed?: boolean;
}

/**
 * A dropdown for a list too long to hand over whole: it searches on the server and pulls the next page as the
 * operator scrolls. Built for the Jira label picker — that instance has some 600 labels, which as one flat
 * list is unusable and as one request is wasteful.
 *
 * Free text stays possible on purpose. A value can be legitimate before the source knows about it (a label
 * just created in Jira), and when the source cannot be read at all the field must not become a dead end.
 */
export function Combobox({
  value,
  onChange,
  fetchPage,
  queryKey,
  disabled = false,
  placeholder,
  /** What one row is, for the counts: "labels", "statuses". */
  noun = "options",
}: {
  value: string;
  onChange: (value: string) => void;
  fetchPage: (query: string, page: number) => Promise<ComboboxPage>;
  queryKey: string;
  disabled?: boolean;
  placeholder?: string;
  noun?: string;
}) {
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState("");
  const [debounced, setDebounced] = useState("");
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);

  // One request per pause in typing, not per keystroke.
  useEffect(() => {
    const t = setTimeout(() => setDebounced(search.trim()), 250);
    return () => clearTimeout(t);
  }, [search]);

  useEffect(() => {
    if (!open) return;
    const onDocClick = (e: MouseEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("mousedown", onDocClick);
    document.addEventListener("keydown", onKey);
    inputRef.current?.focus();
    return () => {
      document.removeEventListener("mousedown", onDocClick);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);

  const query = useInfiniteQuery({
    queryKey: [queryKey, debounced],
    queryFn: ({ pageParam }) => fetchPage(debounced, pageParam),
    initialPageParam: 0,
    getNextPageParam: (last: ComboboxPage, pages) => (last.hasMore ? pages.length : undefined),
    enabled: open,
    staleTime: 60_000,
  });

  const items = query.data?.pages.flatMap((p) => p.items) ?? [];
  const total = query.data?.pages[0]?.total ?? 0;
  const failed = query.data?.pages[0]?.failed ?? false;
  const typed = search.trim();
  // Committing what was typed is only worth offering when it is not already an option on screen.
  const offerTyped = typed !== "" && !items.some((i) => i.toLowerCase() === typed.toLowerCase());

  const commit = (next: string) => {
    onChange(next);
    setOpen(false);
    setSearch("");
  };

  return (
    <div className="relative" ref={rootRef}>
      <button
        ref={triggerRef}
        type="button"
        disabled={disabled}
        onClick={() => setOpen((v) => !v)}
        className={cn(
          "input flex items-center justify-between gap-2 text-left",
          disabled && "opacity-60 cursor-not-allowed",
        )}
      >
        <span className={cn("truncate", !value && "text-gray-400")}>{value || placeholder || "Select…"}</span>
        <ChevronDown className="w-4 h-4 text-gray-400 flex-shrink-0" />
      </button>

      {open && (
        <div className="absolute z-30 mt-1 w-full rounded-lg border border-gray-200 bg-surface shadow-lg">
          <div className="flex items-center gap-2 border-b border-gray-100 px-2 py-1.5">
            <Search className="w-4 h-4 text-gray-400 flex-shrink-0" />
            <input
              ref={inputRef}
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && typed) {
                  e.preventDefault();
                  commit(typed);
                }
                // Escape closes this list and gives the focus back to its button — marked handled, so a form around it
                // does not take it too.
                if (e.key === "Escape") {
                  e.preventDefault();
                  setOpen(false);
                  triggerRef.current?.focus();
                }
              }}
              placeholder={`Search ${noun}…`}
              className="w-full py-1 text-sm outline-none"
            />
            {query.isFetching && <Loader2 className="w-4 h-4 text-gray-400 animate-spin flex-shrink-0" />}
          </div>

          <div
            className="max-h-64 overflow-y-auto py-1"
            onScroll={(e) => {
              const el = e.currentTarget;
              // Within a row of the bottom: pull the next page before the operator hits the end.
              if (el.scrollHeight - el.scrollTop - el.clientHeight < 48 && query.hasNextPage && !query.isFetchingNextPage) {
                query.fetchNextPage();
              }
            }}
          >
            {items.map((item) => (
              <button
                key={item}
                type="button"
                onClick={() => commit(item)}
                className="flex w-full items-center justify-between gap-2 px-3 py-1.5 text-left text-sm text-gray-700 hover:bg-blue-50"
              >
                <span className="truncate">{item}</span>
                {item === value && <Check className="w-4 h-4 text-blue-700 flex-shrink-0" />}
              </button>
            ))}

            {query.isFetchingNextPage && <p className="px-3 py-1.5 text-xs text-gray-400">Loading more…</p>}

            {!query.isLoading && items.length === 0 && (
              <p className="px-3 py-2 text-xs text-gray-400">
                {failed ? `Could not read the ${noun} — type the value instead.` : `No ${noun} match “${typed}”.`}
              </p>
            )}

            {offerTyped && (
              <button
                type="button"
                onClick={() => commit(typed)}
                className="flex w-full items-center gap-2 border-t border-gray-100 px-3 py-1.5 text-left text-sm text-blue-700 hover:bg-blue-50"
              >
                Use “{typed}”
              </button>
            )}
          </div>

          {total > 0 && (
            <p className="border-t border-gray-100 px-3 py-1 text-[11px] text-gray-400">
              {items.length} of {total} {noun}
            </p>
          )}
        </div>
      )}
    </div>
  );
}
