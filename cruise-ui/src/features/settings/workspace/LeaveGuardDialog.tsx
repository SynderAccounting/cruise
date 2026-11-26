import * as Dialog from "@radix-ui/react-dialog";
import { cn } from "@/shared/ui/utils";

/** The question when a page with unsaved changes is being left: Save and leave, Discard and leave, or Stay (the default). */
export function LeaveGuardDialog({
  open,
  lines,
  saving,
  phone,
  onStay,
  onDiscard,
  onSave,
}: {
  open: boolean;
  lines: string[];
  saving: boolean;
  phone: boolean;
  onStay: () => void;
  onDiscard: () => void;
  onSave: () => void;
}) {
  const count = lines.length;
  const button = cn("rounded-lg px-4 text-sm font-semibold", phone ? "h-12 w-full" : "h-9");
  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && onStay()}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
        <Dialog.Content
          role="alertdialog"
          onOpenAutoFocus={(event) => {
            event.preventDefault();
            document.getElementById("leave-stay")?.focus();
          }}
          className={cn(
            "fixed z-50 flex flex-col gap-3.5 border border-gray-200 bg-surface p-5 shadow-xl focus:outline-none",
            phone ? "inset-x-0 bottom-0 rounded-t-2xl" : "left-1/2 top-1/2 w-[440px] max-w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 rounded-2xl",
          )}
        >
          <Dialog.Title className="text-[17px] font-semibold text-gray-900">Leave settings?</Dialog.Title>
          <Dialog.Description className="text-sm text-gray-600">
            {count === 1 ? "1 change is not saved." : `${count} changes are not saved.`} Save them before you go?
          </Dialog.Description>
          <ul className="list-disc space-y-1 pl-5 text-xs text-gray-700">
            {lines.slice(0, 4).map((line) => (
              <li key={line}>{line}</li>
            ))}
            {count > 4 && <li>+{count - 4} more</li>}
          </ul>
          <div className={cn("flex gap-2", phone ? "flex-col-reverse" : "justify-end")}>
            <button id="leave-stay" type="button" onClick={onStay} className={cn(button, "border border-gray-300 bg-surface font-medium text-gray-800 hover:bg-gray-50")}>
              Stay
            </button>
            <button type="button" onClick={onDiscard} disabled={saving} className={cn(button, "text-red-700 hover:bg-red-50 disabled:opacity-50")}>
              Discard and leave
            </button>
            <button type="button" onClick={onSave} disabled={saving} className={cn(button, "bg-fg text-surface disabled:opacity-60")}>
              Save and leave
            </button>
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
