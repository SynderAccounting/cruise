import { ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";

/**
 * A small dialog: a title, its body, and its buttons; Esc and the backdrop close it — centred on a computer, a sheet from
 * the bottom on a phone ([ResponsiveDialog]). Shared by every admin confirm dialog — organization actions, project delete,
 * people actions.
 */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: React.ReactNode }) {
  return (
    <ResponsiveDialog title={title} onClose={onClose}>
      {children}
    </ResponsiveDialog>
  );
}
