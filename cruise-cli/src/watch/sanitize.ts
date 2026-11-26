/**
 * Terminal escape sequences: CSI (colours, cursor moves), OSC (window titles, hyperlinks) ended by BEL or ST, and the
 * short forms (charset selection, cursor save and restore).
 */
// eslint-disable-next-line no-control-regex
const ESCAPES = /\u001B(?:\[[0-?]*[ -/]*[@-~]|\][^\u0007\u001B]*(?:\u0007|\u001B\\)|[ -/]*[0-~])/g;
/** Control characters other than tab and newline, the C1 ones included; a lone ESC is one of them. */
// eslint-disable-next-line no-control-regex
const CONTROLS = /[\u0000-\u0008\u000B-\u001F\u007F-\u009F]/g;

/**
 * Text from the portal made safe to print: external agents send raw output chunks, so a log line may carry colour
 * codes, a window title or a carriage return, and none of it may drive the terminal.
 */
export function sanitize(text: string): string {
  return text.replace(ESCAPES, "").replace(CONTROLS, "");
}

/**
 * A sanitized value squeezed onto one line: a portal value printed in an event (a problem message, a Jira error) can
 * carry embedded newlines, which would otherwise print continuation lines with no timestamp. Every run of
 * whitespace, not only the ones with a newline in them, becomes a single space, and the result is trimmed.
 */
export function oneLine(text: string): string {
  return sanitize(text).replace(/\s+/g, " ").trim();
}
