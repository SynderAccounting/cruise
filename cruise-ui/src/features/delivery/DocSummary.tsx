import { useEffect, useId, useRef, useState } from "react";
import { AlertTriangle, Check, Copy, RefreshCw, Sparkles, X } from "lucide-react";
import { Markdown } from "@/shared/ui/Markdown";

/**
 * The short summary of a phase document, above the document: written by Claude when asked, and kept only while the card
 * is open. Lazy-loaded with the markdown renderer it draws the list with.
 */
export function DocSummary({
  fileName,
  text,
  error,
  newer,
  onRegenerate,
  onClose,
}: {
  fileName: string;
  /** The summary — with no error either, it is still being written. */
  text?: string;
  error?: string;
  /** Written from a newer text of the document than the tab shows yet, while the tab reads it again. */
  newer?: boolean;
  onRegenerate: () => void;
  onClose: () => void;
}) {
  const headingId = useId();
  const [copied, setCopied] = useState<"copied" | "failed" | null>(null);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  const writing = text === undefined && error === undefined;

  const copy = async () => {
    if (text === undefined) return;
    let outcome: "copied" | "failed" = "copied";
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // A browser that refuses the clipboard still shows the text, to select by hand.
      outcome = "failed";
    }
    setCopied(outcome);
    window.clearTimeout(timer.current);
    timer.current = window.setTimeout(() => setCopied(null), 2000);
  };

  return (
    <section
      aria-labelledby={headingId}
      className="max-h-64 flex-shrink-0 overflow-y-auto border-b border-violet-100 bg-violet-50/40 px-4 py-3"
    >
      <div className="mb-2 flex items-center justify-between gap-2">
        <h3 id={headingId} className="flex items-center gap-1.5 text-xs font-semibold text-gray-700">
          <Sparkles className="h-3.5 w-3.5 text-violet-500" /> Short summary
        </h3>
        <div className="flex items-center gap-1">
          {text !== undefined && (
            <button
              type="button"
              onClick={() => void copy()}
              className="inline-flex items-center gap-1 rounded px-2 py-1 text-xs text-gray-500 transition-colors hover:bg-violet-100 hover:text-violet-800"
              title="Copy the summary as markdown"
            >
              {copied === "copied" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}{" "}
              {copied === "copied" ? "Copied" : copied === "failed" ? "Copy failed" : "Copy"}
            </button>
          )}
          {!writing && (
            <button
              type="button"
              onClick={onRegenerate}
              className="inline-flex items-center gap-1 rounded px-2 py-1 text-xs text-gray-500 transition-colors hover:bg-violet-100 hover:text-violet-800"
              title="Write the summary again"
            >
              <RefreshCw className="h-3.5 w-3.5" /> {error === undefined ? "Regenerate" : "Try again"}
            </button>
          )}
          <button
            type="button"
            onClick={onClose}
            aria-label="Close the summary"
            title="Close the summary"
            className="rounded p-1 text-gray-400 transition-colors hover:bg-violet-100 hover:text-gray-600"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>
      {/* Announced when the summary or the error arrives, for whoever cannot see the spinner stop. */}
      <div aria-live="polite" aria-busy={writing}>
        {writing ? (
          <p className="flex items-center gap-2 text-sm text-gray-500">
            <RefreshCw className="h-4 w-4 animate-spin" /> Summarizing {fileName}… usually 10–30 s
          </p>
        ) : error !== undefined ? (
          <p className="flex items-start gap-2 whitespace-pre-line text-sm text-amber-800">
            <AlertTriangle className="mt-0.5 h-4 w-4 flex-shrink-0" /> {error}
          </p>
        ) : (
          <div className="[&>ul:last-child]:mb-0 [&>p:last-child]:mb-0">
            {newer && (
              <p className="mb-2 flex items-center gap-1.5 text-xs text-gray-500">
                <RefreshCw className="h-3 w-3 animate-spin" /> Written from a newer version of {fileName} — refreshing the document…
              </p>
            )}
            {/* No picture is loaded: the summary is of a document anyone could write into, and an image is a request to any host. */}
            <Markdown content={text ?? ""} renderImage={(_, alt) => alt} />
          </div>
        )}
      </div>
    </section>
  );
}
