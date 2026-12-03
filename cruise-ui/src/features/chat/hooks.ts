import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useToast } from "@/shared/hooks/useToast";
import { chatApi, type Chat, type ChatStart, type ChatSummary } from "./api";

/** How often a chat is read again while its agent replies: the fallback of the live stream. */
const REPLYING_POLL_MS = 3_000;
/** How often the chat list is read again while one of its chats' agent replies: its row shows it thinking. */
const LIST_REPLYING_POLL_MS = 5_000;
/**
 * How often a chat, or the list, is read again while no agent replies: only another person's question changes it then,
 * and its reply comes over the live stream, which reads the chat at once.
 */
const IDLE_POLL_MS = 30_000;

function chatPoll(chat: Chat | null | undefined): number {
  return chat?.turnStatus === "RUNNING" ? REPLYING_POLL_MS : IDLE_POLL_MS;
}

function listPoll(chats: ChatSummary[] | undefined): number {
  return chats?.some((chat) => chat.turnStatus === "RUNNING") ? LIST_REPLYING_POLL_MS : IDLE_POLL_MS;
}

/** The task's chat (messages + turnStatus embedded). Polls as a fallback to the live WS stream. */
export function useTaskChat(taskId: string | null) {
  return useQuery({
    queryKey: ["chat", "task", taskId],
    queryFn: () => chatApi.getForTask(taskId!),
    enabled: !!taskId,
    refetchInterval: (query) => chatPoll(query.state.data),
  });
}

export function useSendChatMessage(taskId: string | null, chatId: string | null) {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    // `start` counts for a task's first message alone, which makes its chat: a chat goes on as it was started.
    mutationFn: ({ content, start }: { content: string; start?: ChatStart }) =>
      chatId ? chatApi.postMessage(chatId, content) : chatApi.postMessageToTask(taskId!, content, start),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["chat", "task", taskId] });
      // The page's chat too: the question and the "thinking" show at once, not at the next poll — and so does the list's row.
      if (chatId) qc.invalidateQueries({ queryKey: ["chat", "chat", chatId] });
      qc.invalidateQueries({ queryKey: ["chat", "list"] });
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      addToast({ title: "Failed to send message", message: msg ?? "Failed to send the message — see server logs.", type: "error" });
    },
  });
}

export function useChatApprove(taskId: string | null, chatId: string | null) {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (vars: {
      action: "SAVE_DOC" | "START_PHASE" | "CREATE_TASK";
      title?: string;
      description?: string;
      fields?: Record<string, unknown>;
      attachSummary?: boolean;
    }) =>
      chatApi.approve(chatId!, vars.action, {
        title: vars.title,
        description: vars.description,
        fields: vars.fields,
        attachSummary: vars.attachSummary,
      }),
    onSuccess: (resp) => {
      qc.invalidateQueries({ queryKey: ["chat", "task", taskId] });
      if (chatId) qc.invalidateQueries({ queryKey: ["chat", "chat", chatId] });
      // CREATE_TASK adds a delivery task and may re-title this chat onto it — refresh both lists so the
      // new task and the chat's new home show up without waiting for the poll.
      qc.invalidateQueries({ queryKey: ["chat", "list"] });
      qc.invalidateQueries({ queryKey: ["delivery"] });
      addToast({ title: "Chat", message: resp.message, type: "success" });
      if (resp.link) window.open(resp.link, "_blank");
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      addToast({ title: "Approve failed", message: msg ?? "Could not complete the action.", type: "error" });
    },
  });
}

export function useChats() {
  return useQuery({ queryKey: ["chat", "list"], queryFn: chatApi.listChats, refetchInterval: (query) => listPoll(query.state.data) });
}

export function useChatById(chatId: string | null) {
  return useQuery({
    queryKey: ["chat", "chat", chatId],
    queryFn: () => chatApi.getChat(chatId!),
    enabled: !!chatId,
    refetchInterval: (query) => chatPoll(query.state.data),
  });
}

export function useCreateChat() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (vars: { title: string; repos: string[]; start?: ChatStart }) => chatApi.createChat(vars.title, vars.repos, vars.start),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["chat", "list"] }),
  });
}

/** What a new chat can be started on: the project's connected engines that run chats, with the models offered for each. */
export function useChatModels(enabled = true) {
  return useQuery({
    queryKey: ["chat", "models"],
    queryFn: chatApi.models,
    enabled,
    staleTime: 30_000,
  });
}

export function useDeleteChat() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (chatId: string) => chatApi.deleteChat(chatId),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["chat", "list"] });
      addToast({ title: "Chat", message: "Chat deleted.", type: "success" });
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      addToast({ title: "Delete failed", message: msg ?? "Could not delete the chat.", type: "error" });
    },
  });
}

export function useSetChatMode() {
  const qc = useQueryClient();
  const addToast = useToast((s) => s.add);
  return useMutation({
    mutationFn: (vars: { chatId: string; editMode: boolean }) => chatApi.setMode(vars.chatId, vars.editMode),
    onSuccess: (chat) => {
      qc.invalidateQueries({ queryKey: ["chat"] });
      addToast({
        title: "Chat",
        message: chat.editMode ? "Edit mode ON — the agent can write files." : "Edit mode OFF (read-only).",
        type: "success",
      });
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      addToast({ title: "Edit mode", message: msg ?? "Could not change the mode (managers/leads only).", type: "error" });
    },
  });
}

export function useCreateTaskFields(enabled: boolean) {
  return useQuery({
    queryKey: ["chat", "create-task-fields"],
    queryFn: chatApi.getCreateTaskFields,
    enabled,
    staleTime: 60_000,
  });
}

export function useGenerateChatSummary(chatId: string | null) {
  return useMutation({
    mutationFn: () => chatApi.generateSummary(chatId!),
  });
}
