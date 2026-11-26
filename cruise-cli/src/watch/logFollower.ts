/** Lines per update at most (attaching, a continuation after a long outage, a restarted log), with a note for the rest. */
const MAX_LINES = 200;

export interface LogUpdate {
  lines: string[];
  /** The snapshot did not continue the text seen so far: a start, an approval or a full rework replaced the log. */
  restarted: boolean;
}

/**
 * Turns successive snapshots of a task's log into new lines. A snapshot is the whole log as the LogTail has it. The
 * log only grows, until a start, an approval or a full rework replaces it with a different beginning. Lines are emitted once complete (external agents may send partial ones, and a session's "session ended" line
 * has no newline); flush() hands back the partial remainder.
 */
export class LogFollower {
  /** The previous snapshot. */
  private prev = "";
  /** The previous snapshot's unfinished last line, not printed yet. */
  private partial = "";
  /** flush() printed the unfinished line, so the newline that finishes it must not print an empty line. */
  private flushed = false;

  constructor(private readonly attachLines: number) {}

  /** The last lines of the first snapshot, with a note when earlier ones are skipped. */
  start(log: string): string[] {
    this.reset(log);
    return cap(this.split(log), Math.min(this.attachLines, MAX_LINES));
  }

  next(log: string): LogUpdate {
    const prev = this.prev;
    if (log.startsWith(prev)) return { lines: cap(this.append(log)), restarted: false };
    const unfinished = this.partial ? [this.partial] : [];
    this.reset(log);
    // A wipe: the unfinished line is all there is left to print.
    if (log === "") return { lines: unfinished, restarted: false };
    const common = commonPrefixLength(prev, log);
    if (common >= prev.length / 2) {
      // A stale save rewrote the end: resume from the start of the line where the snapshots part. The unfinished
      // line of the previous snapshot is dropped; the rewrite replaced it.
      const lineStart = log.lastIndexOf("\n", common - 1) + 1;
      return { lines: cap(this.split(log.slice(lineStart))), restarted: false };
    }
    return { lines: [...unfinished, "--- log restarted ---", ...cap(this.split(log))], restarted: true };
  }

  flush(): string[] {
    const rest = this.partial;
    this.partial = "";
    if (!rest) return [];
    this.flushed = true;
    return [rest];
  }

  /** The complete lines a snapshot that starts with the previous one adds. */
  private append(log: string): string[] {
    let added = log.slice(this.prev.length);
    this.prev = log;
    if (this.flushed && added) {
      if (added.startsWith("\n")) added = added.slice(1);
      this.flushed = false;
    }
    return this.split(added);
  }

  /** Starts over from `log`: no unfinished line carried over, no flushed line pending. */
  private reset(log: string): void {
    this.prev = log;
    this.partial = "";
    this.flushed = false;
  }

  private split(chunk: string): string[] {
    const parts = (this.partial + chunk).split("\n");
    this.partial = parts.pop() ?? "";
    return parts;
  }
}

function commonPrefixLength(a: string, b: string): number {
  const max = Math.min(a.length, b.length);
  let i = 0;
  while (i < max && a.charCodeAt(i) === b.charCodeAt(i)) i++;
  return i;
}

function cap(lines: string[], limit: number = MAX_LINES): string[] {
  if (limit === 0) return [];
  if (lines.length <= limit) return lines;
  const skipped = lines.length - limit;
  return [`… ${skipped} earlier line${skipped === 1 ? "" : "s"} not shown`, ...lines.slice(skipped)];
}
