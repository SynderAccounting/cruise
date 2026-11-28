import { useMutation } from "@tanstack/react-query";
import { Loader2, Send } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { settingsApi } from "./api";

/**
 * Under Platform admin → Platform settings' Email section: "Send test email" sends one message to the signed-in administrator at once, through
 * the settings as they are — whether sending is switched on or not, so the credentials can be checked before it is — and
 * shows what the server answered, or why the message did not go out.
 */
export function EmailTestPanel() {
  const email = useAuth((s) => s.user?.email);
  const test = useMutation({ mutationFn: settingsApi.sendTestEmail });
  const result = test.data;

  return (
    <div className="flex flex-wrap items-start gap-x-4 gap-y-2 rounded-xl border border-gray-200 bg-surface px-5 py-4">
      <div className="min-w-0 flex-[1_1_320px]">
        <p className="text-sm font-semibold text-gray-900">Send test email</p>
        <p className="mt-0.5 text-[13px] text-gray-600">
          One message to {email ?? "you"}, through the settings above as they are now — sent even while Email sending is off.
        </p>
        {result?.ok && (
          <p role="status" className="mt-2 text-sm text-green-700">
            Sent. The server answered: <code className="text-[13px]">{result.response || "—"}</code>
          </p>
        )}
        {result && !result.ok && (
          <div role="alert" className="mt-2 text-sm text-red-700">
            <p>Not sent: {result.error}</p>
            {result.hint && <p className="mt-1 text-[13px] text-red-800">{result.hint}</p>}
          </div>
        )}
        {test.error && (
          <p role="alert" className="mt-2 whitespace-pre-line text-sm text-red-700">
            {apiErrorMessage(test.error, "Could not send the test email.")}
          </p>
        )}
      </div>
      <button
        type="button"
        onClick={() => test.mutate()}
        disabled={test.isPending}
        className="inline-flex h-8 items-center gap-1.5 whitespace-nowrap rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
      >
        {test.isPending ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
        Send test email
      </button>
    </div>
  );
}
