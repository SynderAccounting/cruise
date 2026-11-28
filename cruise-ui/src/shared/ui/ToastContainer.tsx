import { useToast } from "@/shared/hooks/useToast";
import { X } from "lucide-react";
import { cn } from "./utils";

const typeStyles: Record<string, string> = {
  success: "bg-green-50 border-green-200 text-green-800",
  error: "bg-red-50 border-red-200 text-red-800",
  warning: "bg-yellow-50 border-yellow-200 text-yellow-800",
  info: "bg-blue-50 border-blue-200 text-blue-800",
};

export function ToastContainer() {
  const { toasts, remove } = useToast();

  if (toasts.length === 0) return null;

  return (
    <div className="fixed bottom-4 right-4 z-50 space-y-2 w-80">
      {toasts.map((toast) => (
        <div
          key={toast.id}
          className={cn("border rounded-lg p-3 shadow-lg text-sm animate-in slide-in-from-right", typeStyles[toast.type])}
        >
          <div className="flex items-start justify-between gap-2">
            <div>
              <p className="font-medium">{toast.title}</p>
              <p className="text-xs opacity-80 mt-0.5">{toast.message}</p>
            </div>
            <button onClick={() => remove(toast.id)} className="opacity-60 hover:opacity-100">
              <X className="w-3.5 h-3.5" />
            </button>
          </div>
        </div>
      ))}
    </div>
  );
}
