import { oneLine } from "../watch/sanitize.js";

export interface Column<Row> {
  header: string;
  value: (row: Row) => string;
}

export interface TableOptions {
  /** Terminal width; lines are cut to fit when given (the last column absorbs the cut). */
  width?: number;
}

/**
 * Fixed-width columns separated by two spaces, no trailing whitespace, optional cut to the terminal width. A cell is
 * measured and cut as the terminal shows it: on one line, without the escape sequences portal text may carry.
 */
export function renderTable<Row>(columns: Column<Row>[], rows: Row[], { width }: TableOptions = {}): string {
  const cells = rows.map((row) => columns.map((column) => oneLine(column.value(row))));
  const widths = columns.map((column, i) => Math.max(column.header.length, ...cells.map((line) => line[i].length)));
  const render = (line: string[]) =>
    line
      .map((cell, i) => (i === line.length - 1 ? cell : cell.padEnd(widths[i])))
      .join("  ")
      .trimEnd();
  const lines = [render(columns.map((column) => column.header)), ...cells.map(render)];
  if (!width) return lines.join("\n");
  return lines.map((line) => (line.length > width ? `${line.slice(0, Math.max(0, width - 1))}…` : line)).join("\n");
}
