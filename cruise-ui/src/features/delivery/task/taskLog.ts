import { useQuery, type QueryClient, useQueryClient } from "@tanstack/react-query";
import { deliveryApi, type TaskLogRead } from "../api";

/**
 * A task's log as its Log tab has it: what the portal answered so far — `text`, the first `length` characters of the
 * log's `epoch` — and after it what the live feed brought since that read began (`live`).
 */
export interface TaskLogView {
  text: string;
  length: number;
  epoch: number;
  live: string;
  /** When the live feed last brought a line, in milliseconds; 0 when it has not. */
  liveAt: number;
}

/**
 * How long the live feed stays quiet before the portal is asked again. A session's log is written in pieces, the last one
 * as soon as its output pauses: by then every line the feed brought is in what the portal answers.
 */
const LIVE_QUIET_MS = 1_500;

export const taskLogKey = (id: string) => ["delivery", id, "log"];

/** [read] taken onto [prev]: appended when it continues it, in its place when it starts at 0 — a first read, or a replaced log. */
export function mergeLogRead(prev: TaskLogView | undefined, read: TaskLogRead, live: string, liveAt: number): TaskLogView {
  if (read.from === 0) return { text: read.log, length: read.length, epoch: read.epoch, live, liveAt };
  if (prev && read.from === prev.length) return { text: prev.text + read.log, length: read.length, epoch: read.epoch, live, liveAt };
  // Not the continuation of what is shown: kept as it is, and the next read asks from its end again.
  return prev ? { ...prev, live, liveAt } : { text: "", length: 0, epoch: 0, live, liveAt };
}

/**
 * The task's log for its Log tab — the one place that reads it — a piece at a time: the first read takes the whole log,
 * each later one only what came after the length the last one gave, and the whole log again when it was replaced. While
 * the live feed ([live]) is bringing lines they are the log's newest part and the portal is not asked; once the feed has
 * been quiet for a moment, a read takes what the session has written by then.
 */
export function useTaskLog(id: string, live: boolean) {
  const qc = useQueryClient();
  return useQuery({
    queryKey: taskLogKey(id),
    queryFn: async (): Promise<TaskLogView> => {
      const prev = qc.getQueryData<TaskLogView>(taskLogKey(id));
      if (prev && live && Date.now() - prev.liveAt < LIVE_QUIET_MS) return prev;
      const seen = prev?.live.length ?? 0;
      const read = await deliveryApi.getLog(id, prev);
      // What the feed brought while the read was on its way may not be in it yet: it stays after it.
      const now = qc.getQueryData<TaskLogView>(taskLogKey(id));
      return mergeLogRead(prev, read, (now?.live ?? "").slice(seen), now?.liveAt ?? 0);
    },
    refetchInterval: 5_000,
  });
}

/** A chunk the live feed brought, shown at once after what was read — while the Log tab is open; it reads it later otherwise. */
export function appendLiveLog(qc: QueryClient, id: string, chunk: string) {
  const shown = qc.getQueryCache().find({ queryKey: taskLogKey(id), exact: true });
  if (!shown || shown.getObserversCount() === 0) return;
  qc.setQueryData<TaskLogView>(taskLogKey(id), (old) => (old ? { ...old, live: old.live + chunk, liveAt: Date.now() } : old));
}
