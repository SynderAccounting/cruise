import { cn } from "@/shared/ui/utils";
import { MAX_ARCHIVE_MB } from "../library";

/**
 * A public GitHub repository's address — [label] names what it holds — with what is wrong with it, or [help], under it
 * ([helpId]).
 */
export function GitHubAddressField({
  label = "Repository address",
  help = "Public repositories only. Cruise pins the commit it reads: an update is your choice, never automatic.",
  url,
  problem,
  helpId,
  disabled,
  onChange,
}: {
  label?: string;
  help?: string;
  url: string;
  problem: string | null;
  helpId: string;
  disabled: boolean;
  onChange: (url: string) => void;
}) {
  return (
    <label className="block">
      <span className="mb-1 block text-sm font-medium text-gray-700">{label}</span>
      <input
        type="url"
        inputMode="url"
        autoFocus
        autoComplete="off"
        spellCheck={false}
        required
        disabled={disabled}
        placeholder="https://github.com/owner/repository"
        value={url}
        aria-invalid={problem !== null}
        aria-describedby={helpId}
        onChange={(e) => onChange(e.target.value)}
        className="input h-11 font-mono tablet:h-10"
      />
      <span id={helpId} className={cn("mt-1 block text-xs", problem ? "text-red-700" : "text-gray-600")}>
        {problem ?? help}
      </span>
    </label>
  );
}

/** A .zip to upload, with the file chosen — or what is wrong with it — under it ([helpId]). */
export function ArchiveField({
  file,
  problem,
  helpId,
  disabled,
  onChange,
}: {
  file: File | null;
  problem: string | null;
  helpId: string;
  disabled: boolean;
  onChange: (file: File | null) => void;
}) {
  return (
    <label className="block">
      <span className="mb-1 block text-sm font-medium text-gray-700">Archive</span>
      {/* A file input cannot be given its file back: one chosen before Back is shown beside it. */}
      <input
        type="file"
        accept=".zip,application/zip"
        required={!file}
        disabled={disabled}
        aria-invalid={problem !== null}
        aria-describedby={helpId}
        onChange={(e) => onChange(e.target.files?.[0] ?? null)}
        className="block w-full min-w-0 text-sm text-gray-700 file:mr-3 file:h-10 file:rounded-lg file:border-0 file:bg-gray-100 file:px-4 file:text-sm file:font-medium file:text-gray-800 hover:file:bg-gray-200"
      />
      <span id={helpId} className={cn("mt-1 block text-xs", problem ? "text-red-700" : "text-gray-600")}>
        {problem ?? (file ? `Chosen: ${file.name}.` : `A .zip of up to ${MAX_ARCHIVE_MB} MB. Symbolic links in it are left out.`)}
      </span>
    </label>
  );
}
