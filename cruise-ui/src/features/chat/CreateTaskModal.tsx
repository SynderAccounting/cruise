import { useEffect, useMemo, useState, type ReactNode } from "react";
import { X, Sparkles, Loader2 } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { useAvailableRepos } from "@/features/delivery/hooks";
import { useCreateTaskFields, useGenerateChatSummary } from "./hooks";
import type { Chat, TaskCreateField } from "./api";

interface Props {
  chat: Chat;
  submitting: boolean;
  onClose: () => void;
  onSubmit: (vars: { title?: string; description?: string; fields: Record<string, unknown>; attachSummary: boolean }) => void;
}

export function CreateTaskModal({ chat, submitting, onClose, onSubmit }: Props) {
  const form = useCreateTaskFields(true);
  const gen = useGenerateChatSummary(chat.id);
  const { data: availableRepos } = useAvailableRepos();

  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [attachSummary, setAttachSummary] = useState(true);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [seeded, setSeeded] = useState(false);

  const fields = useMemo(() => form.data?.fields ?? [], [form.data]);

  // Seed field values once descriptors arrive: repos → chat repos, others → "".
  useEffect(() => {
    if (seeded || fields.length === 0) return;
    const init: Record<string, unknown> = {};
    for (const f of fields) init[f.fieldId] = f.repos ? [...chat.repoTargets] : (f.default ?? "");
    setValues(init);
    setSeeded(true);
  }, [fields, seeded, chat.repoTargets]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const missingRequired = useMemo(
    () => fields.some((f) => f.required && isEmpty(values[f.fieldId])),
    [fields, values],
  );

  const generate = () =>
    gen.mutate(undefined, {
      onSuccess: (s) => {
        setDescription(s.description);
        setTitle((t) => (t.trim() ? t : s.title));
      },
    });

  const create = () => {
    if (missingRequired || submitting) return;
    onSubmit({
      title: title.trim() || undefined,
      description: description.trim() || undefined,
      fields: values,
      attachSummary,
    });
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <div className="relative bg-surface rounded-xl shadow-xl w-full max-w-lg mx-4 max-h-[90vh] flex flex-col">
        <div className="flex items-center justify-between px-6 py-4 border-b border-gray-200">
          <h3 className="text-lg font-semibold text-gray-900">
            {form.data?.target === "CRUISE" ? "Create task" : "Create Jira task"}
            {form.data?.projectKey && (
              <span className="ml-2 text-xs font-medium text-blue-700 bg-blue-50 rounded px-1.5 py-0.5">
                {form.data.projectKey}
              </span>
            )}
          </h3>
          <button onClick={onClose} className="p-1 text-gray-400 hover:text-gray-600 rounded" aria-label="Close">
            <X className="w-5 h-5" />
          </button>
        </div>

        <div className="overflow-y-auto px-6 py-5 space-y-4">
          <Field label="Title">
            <input
              className="input w-full"
              placeholder="Defaults to the first line of the summary"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
            />
          </Field>

          <Field label="Description">
            <div className="mb-2">
              <button
                type="button"
                onClick={generate}
                disabled={gen.isPending}
                className="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 px-3 py-1.5 text-xs font-medium text-gray-700 hover:bg-gray-50 disabled:text-gray-300"
              >
                {gen.isPending ? (
                  <Loader2 className="w-3.5 h-3.5 animate-spin" />
                ) : (
                  <Sparkles className="w-3.5 h-3.5 text-blue-700" />
                )}
                {description ? "Regenerate summary" : "Generate summary"}
              </button>
              {gen.isError && <span className="ml-2 text-xs text-red-700">Could not generate — try again or type it in.</span>}
            </div>
            <textarea
              className="input w-full min-h-[140px]"
              placeholder='Click "Generate summary", or write the task description here.'
              value={description}
              onChange={(e) => setDescription(e.target.value)}
            />
          </Field>

          {form.isLoading && <div className="text-sm text-gray-500">Loading fields…</div>}
          {fields.map((f) => (
            <Field key={f.fieldId} label={f.label} required={f.required}>
              <FieldInput
                field={f}
                value={values[f.fieldId]}
                availableRepos={availableRepos ?? []}
                onChange={(v) => setValues((prev) => ({ ...prev, [f.fieldId]: v }))}
              />
            </Field>
          ))}

          {form.data?.target !== "CRUISE" && (
            <label className="flex items-center gap-2 text-sm text-gray-700">
              <input type="checkbox" checked={attachSummary} onChange={(e) => setAttachSummary(e.target.checked)} />
              Attach the chat's summary as a document (chat-summary.md)
            </label>
          )}
        </div>

        <div className="flex items-center justify-end gap-2 px-6 py-4 border-t border-gray-200">
          <button onClick={onClose} className="px-4 py-2 rounded-lg text-sm font-medium text-gray-700 hover:bg-gray-50">
            Cancel
          </button>
          <button
            onClick={create}
            disabled={missingRequired || submitting}
            className={cn(
              "inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-sm font-medium",
              missingRequired || submitting ? "bg-gray-100 text-gray-400" : "bg-blue-600 text-white hover:bg-blue-700 dark:hover:bg-blue-500",
            )}
          >
            {submitting && <Loader2 className="w-4 h-4 animate-spin" />}
            Create task
          </button>
        </div>
      </div>
    </div>
  );
}

function isEmpty(v: unknown): boolean {
  if (v == null) return true;
  if (Array.isArray(v)) return v.length === 0;
  if (typeof v === "string") return v.trim() === "";
  return false;
}

function Field({ label, required, children }: { label: string; required?: boolean; children: ReactNode }) {
  return (
    <div>
      <label className="block text-xs font-medium text-gray-600 mb-1">
        {label} {required && <span className="text-red-500">*</span>}
      </label>
      {children}
    </div>
  );
}

function FieldInput({
  field,
  value,
  availableRepos,
  onChange,
}: {
  field: TaskCreateField;
  value: unknown;
  availableRepos: string[];
  onChange: (v: unknown) => void;
}) {
  if (field.repos) {
    const selected = Array.isArray(value) ? (value as string[]) : [];
    const options = Array.from(new Set([...selected, ...availableRepos]));
    const toggle = (repo: string) =>
      onChange(selected.includes(repo) ? selected.filter((r) => r !== repo) : [...selected, repo]);
    return (
      <div className="flex flex-wrap gap-2">
        {options.map((repo) => (
          <button
            key={repo}
            type="button"
            onClick={() => toggle(repo)}
            className={cn(
              "px-2.5 py-1 rounded-full text-xs border transition-colors",
              selected.includes(repo)
                ? "bg-blue-600 text-white border-blue-600"
                : "bg-surface text-gray-600 border-gray-200 hover:bg-gray-50",
            )}
          >
            {repo}
          </button>
        ))}
        {options.length === 0 && <span className="text-xs text-gray-400">No repositories available.</span>}
      </div>
    );
  }
  if (field.type === "number") {
    return (
      <input
        type="number"
        className="input w-full"
        value={value == null ? "" : String(value)}
        onChange={(e) => onChange(e.target.value === "" ? "" : Number(e.target.value))}
      />
    );
  }
  if (field.type === "select" && field.options.length > 0) {
    return (
      <select className="input w-full" value={value == null ? "" : String(value)} onChange={(e) => onChange(e.target.value)}>
        <option value="">Select…</option>
        {field.options.map((o) => (
          <option key={o} value={o}>
            {o}
          </option>
        ))}
      </select>
    );
  }
  // text, or select with no configured options (graceful fallback)
  return <input className="input w-full" value={value == null ? "" : String(value)} onChange={(e) => onChange(e.target.value)} />;
}
