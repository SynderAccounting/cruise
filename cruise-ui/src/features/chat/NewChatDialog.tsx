import { useRef, useState, type FormEvent } from "react";
import { useNavigate } from "react-router-dom";
import * as Dialog from "@radix-ui/react-dialog";
import { Loader2, Plus, X } from "lucide-react";
import { useAvailableRepos, useDeliveryRefusal } from "@/features/delivery/hooks";
import { LOCAL_SESSIONS_REASON, useLocalSessions } from "@/features/organization/hooks";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { chatPath, useProjectKey } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import { Refusal } from "@/shared/ui/Refusal";
import { ChatModelSelect } from "./ChatModelSelect";
import { firstChoice, type ChatModelChoice } from "./chatModel";
import { useChatModels, useCreateChat } from "./hooks";

/**
 * "New" and the form it opens: what the chat is about, the repositories the agent may read and the model it answers on —
 * one of the engines the project has connected. A dialog on a computer, a sheet from the bottom on a phone. Started, it
 * opens the new chat. Disabled, with the reason, where the organization's
 * sessions may not run on this server.
 */
export function NewChatDialog({ large = false }: { large?: boolean }) {
  const orgSlug = useOrgSlug();
  const navigate = useNavigate();
  const projectKey = useProjectKey();
  const phone = useShellMode() === "phone";
  const { available } = useLocalSessions();
  // Somebody with no role in the project starts no chat: New is inert with why.
  const viewOnly = useDeliveryRefusal();
  const { data: repos } = useAvailableRepos();
  const create = useCreateChat();
  const [open, setOpen] = useState(false);
  const [title, setTitle] = useState("");
  const [selected, setSelected] = useState<string[]>([]);
  const { data: models } = useChatModels(open);
  const [picked, setPicked] = useState<ChatModelChoice | null>(null);
  // The model the chat starts on: the one picked, else the first engine's own.
  const choice = picked ?? firstChoice(models);
  // No engine the project has connected can run a chat: the form says why, and starts nothing.
  const noEngine = models !== undefined && models.engines.length === 0;
  // Started: the new chat takes the focus (its box), not the New that opened this.
  const started = useRef(false);

  const all = repos ?? [];
  const canStart = title.trim() !== "" && selected.length > 0 && !create.isPending && !noEngine;
  const error = (create.error as { response?: { data?: { message?: string } } } | null)?.response?.data?.message;

  const toggle = (repo: string) => setSelected((prev) => (prev.includes(repo) ? prev.filter((r) => r !== repo) : [...prev, repo]));

  const onOpenChange = (next: boolean) => {
    if (next && viewOnly) return;
    setOpen(next);
    if (!next) create.reset();
  };

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (!canStart) return;
    create.mutate(
      { title: title.trim(), repos: selected, start: choice ?? undefined },
      {
        onSuccess: (chat) => {
          started.current = true;
          setOpen(false);
          setTitle("");
          setSelected([]);
          setPicked(null);
          navigate(chatPath(orgSlug, projectKey, chat.id), { state: { focusBox: true } });
        },
      },
    );
  };

  const button = cn("rounded-lg px-4 text-sm font-semibold", phone ? "h-12 w-full" : "h-9");

  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Refusal reason={viewOnly} side="bottom">
        {(refused) => (
          <Dialog.Trigger asChild>
            <button
              type="button"
              {...refused}
              disabled={!viewOnly && !available}
              title={viewOnly || available ? undefined : LOCAL_SESSIONS_REASON}
              className={cn(
                "inline-flex shrink-0 items-center gap-1.5 rounded-lg px-3.5 text-sm font-semibold disabled:bg-gray-100 disabled:text-gray-400",
                viewOnly ? "cursor-not-allowed bg-gray-100 text-gray-400" : "bg-blue-600 text-white hover:bg-blue-700 dark:hover:bg-blue-500",
                large ? "h-11 px-5" : "h-[var(--ctrl-h)]",
              )}
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              {large ? "New chat" : "New"}
            </button>
          </Dialog.Trigger>
        )}
      </Refusal>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-50 bg-black/40 dark:bg-black/70" />
        <Dialog.Content
          onCloseAutoFocus={(event) => {
            if (!started.current) return;
            started.current = false;
            event.preventDefault();
          }}
          className={cn(
            "fixed z-50 flex max-h-[90dvh] flex-col border border-gray-200 bg-surface shadow-xl focus:outline-none",
            phone
              ? "inset-x-0 bottom-0 rounded-t-2xl"
              : "left-1/2 top-1/2 w-[560px] max-w-[calc(100vw-2rem)] -translate-x-1/2 -translate-y-1/2 rounded-2xl",
          )}
        >
          <form onSubmit={submit} className="flex min-h-0 flex-col">
            <div className="flex items-start justify-between gap-3 px-5 pt-5">
              <div>
                <Dialog.Title className="text-[17px] font-semibold text-gray-900">New chat</Dialog.Title>
                <Dialog.Description className="mt-1 text-sm text-gray-600">
                  The agent reads the repositories you pick and changes nothing. Only you see a chat you start here.
                </Dialog.Description>
              </div>
              <Dialog.Close
                aria-label="Close"
                className="-mr-2 -mt-1 grid h-10 w-10 shrink-0 place-items-center rounded-lg text-gray-500 hover:bg-gray-100 hover:text-gray-900"
              >
                <X className="h-5 w-5" aria-hidden="true" />
              </Dialog.Close>
            </div>

            <div className="flex min-h-0 flex-col gap-4 overflow-y-auto px-5 py-4">
              <div className="flex flex-col gap-1.5">
                <label htmlFor="new-chat-title" className="text-sm font-medium text-gray-800">
                  What do you want to figure out?
                </label>
                <input
                  id="new-chat-title"
                  className="input h-[var(--ctrl-h)]"
                  placeholder="For example: how the Summary sync builds its request"
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  autoComplete="off"
                />
              </div>

              <fieldset className="flex flex-col gap-2">
                <legend className="sr-only">Repositories the agent may read</legend>
                <div className="flex items-center justify-between gap-2">
                  <span aria-hidden="true" className="text-sm font-medium text-gray-800">
                    Repositories the agent may read
                  </span>
                  {all.length > 1 && (
                    <button
                      type="button"
                      onClick={() => setSelected(selected.length === all.length ? [] : [...all])}
                      className="text-xs font-medium text-blue-700 hover:underline"
                    >
                      {selected.length === all.length ? "Clear" : "Select all"}
                    </button>
                  )}
                </div>
                <div className="flex flex-wrap gap-2">
                  {all.map((repo) => (
                    <button
                      key={repo}
                      type="button"
                      aria-pressed={selected.includes(repo)}
                      onClick={() => toggle(repo)}
                      className={cn(
                        "rounded-full border px-3 text-xs font-medium transition-colors",
                        phone ? "h-9" : "h-7",
                        selected.includes(repo)
                          ? "border-blue-600 bg-blue-50 text-blue-800"
                          : "border-gray-300 bg-surface text-gray-700 hover:bg-gray-50",
                      )}
                    >
                      {repo}
                    </button>
                  ))}
                  {all.length === 0 && <span className="text-xs text-gray-500">No repositories in this project yet.</span>}
                </div>
              </fieldset>

              <div className="flex flex-col gap-1.5">
                <label htmlFor="new-chat-model" className="text-sm font-medium text-gray-800">
                  Model
                </label>
                {noEngine ? (
                  <p role="alert" className="rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900 dark:text-amber-200">
                    {models?.refusal ?? "No engine the project has connected can run a chat."}
                  </p>
                ) : (
                  <>
                    <ChatModelSelect
                      id="new-chat-model"
                      models={models ?? { engines: [], refusal: null }}
                      value={choice}
                      onChange={setPicked}
                      disabled={!models}
                    />
                    <span className="text-xs text-gray-500">The chat answers on this model from its first message to its last.</span>
                  </>
                )}
              </div>

              {error && (
                <p role="alert" className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
                  {error}
                </p>
              )}
            </div>

            <div className={cn("flex gap-2 border-t border-gray-100 px-5 py-4", phone ? "flex-col-reverse" : "justify-end")}>
              <Dialog.Close asChild>
                <button type="button" className={cn(button, "border border-gray-300 bg-surface font-medium text-gray-800 hover:bg-gray-50")}>
                  Cancel
                </button>
              </Dialog.Close>
              <button
                type="submit"
                disabled={!canStart}
                className={cn(
                  button,
                  "inline-flex items-center justify-center gap-2 bg-blue-600 text-white hover:bg-blue-700 disabled:bg-gray-100 disabled:text-gray-400 dark:hover:bg-blue-500",
                )}
              >
                {create.isPending && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
                Start chat
              </button>
            </div>
          </form>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
