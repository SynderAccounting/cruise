import { useState, type ReactNode } from "react";
import * as Dialog from "@radix-ui/react-dialog";
import { X } from "lucide-react";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { cn } from "./utils";

/**
 * A dialog that is centred on a computer and rises from the bottom as a sheet on a phone: a title, a line of what it is
 * about, its content, and Close. Esc and a click outside close it — unless it waits for an answer that only it shows
 * ([holdOpen]): then it stays, and Close says why. Rendered while it is wanted (`{open && …}`): opened from a button with no
 * Radix trigger, it hands the focus back to whatever had it before — or to [returnFocus], when what opened it is gone by
 * then (a menu's item, a sheet's button).
 */
export function ResponsiveDialog({
  title,
  description,
  onClose,
  children,
  width = 448,
  alert = false,
  returnFocus,
  footer,
  holdOpen = null,
}: {
  title: ReactNode;
  description?: ReactNode;
  onClose: () => void;
  children: ReactNode;
  /** Its width on a computer, in px. */
  width?: number;
  /** A question that needs an answer (Remove? Archive?): announced as an alert dialog. */
  alert?: boolean;
  returnFocus?: HTMLElement | null;
  /** Buttons kept in sight under content that scrolls — a long form's Apply, say. */
  footer?: ReactNode;
  /**
   * Why it cannot be closed now — a change under way whose answer, or refusal, shows only here ("Wait for the install to
   * finish"): nothing closes it meanwhile, and Close says this. Null when it can.
   */
  holdOpen?: string | null;
}) {
  const phone = useShellMode() === "phone";
  // Noted while it first renders: a field's autoFocus inside moves the focus before any of Radix's handlers run.
  const [opener] = useState(() => document.activeElement as HTMLElement | null);
  return (
    <Dialog.Root open onOpenChange={(open) => !open && !holdOpen && onClose()}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
        <Dialog.Content
          role={alert ? "alertdialog" : "dialog"}
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            (returnFocus ?? opener)?.focus();
          }}
          {...(description ? {} : { "aria-describedby": undefined })}
          style={phone ? undefined : { width }}
          className={cn(
            "fixed z-50 flex flex-col gap-4 border border-gray-200 bg-surface shadow-xl focus:outline-none",
            footer ? "overflow-hidden" : "overflow-y-auto",
            phone
              ? "inset-x-0 bottom-0 max-h-[92dvh] rounded-t-2xl px-5 pb-6 pt-2"
              : "left-1/2 top-1/2 max-h-[90dvh] max-w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 rounded-2xl p-6",
          )}
        >
          {phone && <span aria-hidden="true" className="mx-auto mb-1 h-1 w-10 shrink-0 rounded-full bg-gray-300" />}
          <div className="flex items-start justify-between gap-4">
            <div className="min-w-0">
              <Dialog.Title className="text-lg font-semibold text-gray-900">{title}</Dialog.Title>
              {description && <Dialog.Description className="mt-1 text-sm text-gray-600">{description}</Dialog.Description>}
            </div>
            <Dialog.Close
              aria-label={holdOpen ? `Close: ${holdOpen}` : "Close"}
              aria-disabled={holdOpen ? true : undefined}
              title={holdOpen ?? undefined}
              className={cn(
                "-mr-2 -mt-1 grid shrink-0 place-items-center rounded-lg text-gray-500",
                holdOpen ? "cursor-not-allowed opacity-50" : "hover:bg-gray-100 hover:text-gray-900",
                phone ? "h-11 w-11" : "h-9 w-9",
              )}
            >
              <X className="h-5 w-5" aria-hidden="true" />
            </Dialog.Close>
          </div>
          {footer ? (
            <>
              <div className={cn("flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto", phone ? "-mx-5 px-5" : "-mx-6 px-6")}>{children}</div>
              <div className={cn("shrink-0 border-t border-border pt-4", phone ? "-mx-5 px-5" : "-mx-6 px-6")}>{footer}</div>
            </>
          ) : (
            children
          )}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

/**
 * A dialog's buttons: at the right on a computer, full width and stacked (the main one on top) on a phone. [children] in
 * reading order — Cancel first, the main action last.
 */
export function DialogActions({ children }: { children: ReactNode }) {
  const phone = useShellMode() === "phone";
  return <div className={cn("flex gap-2", phone ? "flex-col-reverse [&>*]:h-12 [&>*]:w-full" : "justify-end")}>{children}</div>;
}
