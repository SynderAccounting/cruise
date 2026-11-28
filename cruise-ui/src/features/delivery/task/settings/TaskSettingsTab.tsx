import { TaskSettingsView } from "./TaskSettingsView";

/** The task's Settings tab: the AI engine and model of each phase and the prompt templates the task runs on. Read-only. */
export function TaskSettingsTab({ taskId }: { taskId: string }) {
  return <TaskSettingsView taskId={taskId} />;
}
