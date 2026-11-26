import { useEffect } from "react";
import { X } from "lucide-react";
import { Markdown } from "@/shared/ui/Markdown";
import { cn } from "@/shared/ui/utils";

const SOURCE_BADGE_STYLES: Record<string, string> = {
  s3: "bg-sky-100 text-sky-700",
  disk: "bg-teal-100 text-teal-700",
  worktree: "bg-green-100 text-green-700",
  local: "bg-green-100 text-green-700",
  committed: "bg-green-100 text-green-700",
  github: "bg-purple-100 text-purple-700",
  generated: "bg-amber-100 text-amber-700",
};

interface Props {
  repo: string;
  fileName: string;
  source: string;
  content: string;
  onClose: () => void;
}

/** Full-viewport, read-only rendered-markdown preview of a delivery document. */
export function DocPreviewModal({ repo, fileName, source, content, onClose }: Props) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={`${repo}/${fileName}`}
      className="fixed inset-0 z-50 bg-surface flex flex-col"
    >
      <div className="flex items-center justify-between px-4 py-2 border-b border-gray-200 flex-shrink-0">
        <div className="flex items-center gap-2">
          <span className="text-sm font-mono text-gray-600">{repo}/{fileName}</span>
          <span
            className={cn(
              "px-1.5 py-0.5 rounded text-[10px] font-medium",
              SOURCE_BADGE_STYLES[source] ?? "bg-gray-100 text-gray-600"
            )}
          >
            {source}
          </span>
        </div>
        <button
          onClick={onClose}
          className="p-1 text-gray-400 hover:text-gray-600 rounded"
          aria-label="Close preview"
        >
          <X className="w-5 h-5" />
        </button>
      </div>
      <div className="flex-1 overflow-y-auto">
        <div className="max-w-4xl mx-auto px-6 py-8 markdown-body">
          <Markdown content={content} />
        </div>
      </div>
    </div>
  );
}
