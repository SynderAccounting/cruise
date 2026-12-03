import { useRef, useState } from "react";
import { useNavigate } from "react-router-dom";
import * as Dialog from "@radix-ui/react-dialog";
import * as DropdownMenu from "@radix-ui/react-dropdown-menu";
import { Check, FileDown, MoreHorizontal, Plus, Rocket, Trash2 } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { projectPath, useProjectKey } from "@/shared/routes";
import { useDeleteChat, useSetChatMode } from "./hooks";
import type { Chat } from "./api";
import { chatTitle } from "./format";

const MENU_ITEM =
  "flex min-h-9 cursor-default select-none items-center gap-2.5 rounded-md px-2 py-1.5 text-[13px] text-gray-800 outline-none data-[disabled]:text-gray-400 data-[highlighted]:bg-gray-100";

/** A menu item's label, with why it is inert under it while it is refused — read with the item, as its own text. */
function MenuLabel({ label, refusal }: { label: string; refusal: string | null }) {
  if (!refusal) return <span>{label}</span>;
  return (
    <span className="flex flex-col">
      <span>{label}</span>
      <span className="max-w-64 text-xs text-gray-500">{refusal}</span>
    </span>
  );
}

/**
 * The chat's ⋯: Export brief, Start phase with brief (a task's chat), Create task from idea (a standalone one, on the
 * task's tab only — the page has its own button), Edit mode for managers and leads, and Delete on the page.
 */
