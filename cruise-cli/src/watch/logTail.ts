import type { LogRead } from "../api/delivery.js";

/**
 * Reads a task's session log a piece at a time and hands back the whole of it, the snapshot a LogFollower compares:
 * the portal sends only what came since the previous read, and the whole log again, from 0, when it
 * replaced the log meanwhile.
 */
export class LogTail {
  private text = "";
  private length: number | undefined;
  private epoch: number | undefined;

  constructor(private readonly read: (after: number, epoch: number | undefined) => Promise<LogRead>) {}

  async next(): Promise<string> {
    const anchored = this.length !== undefined && this.epoch !== undefined;
    const chunk = await this.read(anchored ? (this.length ?? 0) : 0, anchored ? this.epoch : undefined);
    this.text = chunk.from > 0 ? this.text + chunk.log : chunk.log;
    this.length = chunk.length;
    this.epoch = chunk.epoch;
    return this.text;
  }
}
