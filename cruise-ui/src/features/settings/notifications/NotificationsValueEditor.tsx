import { describeNotifications } from "./model";

/**
 * `delivery.notifications` where no Notifications section is at hand — an organization's default for its projects: what
 * the value holds, in a few lines, and the stored JSON itself. A project edits it in full under its own Notifications.
 */
export function NotificationsValueEditor({ value, onChange, id }: { value: string; onChange: (value: string) => void; id: string }) {
  const lines = describeNotifications(value);
  return (
    <div className="space-y-2">
      {lines ? (
        <ul className="list-disc space-y-0.5 pl-5 text-sm text-gray-700">
          {lines.map((line) => (
            <li key={line}>{line}</li>
          ))}
        </ul>
      ) : (
        <p className="text-sm font-medium text-red-700">The value is not a JSON object: saving it is refused.</p>
      )}
      <p className="text-xs text-gray-500">A project edits its notifications in its own Settings → Notifications; here they are the stored JSON.</p>
      <textarea
        id={id}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        spellCheck={false}
        rows={Math.min(24, Math.max(4, value.split("\n").length + 1))}
        placeholder="Empty: every connected channel gets the built-in messages"
        className="input resize-y font-mono text-xs"
      />
    </div>
  );
}
