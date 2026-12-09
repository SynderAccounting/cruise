/** What a deletion never reaches, said in its dialog. */
export const NOT_TOUCHED = "Not touched: GitHub, Jira and Slack.";

/**
 * "Also delete documents in S3", ticked to start with: shown where what is being deleted keeps documents in S3. Unticked, they
 * stay in the bucket — an organization's own bucket, say, kept as an archive — and everything else still goes.
 */
export function DeleteDocumentsCheckbox({
  checked,
  onChange,
  disabled,
}: {
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
}) {
  return (
    <label className="flex items-start gap-2.5 text-sm text-gray-700">
      <input
        id="delete-documents-in-s3"
        type="checkbox"
        checked={checked}
        onChange={(event) => onChange(event.target.checked)}
        disabled={disabled}
        className="mt-0.5 h-4 w-4 shrink-0 rounded border-control-border"
      />
      <span>
        <span className="font-medium text-gray-900">Also delete documents in S3</span>
        <span className="block text-xs text-gray-500">Untick to keep the phase documents in the bucket, as an archive.</span>
      </span>
    </label>
  );
}
