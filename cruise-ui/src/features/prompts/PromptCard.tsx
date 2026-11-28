import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { Building2, Eye, History, Loader2, Pencil, RotateCcw } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Tooltip } from "@/shared/ui/Tooltip";
import { cn } from "@/shared/ui/utils";
import { promptProblems, type PromptLevel, type PromptSource, type PromptTemplateView, type PromptVersion } from "./api";
import { usePromptDrafts } from "./drafts";
import { usePromptHistory, useResetPrompt, useSavePrompt } from "./hooks";
import { CopyButton, PromptTextModal } from "./PromptTextModal";
import { PROMPT_MAX_CHARS, formatWhen, lf, normalizePrompt, placeholderUse, sourceChipText } from "./text";

const BUTTON =
  "inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 transition-colors whitespace-nowrap disabled:opacity-50 disabled:hover:bg-surface";
const SMALL_PRIMARY =
  "inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50";
const SMALL_SECONDARY =
  "px-3 py-1.5 text-xs font-medium text-gray-700 bg-surface border border-gray-300 rounded-md hover:bg-gray-50 disabled:opacity-50";

/** The chip beside a prompt: where its text comes from, as [level]'s page says it. */
function PromptSourceChip({ source, level }: { source: PromptSource; level: PromptLevel }) {
  const text = sourceChipText(source, level);
  if (source === "BUILTIN") {
    return <span className="inline-flex items-center px-2 py-0.5 rounded-full border border-gray-200 text-gray-600 text-xs font-semibold">{text}</span>;
  }
  if (source === "ORG" && level === "PROJECT") {
    return (
      <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-gray-100 text-gray-700 text-xs font-semibold whitespace-nowrap">
        <Building2 className="w-3 h-3" aria-hidden="true" />
        {text}
      </span>
    );
  }
  return <span className="inline-flex items-center px-2 py-0.5 rounded-full bg-blue-50 text-blue-700 text-xs font-semibold">{text}</span>;
}

/** The text in a dialog: the built-in prompt, or a version of the history. */
type Viewing = { kind: "builtin" } | { kind: "version"; version: PromptVersion };

/**
 * One prompt on a level's page: where its text comes from, the text itself in an editor, its placeholders, and Save,
 * Cancel, Reset, History and — on a project's page — Preview. The text being edited is a draft kept by [draftId] outside
 * the card ({@link usePromptDrafts}), so leaving the tab loses nothing; Cancel brings back the saved text. A save the
 * server refuses lists its problems under the editor. The editor holds the text that applies — or, when the level's own
 * text can no longer be used (`own.problems`), that text, to fix. Without `canEdit` the card is read-only.
 */
