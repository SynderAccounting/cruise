import { useEffect, type ReactNode } from "react";
import { X } from "lucide-react";
import { Markdown } from "@/shared/ui/Markdown";

interface Props {
  title: string;
  content: string;
  onClose: () => void;
  /** Draws a picture the text names — the guide's own screenshots. Without it no picture is loaded. */
  renderImage?: (src: string, alt: string) => ReactNode;
}

export function HowToUseModal({ title, content, onClose, renderImage }: Props) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div role="dialog" aria-modal="true" aria-label={title} className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <div className="relative bg-surface rounded-xl shadow-xl w-full max-w-4xl mx-4 max-h-[90vh] flex flex-col">
        <div className="flex items-center justify-between px-6 py-4 border-b border-gray-200">
          <h3 className="text-lg font-semibold text-gray-900">{title}</h3>
          <button onClick={onClose} className="p-1 text-gray-400 hover:text-gray-600 rounded" aria-label="Close">
            <X className="w-5 h-5" />
          </button>
        </div>
        <div className="overflow-y-auto px-6 py-5 markdown-body">
          <Markdown content={content} renderImage={renderImage} />
        </div>
      </div>
    </div>
  );
}