import { useEffect, useId, useRef, useState, type ReactNode, type RefObject } from "react";
import { Check, Copy, Loader2, X } from "lucide-react";

/**
 * Copy [text]. Where the browser refuses the clipboard (an address without https, a permission denied), the text in
 * [target] — an element, or a text field — is selected instead, for the person to copy by hand.
 */
export function CopyButton({ text, target, label = "Copy" }: { text: string; target: RefObject<HTMLElement | null>; label?: string }) {
  const [status, setStatus] = useState<"idle" | "copied" | "selected">("idle");
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);

  const copy = async () => {
    let outcome: "copied" | "selected" = "copied";
    try {
      if (!navigator.clipboard) throw new Error("No clipboard");
      await navigator.clipboard.writeText(text);
    } catch {
      outcome = "selected";
      const element = target.current;
      const selection = window.getSelection();
      if (element instanceof HTMLTextAreaElement || element instanceof HTMLInputElement) {
        element.focus();
        element.select();
      } else if (element && selection) {
        const range = document.createRange();
        range.selectNodeContents(element);
        selection.removeAllRanges();
        selection.addRange(range);
      }
    }
    setStatus(outcome);
    window.clearTimeout(timer.current);
    timer.current = window.setTimeout(() => setStatus("idle"), outcome === "copied" ? 2000 : 6000);
  };

  return (
    <span className="inline-flex items-center gap-2">
      {status === "selected" && (
        <span role="status" className="text-xs text-amber-700">
          Selected — press Ctrl+C (⌘C on a Mac) to copy
        </span>
      )}
      <button
        type="button"
        onClick={() => void copy()}
        className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50"
      >
        {status === "copied" ? <Check className="w-3.5 h-3.5 text-green-700" /> : <Copy className="w-3.5 h-3.5" />}
        {status === "copied" ? "Copied" : label}
      </button>
    </span>
  );
}

/**
 * A prompt's whole text, read-only, in a large dialog with Copy: a version of a template, the built-in text, a preview, a
 * run's prompt. [text] undefined is still loading — or, with [error], could not be read; with [idle], there is nothing to
 * read yet. [before] shows above the text (a task picker, a list of problems); [actions] beside Copy. Esc and the
 * backdrop close it, and the focus goes back to where it was.
 */
export function PromptTextModal({
  title,
  subtitle,
  text,
  error,
  idle,
  loadingText = "Loading…",
  before,
  actions,
  onClose,
}: {
  title: string;
  subtitle?: ReactNode;
  text?: string;
  error?: ReactNode;
  idle?: ReactNode;
  loadingText?: string;
  before?: ReactNode;
  actions?: ReactNode;
  onClose: () => void;
}) {
  const titleId = useId();
  const dialogRef = useRef<HTMLDivElement>(null);
  const textRef = useRef<HTMLPreElement>(null);
  // What had the focus as the dialog opened — taken while it first renders, before a field inside takes the focus.
  const [opener] = useState(() => (document.activeElement instanceof HTMLElement ? document.activeElement : null));

  useEffect(() => {
    const dialog = dialogRef.current;
    if (dialog && !dialog.contains(document.activeElement)) dialog.focus();
    return () => opener?.focus();
  }, [opener]);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !event.defaultPrevented) onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
        className="relative mx-4 flex max-h-[90vh] w-full max-w-5xl flex-col rounded-xl bg-surface shadow-xl focus:outline-none"
      >
        <div className="flex items-start justify-between gap-4 border-b border-gray-200 px-6 py-4">
          <div className="min-w-0">
            <h3 id={titleId} className="text-lg font-semibold text-gray-900">
              {title}
            </h3>
            {subtitle && <div className="mt-0.5 text-sm text-gray-600">{subtitle}</div>}
          </div>
          <button type="button" onClick={onClose} className="rounded p-1 text-gray-400 hover:text-gray-600" aria-label="Close">
            <X className="h-5 w-5" />
          </button>
        </div>
        {before && <div className="border-b border-gray-100 px-6 py-3">{before}</div>}
        <div className="min-h-0 flex-1 overflow-y-auto bg-gray-50 px-6 py-4">
          {text !== undefined ? (
            <pre ref={textRef} className="whitespace-pre-wrap break-words font-mono text-[12.5px] leading-5 text-gray-800">
              {text}
            </pre>
          ) : error ? (
            <div className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-800">{error}</div>
          ) : idle ? (
            <div className="text-sm text-gray-500">{idle}</div>
          ) : (
            <p className="flex items-center gap-2 text-sm text-gray-500">
              <Loader2 className="h-4 w-4 animate-spin" /> {loadingText}
            </p>
          )}
        </div>
        {(text !== undefined || actions) && (
          <div className="flex flex-wrap items-center justify-end gap-2 border-t border-gray-200 px-6 py-3">
            {text !== undefined && (
              <span className="mr-auto text-xs text-gray-500">{text.length.toLocaleString()} characters</span>
            )}
            {actions}
            {text !== undefined && <CopyButton text={text} target={textRef} />}
          </div>
        )}
      </div>
    </div>
  );
}
