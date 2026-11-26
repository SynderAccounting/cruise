import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Loader2, Pencil, RotateCcw } from "lucide-react";
import axios from "axios";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { cn } from "@/shared/ui/utils";
import { ClaudeTokenDialog } from "@/features/organization/ClaudeTokenDialog";
import { CLAUDE_SUBSCRIPTION_KEY, useClaudeSubscription } from "@/features/organization/hooks";
import { settingsApi, type SettingsView } from "./api";
import { SettingRow, SourceChip } from "./SettingRow";
import { relatedValues } from "./values";

const TOKEN = "CLAUDE_CODE_OAUTH_TOKEN";
const OWNER = "CLAUDE_SUBSCRIPTION_OWNER";
const API_KEY = "ANTHROPIC_API_KEY";

/**
 * Project settings → AI Engine API, Claude's card ([title] its heading): the two keys of the subscription as one row — the
 * token's last four characters and its owner, from the organization or the project's own. **Override** and **Edit** set
 * both for the project (a token and its owner go together); **Reset to organization** takes both back. The token itself
 * never reaches the page: its last four characters come from `GET /api/org/claude`. Below it, the Anthropic API key
 * as any secret's row: the organization's, or the project's own by Override.
 */
export function ClaudeSubscriptionRow({ view, title }: { view: SettingsView; title?: string }) {
  const qc = useQueryClient();
  const { data: claude } = useClaudeSubscription();
  const [editing, setEditing] = useState(false);
  const [confirmReset, setConfirmReset] = useState(false);
  const [resetting, setResetting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const token = view.entries.find((entry) => entry.key === TOKEN);
  const owner = view.entries.find((entry) => entry.key === OWNER);
  const apiKey = view.entries.find((entry) => entry.key === API_KEY);
  const own = token?.source === "PROJECT";
  const organization = view.organization?.name ?? "the organization";
  const mine = claude?.projects.find((project) => project.id === view.project?.id);
  const last4 = own ? mine?.last4 : claude?.organization.last4;
  const ownerName = own ? owner?.value : (owner?.inherited?.value ?? owner?.value);
  const set = own || Boolean(token?.inherited?.hasValue ?? token?.hasValue);

  const changed = () => {
    void qc.invalidateQueries({ queryKey: ["settings"] });
    void qc.invalidateQueries({ queryKey: CLAUDE_SUBSCRIPTION_KEY });
    void qc.invalidateQueries({ queryKey: ["delivery-config"] });
  };

  const save = async (newToken: string, newOwner: string) => {
    await settingsApi.putEntry(TOKEN, "PROJECT", newToken);
    await settingsApi.putEntry(OWNER, "PROJECT", newOwner);
    changed();
  };

  const reset = async () => {
    setResetting(true);
    setError(null);
    try {
      await settingsApi.resetEntry(TOKEN);
      // The owner may never have been set for the project: nothing to take back is no failure.
      await settingsApi.resetEntry(OWNER).catch((err: unknown) => {
        if (!(axios.isAxiosError(err) && err.response?.status === 404)) throw err;
      });
      setConfirmReset(false);
      changed();
    } catch (err) {
      setError(apiErrorMessage(err, "Could not reset the Claude subscription."));
    } finally {
      setResetting(false);
    }
  };

  return (
    <ul aria-label="Claude" className="bg-surface border border-gray-200 rounded-xl divide-y divide-gray-100">
      {title && (
        <li className="px-[var(--row-px)] pb-1 pt-[clamp(10px,var(--row-py),16px)]">
          <h3 className="text-[15px] font-semibold text-gray-900">{title}</h3>
        </li>
      )}
      <li
        className={cn(
          "flex flex-wrap items-start gap-x-6 gap-y-3 py-4 pl-[17px] pr-5 border-l-[3px] rounded-l-xl",
          own ? "border-l-blue-600" : "border-l-transparent",
        )}
      >
        <div className="min-w-0 flex-[1_1_230px]">
          <h4 className="text-sm font-semibold leading-5 text-gray-900">Claude subscription</h4>
          <p className="mt-0.5 text-[13px] leading-[18px] text-gray-600">Agent sessions use this subscription's Claude plan and its usage limits.</p>
        </div>
        <div className="min-w-0 flex-[1_1_240px] text-sm text-gray-900">
          {set ? (
            <>
              <p>{last4 ? `Token ending …${last4}` : "Token set"}</p>
              {ownerName && <p className="mt-0.5 text-[13px] text-gray-600">Owner: {ownerName}</p>}
            </>
          ) : (
            <p className="text-gray-500">Not set — Claude sessions of this project cannot start</p>
          )}
        </div>
        <div className="flex-[0_0_140px]">
          <SourceChip kind={own ? "project" : set ? "org" : "unset"} />
        </div>
        <div className="flex flex-[0_0_196px] flex-wrap items-center justify-end gap-2">
          <button
            type="button"
            onClick={() => setEditing(true)}
            className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 whitespace-nowrap"
          >
            {own && <Pencil className="w-3.5 h-3.5" />}
            {own ? "Edit" : "Override"}
          </button>
          {own && (
            <button
              type="button"
              onClick={() => setConfirmReset(true)}
              className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 whitespace-nowrap"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              Reset to organization
            </button>
          )}
        </div>
        {confirmReset && (
          <div className="basis-full flex flex-wrap items-center gap-3 rounded-lg bg-gray-50 px-4 py-3">
            <p className="text-sm text-gray-700">This project's sessions sign in with {organization}'s subscription again.</p>
            <button
              type="button"
              disabled={resetting}
              onClick={() => void reset()}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium text-white bg-blue-600 rounded-md hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
            >
              {resetting && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
              Reset to organization
            </button>
            <button
              type="button"
              onClick={() => setConfirmReset(false)}
              className="px-3 py-1.5 text-xs font-medium text-gray-700 bg-surface border border-gray-300 rounded-md hover:bg-gray-50"
            >
              Keep
            </button>
            {error && <div className="basis-full p-2 bg-red-50 text-red-800 border border-red-200 rounded-md text-xs">{error}</div>}
          </div>
        )}
      </li>
      {apiKey && <SettingRow entry={apiKey} organization={organization} related={relatedValues(view.entries)} />}
      {editing && (
        <ClaudeTokenDialog
          title={own ? "Edit the project's Claude token" : "Override the Claude subscription"}
          owner={own ? (owner?.value ?? "") : ""}
          saveLabel="Save"
          onSave={save}
          onClose={() => setEditing(false)}
        />
      )}
    </ul>
  );
}