export function PromptCard({
  view,
  level,
  draftId,
  organization,
  onChanged,
  onPreview,
}: {
  view: PromptTemplateView;
  level: PromptLevel;
  draftId: string;
  /** The organization's name: what a project follows, and whose default a reset brings back. */
  organization: string;
  /** Called after a save, a restore or a reset went through: the page may offer the change to running tasks. */
  onChanged?: () => void;
  /** Preview with the unsaved text, when there is one — a project's page only. */
  onPreview?: (draft: string | undefined) => void;
}) {
  const ids = useId();
  const editorId = `${ids}-editor`;
  const titleId = `${ids}-title`;
  const problemsId = `${ids}-problems`;
  const canEdit = view.canEdit;
  /** Why the level's own saved text is passed over for the level above; none normally. */
  const ownProblems = view.own?.problems ?? [];
  /** What the editor opens with, and Cancel brings back: the level's own text when it can't be used, to fix; else what applies. */
  const savedText = lf(ownProblems.length > 0 && view.own ? view.own.body : view.effective.body);
  /** The level's own version now: what an edit begun now is based on. */
  const currentBase = view.own?.version ?? null;
  const stored = usePromptDrafts((state) => state.drafts[draftId]);
  const putDraft = usePromptDrafts((state) => state.put);
  const text = stored?.text ?? savedText;
  // Compared as the server keeps a text: a blank line more at an end is no change, and a save it trims shows none.
  const dirty = stored !== undefined && normalizePrompt(stored.text) !== normalizePrompt(savedText);
  /** Somebody saved this level's prompt since the edit began: Save would be refused (409). */
  const stale = stored !== undefined && dirty && stored.baseVersion !== currentBase;

  const save = useSavePrompt();
  const reset = useResetPrompt();
  const [problems, setProblems] = useState<string[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const [confirmReset, setConfirmReset] = useState(false);
  const [historyOpen, setHistoryOpen] = useState(false);
  /** A version of the history asked to be restored: its row asks to confirm. */
  const [restoring, setRestoring] = useState<number | null>(null);
  const [viewing, setViewing] = useState<Viewing | null>(null);
  const history = usePromptHistory(level, view.key, historyOpen);

  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const resetRef = useRef<HTMLButtonElement>(null);
  /** Whether the person was in the editor: a placeholder is put at its cursor then, else at the end of the text. */
  const touched = useRef(false);
  /** Where the cursor goes once an inserted placeholder is in the text. */
  const caret = useRef<number | null>(null);
  const doneTimer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(doneTimer.current), []);

  useLayoutEffect(() => {
    const element = textareaRef.current;
    if (caret.current === null || !element) return;
    element.focus();
    element.setSelectionRange(caret.current, caret.current);
    caret.current = null;
  }, [text]);

  const flash = (message: string) => {
    setDone(message);
    window.clearTimeout(doneTimer.current);
    doneTimer.current = window.setTimeout(() => setDone(null), 3000);
  };

  const clearMessages = () => {
    setProblems(null);
    setError(null);
  };

  /**
   * The editor's text is [next]: a draft while it differs from the saved text, none once it is the same again; it keeps
   * the version it was begun from. The problems of the last save go — the placeholders' chips say what is still wrong.
   */
  const edit = (next: string) => {
    if (problems) setProblems(null);
    putDraft(
      draftId,
      next === savedText
        ? null
        : { text: next, baseVersion: stored?.baseVersion ?? currentBase, changed: normalizePrompt(next) !== normalizePrompt(savedText) },
    );
  };

  const insert = (name: string) => {
    const element = textareaRef.current;
    const token = `{{${name}}}`;
    const start = element && touched.current ? element.selectionStart : text.length;
    const end = element && touched.current ? element.selectionEnd : text.length;
    caret.current = start + token.length;
    touched.current = true;
    edit(text.slice(0, start) + token + text.slice(end));
  };

  const failed = (err: unknown, fallback: string) => {
    const listed = promptProblems(err);
    if (listed) setProblems(listed);
    else setError(apiErrorMessage(err, fallback));
  };

  // The draft itself is dropped by the save or the reset (its draftId), even when the person has left the page by then.
  const onSave = () => {
    if (!dirty) return;
    clearMessages();
    save.mutate(
      { key: view.key, level, body: text, baseVersion: stored?.baseVersion ?? currentBase, draftId },
      {
        onSuccess: (saved) => {
          flash(saved.own ? `Saved as version ${saved.own.version}` : "Saved");
          onChanged?.();
        },
        onError: (err) => failed(err, `Could not save ${view.title}.`),
      },
    );
  };

  const onCancel = () => {
    putDraft(draftId, null);
    clearMessages();
  };

  const onReset = () => {
    clearMessages();
    reset.mutate(
      { key: view.key, level, baseVersion: currentBase, draftId },
      {
        onSuccess: (now) => {
          setConfirmReset(false);
          flash(
            now.effective.source === "ORG"
              ? `Reset: this project follows ${organization}'s prompt`
              : level === "ORG"
                ? "Reset: projects without their own prompt use the built-in one"
                : "Reset: this project uses the built-in prompt",
          );
          onChanged?.();
        },
        onError: (err) => setError(apiErrorMessage(err, `Could not reset ${view.title}.`)),
      },
    );
  };

  const onRestore = (version: PromptVersion) => {
    if (version.body === null) return;
    clearMessages();
    save.mutate(
      { key: view.key, level, body: version.body, baseVersion: currentBase, draftId },
      {
        onSuccess: (saved) => {
          setRestoring(null);
          flash(saved.own ? `Version ${version.version} restored as version ${saved.own.version}` : `Version ${version.version} restored`);
          onChanged?.();
        },
        onError: (err) => {
          setRestoring(null);
          failed(err, `Could not restore version ${version.version}.`);
        },
      },
    );
  };

  const use = placeholderUse(text, view.placeholders);
  const differs =
    stored !== undefined || ownProblems.length > 0 ? normalizePrompt(text) !== normalizePrompt(view.builtin) : view.differsFromBuiltin;
  const tooLong = text.length > PROMPT_MAX_CHARS;
  const above = level === "ORG" ? "the built-in prompt" : `${organization}'s prompt — or the built-in one, where it has none`;
  const effective = view.effective;
  const saver = effective.updatedBy ?? (effective.source === "BUILTIN" ? null : "Cruise");

  return (
    <article aria-labelledby={titleId} className="bg-surface border border-gray-200 rounded-xl">
      <header className="flex flex-wrap items-start justify-between gap-x-6 gap-y-3 px-5 py-4 border-b border-gray-100">
        <div className="min-w-0 flex-[1_1_320px]">
          <div className="flex flex-wrap items-center gap-2">
            <h4 id={titleId} className="text-base font-semibold text-gray-900">
              <label htmlFor={editorId}>{view.title}</label>
            </h4>
            <PromptSourceChip source={effective.source} level={level} />
            {effective.version !== null && <span className="text-xs font-medium text-gray-500">v{effective.version}</span>}
            {dirty && (
              <span className="inline-flex items-center gap-1 rounded-full bg-amber-50 px-2 py-0.5 text-xs font-semibold text-amber-800">
                <Pencil className="h-3 w-3" aria-hidden="true" /> Unsaved changes
              </span>
            )}
          </div>
          {view.description && <p className="mt-1 text-[13px] leading-[18px] text-gray-600">{view.description}</p>}
          <p className="mt-1 text-xs text-gray-500">
            {effective.source === "BUILTIN"
              ? level === "ORG"
                ? "Cruise's built-in prompt: every project uses it until one is set here or in the project."
                : "Cruise's built-in prompt."
              : effective.source === "ORG" && level === "PROJECT"
                ? `Follows ${organization}'s prompt`
                : level === "ORG"
                  ? "The default for every project"
                  : "Set for this project"}
            {effective.source !== "BUILTIN" && saver && ` · saved by ${saver}`}
            {effective.source !== "BUILTIN" && effective.updatedAt && `, ${formatWhen(effective.updatedAt)}`}
            {differs ? (
              <>
                {" · "}Differs from the built-in prompt —{" "}
                <button type="button" onClick={() => setViewing({ kind: "builtin" })} className="font-medium text-blue-700 hover:text-blue-900">
                  Show built-in
                </button>
              </>
            ) : effective.source !== "BUILTIN" ? (
              " · Same text as the built-in prompt"
            ) : null}
          </p>
          {ownProblems.length > 0 && (
            <p role="alert" className="mt-2 rounded-md bg-amber-50 px-3 py-2 text-xs text-amber-900">
              Your saved text below can't be used right now — {ownProblems.map((problem) => problem.replace(/[.\s]+$/, "")).join("; ")}.
              Fix it and save, or reset to follow the level above.
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center justify-end gap-2">
          {onPreview && (
            <button type="button" onClick={() => onPreview(dirty ? text : undefined)} className={BUTTON}>
              <Eye className="w-3.5 h-3.5" /> Preview
            </button>
          )}
          <button type="button" onClick={() => setHistoryOpen((open) => !open)} aria-expanded={historyOpen} className={BUTTON}>
            <History className="w-3.5 h-3.5" /> History
          </button>
          {canEdit && (
            <button
              ref={resetRef}
              type="button"
              onClick={() => {
                clearMessages();
                setConfirmReset(true);
              }}
              disabled={!view.own || confirmReset}
              title={view.own ? undefined : level === "ORG" ? "The organization has no prompt of its own to reset" : "This project has no prompt of its own to reset"}
              className={BUTTON}
            >
              <RotateCcw className="w-3.5 h-3.5" /> Reset
            </button>
          )}
        </div>
      </header>

      {confirmReset && (
        <InlineConfirm
          className="mx-5 mt-3"
          question={`Reset ${view.title}? ${level === "ORG" ? "Every project without a prompt of its own then uses" : "This project then follows"} ${above}. The versions stay in History.${dirty ? " Your unsaved changes are discarded." : ""}`}
          pending={reset.isPending}
          onConfirm={onReset}
          onCancel={() => {
            setConfirmReset(false);
            // Back to Reset once it is enabled again.
            window.requestAnimationFrame(() => resetRef.current?.focus());
          }}
        />
      )}

      <div className="space-y-3 px-5 py-4">
        {view.placeholders.length > 0 && (
          <div>
            <div role="group" aria-label={`Placeholders of ${view.title}`} className="flex flex-wrap items-center gap-1.5">
              <span className="mr-1 text-xs font-medium text-gray-600">Placeholders</span>
              {view.placeholders.map((placeholder) => {
                const count = use.counts.get(placeholder.name) ?? 0;
                const missing = placeholder.required && count === 0;
                const repeated = placeholder.required && count > 1;
                const hint = `${placeholder.description}${placeholder.required ? " Required: must appear exactly once." : ""}${
                  missing ? " Missing from the text." : repeated ? ` Appears ${count} times.` : ""
                }${canEdit ? " Click to insert it at the cursor." : ""}`;
                const chip = cn(
                  "inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 font-mono text-[11.5px]",
                  missing
                    ? "border-red-300 bg-red-50 text-red-800"
                    : repeated
                      ? "border-amber-300 bg-amber-50 text-amber-900"
                      : placeholder.required
                        ? "border-blue-200 bg-blue-50 text-blue-800"
                        : "border-gray-200 bg-gray-50 text-gray-700",
                );
                const label = (
                  <>
                    {`{{${placeholder.name}}}`}
                    {placeholder.required && (
                      <span aria-hidden="true" className="font-sans font-bold">
                        *
                      </span>
                    )}
                  </>
                );
                return (
                  <Tooltip key={placeholder.name} content={hint}>
                    {canEdit ? (
                      <button type="button" onClick={() => insert(placeholder.name)} aria-label={`Insert {{${placeholder.name}}}. ${hint}`} className={cn(chip, "hover:border-blue-400")}>
                        {label}
                      </button>
                    ) : (
                      <span tabIndex={0} aria-label={`{{${placeholder.name}}}. ${hint}`} className={chip}>
                        {label}
                      </span>
                    )}
                  </Tooltip>
                );
              })}
            </div>
            <p className="mt-1 text-[11px] text-gray-500">
              <span className="font-bold">*</span> Required: the portal fills it with what the run needs, so it stays in the text
              exactly once.
            </p>
          </div>
        )}
        {use.stray.length > 0 && (
          <p className="text-xs text-red-700">
            {use.stray.map((stray, i) => (
              <span key={stray.written}>
                {i > 0 && "; "}
                <code className="font-mono">{stray.written}</code> is not a placeholder of this prompt
                {stray.suggestion ? (
                  <>
                    {" "}
                    — use <code className="font-mono">{stray.suggestion}</code>
                  </>
                ) : null}
              </span>
            ))}
            .{" "}
            {view.placeholders.length === 0
              ? "This prompt takes no placeholders: write the text without a name in double braces."
              : "Save refuses it."}
          </p>
        )}

        <textarea
          ref={textareaRef}
          id={editorId}
          value={text}
          onChange={(event) => {
            touched.current = true;
            edit(event.target.value);
          }}
          onFocus={() => {
            touched.current = true;
          }}
          readOnly={!canEdit}
          spellCheck={false}
          rows={16}
          aria-describedby={problems ? problemsId : undefined}
          aria-invalid={problems ? true : undefined}
          className={cn(
            "block w-full min-h-[200px] resize-y rounded-lg border px-3 py-2 font-mono text-[12.5px] leading-5 text-gray-800 focus:outline-none focus:ring-2 focus:ring-blue-500 focus:border-blue-500",
            canEdit ? "border-gray-300 bg-surface" : "border-gray-200 bg-gray-50",
            problems && "border-red-300",
          )}
        />

        {problems && (
          <div id={problemsId} role="alert" className="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-800">
            <p className="font-medium">Not saved:</p>
            <ul className="mt-1 list-disc space-y-0.5 pl-5">
              {problems.map((problem) => (
                <li key={problem}>{problem}</li>
              ))}
            </ul>
          </div>
        )}
        {error && <div role="alert" className="rounded-md border border-red-200 bg-red-50 p-2 text-xs text-red-800 whitespace-pre-wrap">{error}</div>}
        {stale && (
          <div className="flex flex-wrap items-center gap-2 rounded-md bg-amber-50 px-3 py-2 text-xs text-amber-900">
            <p className="min-w-0 flex-1">
              {view.own
                ? `Version ${view.own.version} was saved${view.own.updatedBy ? ` by ${view.own.updatedBy}` : ""} since you began editing`
                : "This prompt was reset since you began editing"}
              , so your text can't be saved over it. Copy your text, then Cancel to load the saved one and work from there.
            </p>
            <CopyButton text={text} target={textareaRef} label="Copy my text" />
          </div>
        )}

        <div className="flex flex-wrap items-center gap-2">
          {/* Without the right to edit, the page says so once, above the cards. */}
          {canEdit && (
            <>
              <button type="button" onClick={onSave} disabled={!dirty || stale || save.isPending} className={SMALL_PRIMARY}>
                {save.isPending && restoring === null && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                Save
              </button>
              <button type="button" onClick={onCancel} disabled={!dirty || save.isPending} className={SMALL_SECONDARY}>
                Cancel
              </button>
            </>
          )}
          {done && (
            <span role="status" className="text-xs text-green-700">
              {done}
            </span>
          )}
          <span className={cn("ml-auto text-[11px] tabular-nums", tooLong ? "font-medium text-red-700" : "text-gray-400")}>
            {text.length.toLocaleString()} / {PROMPT_MAX_CHARS.toLocaleString()} characters
          </span>
        </div>
      </div>

      {historyOpen && (
        <section aria-label={`History of ${view.title}`} className="border-t border-gray-100 px-5 py-4">
          <h5 className="text-sm font-semibold text-gray-900">History</h5>
          <p className="mt-0.5 text-xs text-gray-500">
            {level === "ORG" ? "The organization's versions" : "This project's versions"}, newest first. Restore saves a version as a new one.
          </p>
          {history.data ? (
            history.data.length === 0 ? (
              <p className="mt-2 text-[13px] text-gray-500">
                No versions yet: {level === "ORG" ? "the organization has always used the built-in prompt." : "this project has always followed the level above."}
              </p>
            ) : (
              <ol className="mt-2 divide-y divide-gray-100 rounded-lg border border-gray-200">
                {history.data.map((version, index) => {
                  const current = index === 0 && version.body !== null && view.own?.version === version.version;
                  return (
                    <li key={version.version} className="flex flex-wrap items-center gap-x-3 gap-y-2 px-3 py-2 text-[13px]">
                      <span className="font-mono text-xs font-semibold text-gray-900">v{version.version}</span>
                      {current && <span className="rounded-full bg-blue-50 px-2 py-0.5 text-[11px] font-semibold text-blue-700">Current</span>}
                      {version.body === null && (
                        <span className="text-gray-600">
                          Reset — {level === "ORG" ? "projects used the built-in prompt" : `followed ${organization}`}
                        </span>
                      )}
                      <span className="text-gray-700">{version.createdBy ?? "Cruise"}</span>
                      <span className="text-gray-500">{formatWhen(version.createdAt)}</span>
                      {version.body !== null && (
                        <span className="ml-auto flex items-center gap-2">
                          <button type="button" onClick={() => setViewing({ kind: "version", version })} className="text-xs font-medium text-blue-700 hover:text-blue-900">
                            View
                          </button>
                          {canEdit && !current && (
                            <button
                              type="button"
                              onClick={() => {
                                clearMessages();
                                setRestoring(version.version);
                              }}
                              disabled={restoring !== null}
                              className="text-xs font-medium text-blue-700 hover:text-blue-900 disabled:opacity-50"
                            >
                              Restore
                            </button>
                          )}
                        </span>
                      )}
                      {restoring === version.version && (
                        <div className="basis-full">
                          <InlineConfirm
                            question={`Save version ${version.version} as a new version of ${view.title}? It applies from the next run.${dirty ? " Your unsaved changes are discarded." : ""}`}
                            action="Restore"
                            pending={save.isPending}
                            onConfirm={() => onRestore(version)}
                            onCancel={() => setRestoring(null)}
                          />
                        </div>
                      )}
                    </li>
                  );
                })}
              </ol>
            )
          ) : history.error ? (
            <p className="mt-2 whitespace-pre-line text-[13px] text-red-700">
              {apiErrorMessage(history.error, "Could not read the history.")}{" "}
              <button type="button" onClick={() => void history.refetch()} className="font-medium underline">
                Retry
              </button>
            </p>
          ) : (
            <p className="mt-2 flex items-center gap-2 text-[13px] text-gray-500">
              <Loader2 className="h-4 w-4 animate-spin" /> Loading…
            </p>
          )}
        </section>
      )}

      {viewing?.kind === "builtin" && (
        <PromptTextModal
          title={`${view.title} — built-in`}
          subtitle="The prompt built into Cruise, which applies where neither the project nor the organization sets one."
          text={view.builtin}
          actions={
            canEdit ? (
              <button
                type="button"
                onClick={() => {
                  edit(lf(view.builtin));
                  setViewing(null);
                }}
                className={BUTTON}
              >
                Use in editor
              </button>
            ) : undefined
          }
          onClose={() => setViewing(null)}
        />
      )}
      {viewing?.kind === "version" && viewing.version.body !== null && (
        <PromptTextModal
          title={`${view.title} — version ${viewing.version.version}`}
          subtitle={`Saved by ${viewing.version.createdBy ?? "Cruise"}, ${formatWhen(viewing.version.createdAt)}`}
          text={viewing.version.body}
          actions={
            canEdit ? (
              <>
                <button
                  type="button"
                  onClick={() => {
                    edit(lf(viewing.version.body ?? ""));
                    setViewing(null);
                  }}
                  className={BUTTON}
                >
                  Use in editor
                </button>
                {view.own?.version !== viewing.version.version && (
                  <button
                    type="button"
                    onClick={() => {
                      clearMessages();
                      setRestoring(viewing.version.version);
                      setViewing(null);
                    }}
                    className={BUTTON}
                  >
                    <RotateCcw className="w-3.5 h-3.5" /> Restore…
                  </button>
                )}
              </>
            ) : undefined
          }
          onClose={() => setViewing(null)}
        />
      )}
    </article>
  );
}

/** An inline confirmation — no browser dialog: the question, the action and Cancel, which takes the focus as it opens. */
function InlineConfirm({
  question,
  action = "Reset",
  pending,
  onConfirm,
  onCancel,
  className,
}: {
  question: string;
  action?: string;
  pending: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  className?: string;
}) {
  const cancelRef = useRef<HTMLButtonElement>(null);
  useEffect(() => cancelRef.current?.focus(), []);
  return (
    <div
      onKeyDown={(event) => {
        if (event.key !== "Escape") return;
        event.preventDefault();
        onCancel();
      }}
      className={cn("flex flex-wrap items-center gap-3 rounded-lg bg-gray-50 px-4 py-3", className)}
    >
      <p className="text-sm text-gray-700">{question}</p>
      <button type="button" onClick={onConfirm} disabled={pending} className={SMALL_PRIMARY}>
        {pending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
        {action}
      </button>
      <button ref={cancelRef} type="button" onClick={onCancel} className={SMALL_SECONDARY}>
        Cancel
      </button>
    </div>
  );
}
