import { apiClient } from "@/shared/api/client";

export type ChatRole = "USER" | "ASSISTANT" | "SYSTEM";
export type ChatTurnStatus = "IDLE" | "RUNNING" | "FAILED";

export interface ChatMessage {
  id: string;
  role: ChatRole;
  phase: string | null;
  author: string | null;
  content: string;
  createdAt: string | null;
}

export interface Chat {
  id: string;
  taskId: string | null;
  /** The linked task's Jira key — null for a standalone idea. */
  issueKey: string | null;
  createdBy: string | null;
  title: string;
  repoTargets: string[];
  turnStatus: ChatTurnStatus;
  status: string;
  editMode: boolean;
  messages: ChatMessage[];
  /** The engine the chat was started on, as the page names it; null for a chat started before one could be picked. */
  engineName: string | null;
  /** The model it was started on; null: the one the CLI takes by itself. */
  model: string | null;
  /** Why the chat cannot be switched to edit mode — it answers on an engine that only reads; null when it can. */
  editModeRefusal?: string | null;
}

/** One engine a new chat can start on, with the model names the platform offers for it. */
export interface ChatEngineModels {
  id: string;
  displayName: string;
  models: string[];
}

/** What a new chat can be started on (`GET /api/chat/models`); `refusal` says why no chat can start when `engines` is empty. */
export interface ChatModels {
  engines: ChatEngineModels[];
  refusal: string | null;
}

/** The engine and the model a new chat is started on. */
export interface ChatStart {
  engine?: string | null;
  model?: string | null;
}

export interface ChatSummary {
  id: string;
  taskId: string | null;
  issueKey: string | null;
  createdBy: string | null;
  title: string;
  repoTargets: string[];
  turnStatus: ChatTurnStatus;
  status: string;
  messageCount: number;
  updatedAt: string | null;
}

export interface ChatApproveResponse {
  message: string;
  link: string | null;
}

export interface TaskCreateField {
  fieldId: string;
  label: string;
  type: "text" | "number" | "select" | "repos";
  required: boolean;
  options: string[];
  repos: boolean;
  default?: unknown;
}

export interface TaskCreateForm {
  /** The Jira project the issue goes into; null when the task is made in Cruise. */
  projectKey: string | null;
  fields: TaskCreateField[];
  /** Where the task goes: made in Cruise, or a Jira issue first (the project's "New tasks go to" setting). */
  target: "CRUISE" | "JIRA_AND_CRUISE";
}

export interface ChatSummary {
  title: string;
  description: string;
}

export interface ApproveOpts {
  title?: string;
  description?: string;
  fields?: Record<string, unknown>;
  attachSummary?: boolean;
}

export const chatApi = {
  getForTask: (taskId: string) =>
    apiClient.get<Chat | "">(`/api/delivery/${taskId}/chat`).then((r) => r.data || null),

  getChat: (chatId: string) =>
    apiClient.get<Chat>(`/api/chat/${chatId}`).then((r) => r.data),

  postMessage: (chatId: string, content: string) =>
    apiClient.post<ChatMessage>(`/api/chat/${chatId}/messages`, { content }).then((r) => r.data),

  /** A task's message; its first makes the task's chat, on the engine and model named with it. */
  postMessageToTask: (taskId: string, content: string, start?: ChatStart) =>
    apiClient.post<ChatMessage>(`/api/delivery/${taskId}/chat/messages`, { content, ...start }).then((r) => r.data),

  models: () => apiClient.get<ChatModels>("/api/chat/models").then((r) => r.data),

  approve: (chatId: string, action: "SAVE_DOC" | "START_PHASE" | "CREATE_TASK", opts?: ApproveOpts) =>
    apiClient.post<ChatApproveResponse>(`/api/chat/${chatId}/approve`, { action, ...opts }).then((r) => r.data),

  getCreateTaskFields: () =>
    apiClient.get<TaskCreateForm>("/api/chat/create-task-fields").then((r) => r.data),

  generateSummary: (chatId: string) =>
    apiClient.post<ChatSummary>(`/api/chat/${chatId}/summary`).then((r) => r.data),

  listChats: () =>
    apiClient.get<ChatSummary[]>("/api/chat").then((r) => r.data),

  createChat: (title: string, repos: string[], start?: ChatStart) =>
    apiClient.post<Chat>("/api/chat", { title, repos, ...start }).then((r) => r.data),

  deleteChat: (chatId: string) => apiClient.delete(`/api/chat/${chatId}`).then((r) => r.data),

  setMode: (chatId: string, editMode: boolean) =>
    apiClient.post<Chat>(`/api/chat/${chatId}/mode`, { editMode }).then((r) => r.data),
};