export function ChatMenu({
  chat,
  pane,
  busy,
  hasBrief,
  noMessages,
  viewOnly,
  startRefusal,
  onExport,
  onStartPhase,
  onCreateTask,
}: {
  chat: Chat;
  pane: boolean;
  busy: boolean;
  hasBrief: boolean;
  noMessages: boolean;
  /** Why you write nothing in the project's chats — no role in it — or null. */
  viewOnly: string | null;
  /** Why you may not start the chat's task's phase, or null. */
  startRefusal: string | null;
  onExport: () => void;
  onStartPhase: () => void;
  onCreateTask: () => void;
}) {
  const orgSlug = useOrgSlug();
  const navigate = useNavigate();
  const projectKey = useProjectKey();
  const { hasRole } = useAuth();
  const canEdit = hasRole("MANAGER") || hasRole("PROJECT_MANAGER") || hasRole("LEAD");
  const setMode = useSetChatMode();
  const del = useDeleteChat();
  const phone = useShellMode() === "phone";
  const [confirmDelete, setConfirmDelete] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);

  return (
    <>
      <DropdownMenu.Root>
        <DropdownMenu.Trigger asChild>
          <button
            ref={trigger}
            type="button"
            aria-label="More actions"
            className="grid h-[var(--ctrl-h)] w-[var(--ctrl-h)] place-items-center rounded-lg border border-gray-300 bg-surface text-gray-600 hover:bg-gray-50 hover:text-gray-900 data-[state=open]:bg-gray-100"
          >
            <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
          </button>
        </DropdownMenu.Trigger>
        <DropdownMenu.Portal>
          <DropdownMenu.Content align="end" sideOffset={6} collisionPadding={8} className="z-50 w-64 rounded-xl border border-gray-200 bg-surface p-1.5 shadow-lg">
            <DropdownMenu.Item className={MENU_ITEM} disabled={!hasBrief || busy} onSelect={onExport}>
              <FileDown className="h-4 w-4 text-gray-500" aria-hidden="true" />
              {hasBrief ? "Export brief" : "Export brief (after the agent replies)"}
            </DropdownMenu.Item>
            {chat.taskId ? (
              <DropdownMenu.Item className={cn(MENU_ITEM, "items-start")} disabled={busy || noMessages || !!startRefusal} onSelect={onStartPhase}>
                <Rocket className="mt-0.5 h-4 w-4 shrink-0 text-gray-500" aria-hidden="true" />
                <MenuLabel label="Start phase with brief" refusal={startRefusal} />
              </DropdownMenu.Item>
            ) : (
              !pane && (
                <DropdownMenu.Item className={cn(MENU_ITEM, "items-start")} disabled={busy || noMessages || !!viewOnly} onSelect={onCreateTask}>
                  <Plus className="mt-0.5 h-4 w-4 shrink-0 text-gray-500" aria-hidden="true" />
                  <MenuLabel label="Create task from idea" refusal={viewOnly} />
                </DropdownMenu.Item>
              )
            )}
            {canEdit && (
              <>
                <DropdownMenu.Separator className="my-1 h-px bg-gray-100" />
                <DropdownMenu.CheckboxItem
                  className={cn(MENU_ITEM, "items-start")}
                  checked={chat.editMode}
                  // A chat on Codex or Gemini reads and cannot edit: the item says why in place of what it would do.
                  disabled={setMode.isPending || chat.turnStatus === "RUNNING" || !!chat.editModeRefusal}
                  onCheckedChange={(checked) => setMode.mutate({ chatId: chat.id, editMode: checked === true })}
                >
                  <span className="mt-0.5 grid h-4 w-4 shrink-0 place-items-center rounded border border-gray-400">
                    <DropdownMenu.ItemIndicator>
                      <Check className="h-3 w-3" aria-hidden="true" />
                    </DropdownMenu.ItemIndicator>
                  </span>
                  <span className="flex flex-col">
                    <span>Edit mode</span>
                    <span className="max-w-64 text-xs text-gray-500">
                      {chat.editModeRefusal ?? `The agent may change files in ${chat.repoTargets[0] ?? "the main repository"}`}
                    </span>
                  </span>
                </DropdownMenu.CheckboxItem>
              </>
            )}
            {pane && (
              <>
                <DropdownMenu.Separator className="my-1 h-px bg-gray-100" />
                <DropdownMenu.Item
                  className={cn(MENU_ITEM, "items-start text-red-700 data-[highlighted]:bg-red-50")}
                  disabled={del.isPending || !!viewOnly}
                  onSelect={() => setConfirmDelete(true)}
                >
                  <Trash2 className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                  <MenuLabel label="Delete chat" refusal={viewOnly} />
                </DropdownMenu.Item>
              </>
            )}
          </DropdownMenu.Content>
        </DropdownMenu.Portal>
      </DropdownMenu.Root>

      <Dialog.Root open={confirmDelete} onOpenChange={setConfirmDelete}>
        <Dialog.Portal>
          <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
          <Dialog.Content
            role="alertdialog"
            onOpenAutoFocus={(event) => {
              event.preventDefault();
              document.getElementById("chat-delete-cancel")?.focus();
            }}
            // Opened from the menu, so there is no trigger to go back to: the ⋯ gets the focus.
            onCloseAutoFocus={(event) => {
              event.preventDefault();
              trigger.current?.focus();
            }}
            className={cn(
              "fixed z-50 flex flex-col gap-3.5 border border-gray-200 bg-surface p-5 shadow-xl focus:outline-none",
              phone ? "inset-x-0 bottom-0 rounded-t-2xl" : "left-1/2 top-1/2 w-[440px] max-w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 rounded-2xl",
            )}
          >
            <Dialog.Title className="text-[17px] font-semibold text-gray-900">Delete this chat?</Dialog.Title>
            <Dialog.Description className="text-sm text-gray-600">
              “{chatTitle(chat)}” and its {chat.messages.length} {chat.messages.length === 1 ? "message" : "messages"} go for everyone who
              can see it. This cannot be undone.
            </Dialog.Description>
            <div className={cn("flex gap-2", phone ? "flex-col-reverse" : "justify-end")}>
              <Dialog.Close asChild>
                <button
                  id="chat-delete-cancel"
                  type="button"
                  className={cn("rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-800 hover:bg-gray-50", phone ? "h-12" : "h-9")}
                >
                  Cancel
                </button>
              </Dialog.Close>
              <button
                type="button"
                disabled={del.isPending}
                onClick={() =>
                  del.mutate(chat.id, {
                    onSuccess: () => {
                      setConfirmDelete(false);
                      navigate(projectPath(orgSlug, projectKey, "chat"));
                    },
                  })
                }
                className={cn("rounded-lg bg-red-700 px-4 text-sm font-semibold text-white hover:bg-red-800 disabled:opacity-60 dark:bg-red-600 dark:hover:bg-red-500", phone ? "h-12" : "h-9")}
              >
                Delete
              </button>
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  );
}
