import { Plus } from "lucide-react";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";

/** Install skill, which opens the dialog; refused ([refusal]), it stays in sight, inert, and says why. */
export function InstallSkillButton({ refusal, onInstall }: { refusal: string | null; onInstall: () => void }) {
  return (
    <Refusal reason={refusal}>
      {(refused) => (
        <button
          type="button"
          {...refused}
          onClick={() => !refusal && onInstall()}
          className={cn(
            "inline-flex h-11 items-center gap-2 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white tablet:h-10",
            refusal ? "cursor-not-allowed opacity-50" : "hover:bg-blue-700 dark:hover:bg-blue-500",
          )}
        >
          <Plus className="h-4 w-4" aria-hidden="true" />
          Install skill
        </button>
      )}
    </Refusal>
  );
}
